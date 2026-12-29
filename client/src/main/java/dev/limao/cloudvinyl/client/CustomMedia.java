package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.AudioWire;
import dev.limao.cloudvinyl.music.*;
import dev.limao.cloudvinyl.music.PlaybackPlan.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Client-only inspection and playback. The per-connection spool is discarded on disconnect. */
final class CustomMedia {
    private static final Map<AudioRef,Blob> cache=new LinkedHashMap<>(16,.75f,true);
    private static final long BUDGET=(ClientPlatform.ANDROID?96L:384L)<<20;
    private static final int LIMIT=16;
    private static MessageDigest sha256() {
        try {return MessageDigest.getInstance("SHA-256");}
        catch (NoSuchAlgorithmException ex) {throw new AssertionError(ex);}
    }
    static String size(long bytes) {
        return bytes<1048576?(bytes+1023)/1024+" KiB":String.format(Locale.ROOT,"%.2f MiB",bytes/1048576d);
    }
    static final class Tested implements AutoCloseable {
        private final Blob blob;
        private final int duration;
        private final String link;
        private boolean released;
        Tested(Blob blob,int duration,String link) {this.blob=blob;this.duration=duration;this.link=link;}
        int duration() {return duration;}
        AudioRef ref() {return blob.ref;}
        String link() {return link;}
        Track track(String name,String author) {return ref().track(name,author,duration);}
        InputStream open(int offset) throws IOException {return blob.open(offset);}
        @Override public void close() {
            synchronized (cache) {
                if (released) return;
                released=true;
                if (--blob.pins==0 && blob.retired) blob.shutdown();
                trim();
            }
        }
    }
    static Codec identify(byte[] header) throws Music.PlaybackError {
        String s=new String(header,StandardCharsets.ISO_8859_1);
        if (s.startsWith("fLaC")) return Codec.FLAC;
        if (s.startsWith("RIFF") && s.startsWith("WAVE",8)) return Codec.WAV;
        if (s.startsWith("OggS")) {
            if (s.contains("vorbis")) return Codec.OGG;
            throw new Music.PlaybackError("Ogg 仅支持 Vorbis 编码，请转换后重试");
        }
        if (s.startsWith("ftyp",4)) return Codec.M4A;
        if (s.startsWith("ID3") || header.length>=4 && (header[0]&255)==255 && (header[1]&0xe6)==0xe2) return Codec.MP3;
        throw new Music.PlaybackError("无法识别音频，请使用 MP3、M4A、FLAC、WAV 或 Ogg Vorbis");
    }

    /** One immutable snapshot for inspection, listening and upload, even if the original changes. */
    static Tested inspect(boolean direct,String input,Consumer<String> status) throws Exception {
        return inspect(direct,input,status,DirectAudio::fetch);
    }
    @FunctionalInterface interface Fetch {void read(String link,OutputStream output) throws IOException;}
    static Tested inspect(boolean direct,String input,Consumer<String> status,Fetch fetch) throws Exception {
        long epoch=AudioClient.epoch();
        String link=direct?AudioRef.publicUri(input).toASCIIString():"";
        var blob=new Blob(null,epoch);
        boolean retained=false;
        try {
            var data=blob.output(status);
            if (direct) fetch.read(link,data);
            else {
                Path path;
                try {path=Path.of(input);}
                catch (InvalidPathException err) {throw new IllegalArgumentException("文件路径无效，请重新选择");}
                if (!Files.isRegularFile(path) || !Files.isReadable(path)) throw new Music.PlaybackError("无法打开本地文件，请检查路径和读取权限");
                if (Files.size(path)>AudioRef.MAX_BYTES) throw new Music.PlaybackError("音频不能超过 128 MiB");
                try (var source=Files.newInputStream(path)) {source.transferTo(data);}
            }
            int bytes=blob.available;
            if (bytes<32) throw new Music.PlaybackError("音频文件为空或不完整");
            String hash=HexFormat.of().formatHex(blob.hash.digest());
            blob.completed=true;
            Codec codec;
            try (var in=blob.open(0)) {codec=identify(in.readNBytes(256));}
            status.accept("正在逐帧检查 "+codec+" · "+size(bytes));
            var variant=new Variant(new Encoding(codec,0,bytes,hash),at->new Music.Stream(blob.open(at),Track.MAX_MS,bytes));
            AudioSession.Inspection info;
            try {info=AudioSession.inspect(variant,blob::readPage);}
            catch (PlaybackPlan.Incompatible | EOFException err) {throw new Music.PlaybackError("不能完整解码此 "+codec+" 文件，请检查编码或文件完整性");}
            blob.checked=info.checked();
            var origin=direct?AudioRef.Origin.DIRECT:AudioRef.Origin.FILE;
            blob.ref=new AudioRef(origin,hash,codec,bytes,info.rate(),info.channels());
            synchronized (cache) {
                if (epoch!=AudioClient.epoch() || Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                var old=cache.put(blob.ref,blob);
                if (old!=null) old.retire();
                blob.pins++;
                retained=true;
                trim();
            }
            return new Tested(blob,info.durationMs(),link);
        } finally {if (!retained) blob.shutdown();}
    }
    static PlaybackPlan plan(Track track,boolean preview) {
        AudioRef ref=Objects.requireNonNull(track.audio());
        long epoch=AudioClient.epoch();
        var encoding=new Encoding(ref.format(),(int)Math.min(Integer.MAX_VALUE,8000L*ref.bytes()/track.durationMs()),
            ref.bytes(),ref.sha256());
        return new PlaybackPlan(List.of(0),ignored->new Variant(encoding,at->{
            if (ref.direct() && !preview && !Preferences.data.directPlayback)
                throw new IllegalArgumentException("本机已关闭直链自动播放");
            return new Music.Stream(open(ref,at,epoch),track.durationMs(),ref.bytes());
        }));
    }
    @FunctionalInterface interface DirectSource {void copy(int offset,OutputStream sink) throws IOException;}
    private static InputStream open(AudioRef ref,int at,long epoch) throws IOException {
        return open(ref,at,epoch,(offset,output)->{
            var url=new String(Blob.await(AudioClient.get(ref,0,epoch)),StandardCharsets.US_ASCII);
            DirectAudio.resume(url,output,offset,ref.bytes());
        });
    }
    static InputStream open(AudioRef ref,int at,long epoch,DirectSource source) throws IOException {
        if (at<0 || at>ref.bytes()) throw new EOFException();
        synchronized (cache) {
            if (AudioClient.epoch()!=epoch) throw new InterruptedIOException();
            var blob=cache.get(ref);
            if (blob==null || blob.failure!=null) {
                if (blob!=null) blob.retire();
                blob=new Blob(ref,epoch);
                if (ref.direct()) blob.source=source;
                cache.put(ref,blob);
            }
            var stream=blob.open(at);
            if (ref.direct() && !blob.completed && blob.available==0) {
                synchronized (blob) {blob.startDirect();}
            }
            trim();
            return stream;
        }
    }
    private static void trim() {
        long bytes=cache.keySet().stream().mapToLong(AudioRef::bytes).sum();
        var it=cache.entrySet().iterator();
        while (it.hasNext() && (bytes>BUDGET || cache.size()>LIMIT)) {
            Blob b=it.next().getValue();
            if (b.pins!=0) continue;
            it.remove();
            bytes-=b.ref.bytes();
            b.retire();
        }
    }
    static void clear() {
        synchronized (cache) {
            for (var blob:cache.values()) blob.shutdown();
            cache.clear();
        }
    }
    static void disableDirect() {
        synchronized (cache) {
            cache.values().removeIf(b->{
                if (!b.ref.direct() || b.completed || b.pins==0 && b.download==null) return false;
                b.shutdown();
                return true;
            });
        }
    }

    private static final class Blob {
        AudioRef ref;
        AudioIndex checked;
        final long epoch;
        // Interrupting an unrelated reader on a shared FileChannel can close
        // the entire channel. Keep playback cancellation local to its cursor.
        final RandomAccessFile temp;
        final Path path;
        final MessageDigest hash=sha256();
        final Map<Integer,CompletableFuture<Void>> blocks=new HashMap<>();
        volatile boolean completed,closed;
        volatile Throwable failure;
        volatile int available;
        volatile int pins;
        int demand;
        long idleGeneration;
        boolean retired;
        DirectSource source;
        volatile Thread download;
        boolean suspending;
        Blob(AudioRef ref,long epoch) throws IOException {
            this.ref=ref;this.epoch=epoch;
            path=Files.createTempFile("cloudvinyl-",".bin");
            try {temp=new RandomAccessFile(path.toFile(),"rw");}
            catch (IOException e) {Files.deleteIfExists(path);throw e;}
        }
        void retire() {
            retired=true;
            if (pins==0) shutdown();
        }
        void shutdown() {
            closed=true;
            if (download!=null) download.interrupt();
            synchronized (this) {notifyAll();}
            try {temp.close();} catch (IOException ignored) {}
            try {Files.deleteIfExists(path);} catch (IOException ignored) {path.toFile().deleteOnExit();}
        }
        private void put(byte[] data,int offset,int n,int position) throws IOException {
            synchronized (temp) {
                temp.seek(position);
                temp.write(data,offset,n);
            }
        }
        private void readPage(int offset,byte[] page,int count) throws IOException {
            synchronized (temp) {
                if (closed) throw new InterruptedIOException();
                temp.seek(offset);
                temp.readFully(page,0,count);
            }
        }
        OutputStream output(Consumer<String> progress) {
            return new OutputStream() {
                int update;
                @Override public void write(int b) throws IOException {write(new byte[]{(byte)b},0,1);}
                @Override public void write(byte[] b,int offset,int n) throws IOException {
                    if (closed || Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                    if (available+n>(ref!=null?ref.bytes():AudioRef.MAX_BYTES))
                        throw new Music.PlaybackError(ref==null?"音频不能超过 128 MiB":"直链文件已变化，请联系管理员重新添加");
                    // Inspection must verify the entire response. Playback reads
                    // only slightly ahead of the furthest active decoder.
                    if (ref!=null) synchronized (Blob.this) {
                        while (!closed && (pins==0 || available>=demand)) {
                            try {Blob.this.wait();}
                            catch (InterruptedException err) {throw new InterruptedIOException();}
                        }
                        if (closed) throw new InterruptedIOException();
                    }
                    hash.update(b,offset,n);
                    put(b,offset,n,available);
                    synchronized (Blob.this) {available+=n;Blob.this.notifyAll();}
                    if (progress!=null && available>=update) {
                        progress.accept("已读取 "+size(available));
                        update=available+262144;
                    }
                }
            };
        }
        /** Guarded by this blob. An idle partial keeps its validated identity,
         * prefix and running digest, without keeping a socket or worker alive. */
        private void startDirect() {
            if (download!=null || closed || completed || failure!=null || pins==0) return;
            int begin=available;
            download=Thread.ofVirtual().name("cloudvinyl-direct").unstarted(()->{
                Throwable error=null;
                try {
                    source.copy(begin,output(null));
                    if (available!=ref.bytes() || !HexFormat.of().formatHex(hash.digest()).equals(ref.sha256()))
                        throw new IllegalArgumentException("直链内容已变化，请联系管理员重新添加");
                } catch (Throwable err) {error=err;}
                synchronized (this) {
                    if (error==null) completed=true;
                    else if (!suspending || available==ref.bytes()) failure=error;
                    download=null;
                    suspending=false;
                    notifyAll();
                }
            });
            download.start();
        }
        private synchronized void pauseDirect() {
            if (closed || completed || pins!=0 || download==null || available==ref.bytes()) return;
            demand=available;
            suspending=true;
            download.interrupt();
        }
        private static <T> T await(CompletableFuture<T> future) throws IOException {
            try {return future.get();}
            catch (InterruptedException | CancellationException e) {throw new InterruptedIOException();}
            catch (ExecutionException e) {throw failure(e.getCause());}
        }
        private static IOException failure(Throwable cause) {
            if (cause instanceof IOException e) return e;
            if (cause instanceof IllegalArgumentException e) throw e;
            if (cause instanceof TimeoutException) return new java.net.SocketTimeoutException();
            return new IOException(cause);
        }
        /** Sparse blocks permit MP4 tail reads and seeks without replaying the prefix. */
        private CompletableFuture<Void> block(int offset) {
            synchronized (blocks) {
                return blocks.computeIfAbsent(offset,k->AudioClient.get(ref,k,epoch).thenAcceptAsync(bytes->{
                    try {
                        if (bytes.length!=Math.min(AudioWire.DOWN,ref.bytes()-k))
                            throw new Music.PlaybackError("服务器音频块不完整");
                        put(bytes,0,bytes.length,k);
                    } catch (IOException e) {throw new CompletionException(e);}
                }).whenComplete((v,e)->{if (e!=null) failure=PlaybackRetry.cause(e);}));
            }
        }
        private int ready(int pos) throws IOException {
            if (closed) throw new InterruptedIOException();
            if (failure!=null) throw failure(failure);
            if (completed) return available-pos;
            if (!ref.direct()) {
                if (pos>=ref.bytes()) return -1;
                int at=pos-pos%AudioWire.DOWN;
                var needed=block(at);
                if (at+AudioWire.DOWN<ref.bytes()) block(at+AudioWire.DOWN);
                await(needed);
                return Math.min(at+AudioWire.DOWN,ref.bytes())-pos;
            }
            synchronized (this) {
                int end=Math.min(ref.bytes(),pos+256*1024);
                if (end>demand) {demand=end;notifyAll();}
                // Replaying a cached beginning should not reopen the network.
                // Resume once the cursor approaches the last buffered 64 KiB.
                if (pos>=available-65536) startDirect();
                // Reserve the final byte until the whole direct response matches the operator's digest.
                while (!closed && !completed && failure==null && (pos>=available || pos>=ref.bytes()-1)) {
                    if (pins==0) throw new InterruptedIOException();
                    startDirect();
                    try {wait();}
                    catch (InterruptedException err) {throw new InterruptedIOException();}
                }
                if (failure!=null) throw failure(failure);
                if (closed) throw new InterruptedIOException();
                return (completed?available:Math.min(available,ref.bytes()-1))-pos;
            }
        }
        InputStream open(int offset) throws IOException {
            synchronized (cache) {
                if (closed) throw new InterruptedIOException();
                pins++;
                idleGeneration++;
                synchronized (this) {notifyAll();}
            }
            return new EncodedAudio.CachedInput() {
                int at=offset;
                boolean released;
                @Override EncodedAudio.Snapshot snapshot() {
                    return completed && !closed && failure==null?Blob.this::readPage:null;
                }
                @Override AudioIndex checkedIndex() {return checked;}
                @Override public int read() throws IOException {
                    var one=new byte[1];
                    return read(one,0,1)<0?-1:one[0]&255;
                }
                @Override public int read(byte[] b,int off,int len) throws IOException {
                    if (released) throw new InterruptedIOException();
                    if (len==0) return 0;
                    int count=Math.min(len,ready(at));
                    if (count<=0) return -1;
                    int n;
                    synchronized (temp) {
                        temp.seek(at);
                        n=temp.read(b,off,count);
                    }
                    if (n<=0) throw new EOFException();
                    at+=n;
                    return n;
                }
                @Override public void close() {
                    synchronized (cache) {
                        if (released) return;
                        released=true;
                        if (--pins==0) {
                            synchronized (Blob.this) {Blob.this.notifyAll();}
                            if (retired) shutdown();
                            else if (!completed && download!=null && !closed) {
                                // A seek can briefly leave no readers. Keep a single
                                // paused connection so the next cursor reuses it.
                                long idle=++idleGeneration;
                                CompletableFuture.delayedExecutor(2,TimeUnit.SECONDS).execute(()->{
                                    synchronized (cache) {
                                        if (idleGeneration==idle) pauseDirect();
                                    }
                                });
                            }
                        }
                        trim();
                    }
                }
            };
        }
    }
}
