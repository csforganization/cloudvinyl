package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.music.Music;
import dev.limao.cloudvinyl.music.PlaybackPlan;
import javazoom.jl.decoder.*;
import net.sourceforge.jaad.aac.syntax.SyntacticElements;
import net.sourceforge.jaad.aac.transport.ADIFHeader;
import javax.sound.sampled.AudioFormat;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;

/**
 * A single client's current playback of one song with one permission scope.
 * Nearby playheads share one decoder and its immutable PCM pages. Distant playheads
 * share the compressed response, but can seek and run independently of each other.
 * All locks here protect only small collections and memory copies, never network I/O.
 */
final class AudioSession implements AutoCloseable {
    private final Music.Source source;
    final long id;
    final boolean preview;
    final PlaybackPlan.Variant variant;
    private final PlaybackPlan plan;
    private final List<Window> windows = new ArrayList<>();
    private EncodedAudio media;
    private boolean closed;
    private int decoders;

    AudioSession(long id, boolean preview) {
        this(id,preview,null);
    }
    AudioSession(long id,boolean preview,PlaybackPlan plan) {
        this.id=id; this.preview=preview; this.plan=plan;
        source=Music.source; variant=null;
    }
    AudioSession(Music.Source source,long id,PlaybackPlan.Variant variant) {
        this.id=id; this.source=source; this.variant=variant;
        preview=false; plan=null;
    }
    synchronized int decoders() { return decoders; }
    synchronized boolean canReplay() {
        return !closed && preview && source==Music.source && media!=null && media.lengthMs()>0
            && media.covers(0) && windows.stream().noneMatch(w->w.failure!=null);
    }
    synchronized int bufferedBytes() {
        Set<EncodedAudio> streams = new HashSet<>();
        if (media!=null) streams.add(media);
        for (var w : windows) streams.add(w.feed);
        return streams.stream().mapToInt(EncodedAudio::retained).sum();
    }
    synchronized void attach(AudioPipe pipe, long offset) {
        if (closed) throw new IllegalStateException("播放已结束");
        Window found = null;
        for (var w : windows) {
            if (w.canRead(offset)) { found=w; break; }
        }
        // An idle window survives a pause or a vanilla device reload. Discard it on a
        // distant seek, keeping just the shared, compressed response.
        for (var w : List.copyOf(windows)) {
            if (w != found && w.readers.isEmpty()) discard(w);
        }
        if (found == null) {
            long begin = Math.max(0,offset-500);
            // Choose the closest retained checkpoint, including a still audible older
            // timeline if another copy previously sought outside the rolling buffer.
            var selected = media;
            var mark = media == null || media.retired ? null : media.before(begin);
            for (var w:windows) {
                if (w.feed==selected || w.feed.retired) continue;
                var candidate=w.feed.before(begin);
                if (candidate!=null && (mark==null || candidate.sample()>mark.sample())) {
                    mark=candidate;selected=w.feed;
                }
            }
            if (mark == null) {
                // First play, a backwards seek, or a retry after a broken response.
                var old = media;
                if (old==null) {
                    media=new EncodedAudio(source,id,preview,plan,variant);
                    mark=media.before(0);
                } else {
                    mark=old.retired?old.before(begin):null;
                    if (mark==null) mark=old.historical(begin);
                    media=old.resume(source,id,preview,mark.offset());
                }
                selected=media;
                if (old!=null && windows.stream().noneMatch(w->w.feed==old)) old.close();
            }
            found = new Window(selected,mark,begin);
            windows.add(found);
            decoders++;
        }
        found.readers.add(pipe);
        pipe.window = found;
        found.update(pipe,System.nanoTime());
        if (found.worker.getState()==Thread.State.NEW) found.worker.start();
        notifyAll();
    }
    /** Preserve seek checkpoints on a recoverable interrupted stream.
     * Another independent playhead may still be consuming earlier pages. */
    synchronized boolean retire(Window window) {
        if (window==null || closed) return false;
        var feed=window.feed;
        feed.retired=true;
        return feed.lengthMs()>0 && feed.retained()>0 && (window.written>window.first || feed.hasCheckpoints());
    }
    private void discard(Window w) {
        windows.remove(w);
        w.cancelled=true;
        w.worker.interrupt();
        if (w.feed!=media && windows.stream().noneMatch(other -> other.feed==w.feed)) w.feed.close();
    }
    synchronized void detach(AudioPipe pipe) {
        var w = pipe.window;
        if (w==null) return;
        w.readers.remove(pipe);
        if (w.readers.isEmpty() && (windows.size()>1 || w.failure!=null)) discard(w);
        notifyAll();
    }
    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        if (media!=null) media.close();
        for (var w:List.copyOf(windows)) {
            discard(w);
            for (var pipe:List.copyOf(w.readers)) pipe.cancel();
        }
        notifyAll();
    }

    record Inspection(int durationMs,int rate,int channels,AudioIndex checked) {}
    /** Verify with the real player decoders. Count decoded frames without retaining PCM or opening an OpenAL source. */
    static Inspection inspect(PlaybackPlan.Variant variant,EncodedAudio.Snapshot snapshot) throws Exception {
        try (var session=new AudioSession(1,true)) {
            session.media=new EncodedAudio(variant,snapshot);
            var w=session.new Window(session.media,new EncodedAudio.Mark(0,0,0),0);
            w.inspecting=true;
            session.windows.add(w);
            w.run();
            if (w.failure instanceof Exception e) throw e;
            if (w.format==null || w.written==0) throw new PlaybackPlan.Incompatible();
            long duration=(w.written*1000+w.rate/2)/w.rate;
            if (duration<100 || duration>dev.limao.cloudvinyl.music.Track.MAX_MS)
                throw new IllegalArgumentException("自定义音频时长须为 0.1 秒到 2 小时");
            return new Inspection((int)duration,w.rate,w.format.getChannels(),session.media.index().reusable());
        }
    }

    final class Window {
        private boolean inspecting;
        // 12 seconds per independent timeline, filled lazily. The mixer reads at
        // most 250 ms per call. The producer stays at most 5 seconds ahead.
        private static final int PAGES = 48;
        final List<AudioPipe> readers = new ArrayList<>();
        volatile EncodedAudio feed;
        final EncodedAudio.Mark mark;
        final Thread worker;
        final long beginMs;
        private final byte[][] pcm = new byte[PAGES][];
        private volatile boolean cancelled;
        volatile boolean ended;
        volatile Throwable failure;
        private AudioFormat format;
        private int rate, frames, stride;
        private long first, written, pageCount;

        Window(EncodedAudio feed, EncodedAudio.Mark mark, long beginMs) {
            this.feed=feed; this.mark=mark; this.beginMs=beginMs;
            worker=Thread.ofVirtual().name("cloudvinyl-decoder-"+id).unstarted(this::run);
        }
        private long oldest() { return first+Math.max(0,pageCount-PAGES)*frames; }
        private EncodedAudio resume(int offset) throws IOException {
            synchronized (AudioSession.this) {
                if (cancelled || closed || Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                // Only a difference larger than the compressed ring can reach
                // this path. Prefer another already-open response for this byte.
                var old=feed;
                for (var other:windows) {
                    if (other.feed!=old && !other.feed.retired && other.feed.covers(offset)) {
                        feed=other.feed;
                        break;
                    }
                }
                if (feed==old) feed=old.resume(source,id,preview,offset);
                if (windows.stream().noneMatch(w->w.feed==old)) {
                    if (media==old) media=feed;
                    old.close();
                }
                return feed;
            }
        }
        private boolean canRead(long ms) {
            if (cancelled || failure!=null || feed.retired && readers.isEmpty()) return false;
            if (format==null) return ms>=beginMs && ms<=beginMs+3500;
            // A page already in the ring is not necessarily safe to share. A new
            // channel queues another second of audio, then requests five seconds
            // of lookahead. Keep room for that without overwriting a slower head.
            for (var reader:readers) {
                long position=reader.ready.isDone()?reader.cursor*1000/rate:reader.requestedMs(preview,System.nanoTime());
                if (Math.abs(position-ms)>4000) return false;
            }
            long sample=ms*rate/1000;
            return sample>=oldest() && sample<written+(ended?0:3L*rate);
        }
        private void update(AudioPipe pipe,long atNanos) {
            if (pipe.ready.isDone()) return;
            if (failure!=null) { pipe.fail(failure); return; }
            if (format==null) return;
            long desired = Math.max(oldest(),pipe.requestedMs(preview,atNanos)*rate/1000);
            if (desired>=written) {
                if (ended) pipe.fail(new Music.PlaybackError("已到达音源结尾"));
            } else if (ended || written-desired>=rate) {
                pipe.start(format, desired);
            }
        }
        private boolean needsMore() {
            boolean needed=false;
            for (var pipe:readers) {
                if (!pipe.ready.isDone()) needed=true;
                else {
                    if (written-pipe.cursor >= (PAGES-1L)*frames) return false;
                    if (written-pipe.cursor<rate*5L) needed=true;
                }
            }
            return needed;
        }
        private int analyses;
        // A replaced page can be refilled only after it has left the ring.
        // A beat detector may still be reading outside the lock. In that
        // case let the old page go and allocate on the decoder, never wait.
        private byte[] publish(byte[] page) throws InterruptedException {
            if (inspecting) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                written+=page.length/stride;
                return page;
            }
            synchronized (AudioSession.this) {
                while (!cancelled && !needsMore()) AudioSession.this.wait();
                if (cancelled) throw new InterruptedException();
                int slot=(int)(pageCount++%PAGES);
                byte[] spare=analyses==0?pcm[slot]:null;
                pcm[slot]=page;
                written+=page.length/stride;
                long atNanos=System.nanoTime();
                for (var reader:List.copyOf(readers)) update(reader,atNanos);
                return spare;
            }
        }
        // Pages remain immutable throughout analysis. Take two references under
        // the mixer's lock, then do all arithmetic on the client thread. No
        // reads from the feed, cursor moves, new readers or decoder wakeups.
        boolean analyze(BeatTrack track,long position) {
            if (preview) return false;
            long next=track.next(position);
            int hz;
            synchronized (AudioSession.this) {
                if (cancelled || stride!=2 || rate<=0) return false;
                hz=rate;
                long start=(oldest()*1000+hz-1)/hz;
                if (next<start) next=(start+BeatTrack.HOP-1)/BeatTrack.HOP*BeatTrack.HOP;
                if (position+BeatTrack.HOP<start || position*hz/1000>=written) return false;
                analyses++;
            }
            try { return analyzeHops(track,position,next,hz); }
            finally { synchronized (AudioSession.this) { analyses--; } }
        }
        private boolean analyzeHops(BeatTrack track,long position,long next,int hz) {
            for (;next<=position+BeatTrack.LOOK_AHEAD;next+=BeatTrack.HOP) {
                byte[] page,tail;
                int off,n,rest;
                synchronized (AudioSession.this) {
                    long lo=next*hz/1000,hi=(next+BeatTrack.HOP)*hz/1000;
                    if (lo<oldest() || hi>written || cancelled) break;
                    long relative=lo-first;
                    int slot=(int)(relative/frames%PAGES);
                    off=(int)(relative%frames);
                    n=Math.min(frames-off,(int)(hi-lo));
                    rest=(int)(hi-lo)-n;
                    page=pcm[slot];tail=rest>0?pcm[(slot+1)%PAGES]:null;
                }
                track.push(next,hz,page,off,n,tail,rest);
            }
            return true;
        }
        // A tuned join is strictly an in-memory operation. A slow second
        // rendition must not hold up the first player's device or open a URL.
        boolean align(AudioPipe pipe,long sample) {
            return align(pipe,sample,rate/4);
        }
        // A first upload needs the same full second of decoded audio as
        // update(). Existing tuned streams only need the next page.
        boolean align(AudioPipe pipe,long sample,int reserve) {
            synchronized (AudioSession.this) {
                if (cancelled || pipe.closed() || pipe.window!=this || sample<oldest() ||
                        sample>=written || !ended && written-sample<reserve) return false;
                pipe.cursor=sample;
                return true;
            }
        }
        // The mixer never waits for a decoder. An empty window is reported as a short underrun.
        void copy(AudioPipe pipe, ByteBuffer into) {
            synchronized (AudioSession.this) {
                if (cancelled) return;
                while (pipe.cursor<written && into.hasRemaining()) {
                    if (pipe.cursor<oldest()) pipe.cursor=oldest();
                    long relative=pipe.cursor-first;
                    byte[] page=pcm[(int)(relative/frames%PAGES)];
                    int off=(int)(relative%frames)*stride;
                    int n=Math.min(into.remaining(),page.length-off);
                    into.put(page,off,n);
                    pipe.cursor+=n/stride;
                }
                AudioSession.this.notifyAll();
            }
        }
        private void run() {
            Throwable reason=null;
            try {
                int duration=feed.awaitLength();
                if (inspecting) duration++;
                var codec=feed.variant().encoding().codec();
                try {
                    switch (codec) {
                        case MP3 -> decode(duration);
                        case M4A -> decodeAac(duration);
                        case FLAC -> decodeFlac(duration);
                        case WAV -> decodeWave(duration);
                        case OGG -> decodeVorbis(duration);
                    }
                } catch (RuntimeException e) {
                    if (codec!=PlaybackPlan.Codec.MP3 && written==first && !cancelled)
                        throw new PlaybackPlan.Incompatible();
                    throw e;
                }
                if (format==null || written==first) throw new Music.PlaybackError("未读到可播放的 "+codec+" 音频");
            } catch (Exception e) {
                if (feed.error()!=null) reason=feed.error();
                else if (e instanceof PlaybackPlan.Incompatible) reason=e;
                else if (e instanceof JavaLayerException || e instanceof RuntimeException && feed.lengthMs()>0)
                    reason=new Music.PlaybackError("音频解码失败，请换一首歌");
                else reason=e;
            } finally {
                synchronized (AudioSession.this) {
                    if (!cancelled) {
                        failure=reason;
                        ended=true;
                        long atNanos=System.nanoTime();
                        for (var pipe:List.copyOf(readers)) {
                            if (failure!=null) pipe.fail(failure);
                            else update(pipe,atNanos);
                        }
                    }
                }
            }
        }
        // Feed the same bounded PCM ring used by MP3. OpenAL still receives
        // mono for positioned jukeboxes and original L/R for private preview.
        private final class Pcm {
            private static final java.lang.invoke.VarHandle SHORT=java.lang.invoke.MethodHandles.byteArrayViewVarHandle(
                short[].class,java.nio.ByteOrder.LITTLE_ENDIAN);
            private static final java.lang.invoke.VarHandle PAIR=java.lang.invoke.MethodHandles.byteArrayViewVarHandle(
                int[].class,java.nio.ByteOrder.LITTLE_ENDIAN);
            private final long limit;
            private final int channels;
            private byte[] page;
            private int filled;
            Pcm(int hz,int channels,int duration) {
                if (hz<8000 || hz>192000 || (channels!=1 && channels!=2)
                        || mark.rate()!=0 && mark.rate()!=hz) throw new PlaybackPlan.Incompatible();
                this.channels=channels;
                synchronized (AudioSession.this) {
                    rate=hz;
                    format=new AudioFormat(hz,16,preview?channels:1,true,false);
                    stride=format.getFrameSize();
                    frames=hz/4;
                    first=written=beginMs*hz/1000;
                }
                limit=(long)duration*hz/1000;
                page=new byte[frames*stride];
            }
            private void put(int value) {
                page[filled++]=(byte)value;
                page[filled++]=(byte)(value>>8);
            }
            void add(int left,int right) throws InterruptedException {
                if (stride==4) { put(left);put(right); }
                else put(channels==1?left:(left+right)/2);
                if (filled==page.length) nextPage();
            }
            private void nextPage() throws InterruptedException {
                byte[] spare=publish(page);
                page=spare==null?new byte[page.length]:spare;
                filled=0;
            }
            // One branch per contiguous span, not per sample. Preserve
            // JAAD's per-channel rounding and clipping before downmix.
            void block(float[] left,float[] right,int from,int end) throws InterruptedException {
                while (from<end) {
                    int stop=Math.min(end,from+(page.length-filled)/stride);
                    int at=filled;
                    byte[] dst=page;
                    if (stride==4) {
                        for (;from<stop;from++,at+=4) {
                            int lr=(AacSamples.pcm(left[from])&65535)|(AacSamples.pcm(right[from])<<16);
                            PAIR.set(dst,at,lr);
                        }
                    } else if (channels==1) {
                        for (;from<stop;from++,at+=2) SHORT.set(dst,at,(short)AacSamples.pcm(left[from]));
                    } else {
                        for (;from<stop;from++,at+=2)
                            SHORT.set(dst,at,(short)((AacSamples.pcm(left[from])+AacSamples.pcm(right[from]))/2));
                    }
                    filled=at;
                    if (at==dst.length) nextPage();
                }
            }
            void finish(long sample) throws Exception {
                if (filled>0 && !cancelled) publish(Arrays.copyOf(page,filled));
                if (!inspecting && !cancelled && sample+rate*2L<limit) throw new Music.PlaybackError("音源提前中断，请重试");
            }
        }
        private void checkpoint(long sample,int offset) throws InterruptedException {
            synchronized (AudioSession.this) {
                if (inspecting) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    return;
                }
                while (!cancelled && readers.isEmpty()) AudioSession.this.wait();
                if (cancelled) throw new InterruptedException();
            }
            if (sample>=0) feed.mark(sample,offset,rate);
        }
        private static final class AacSamples {
            List<float[]> channels;
            int length,hz;
            private static int pcm(float value) {
                return Math.clamp(Math.round(value),Short.MIN_VALUE,Short.MAX_VALUE);
            }
        }
        private void acceptAac(AacSamples decoded,Pcm out,long sample) throws InterruptedException {
            int n=decoded.length;
            float[] left=decoded.channels.get(0), right=decoded.channels.get(out.channels-1);
            if (left.length==0 || right.length==0) throw new PlaybackPlan.Incompatible();
            int start=Math.clamp(first-sample,0,n),end=Math.clamp(out.limit-sample,0,n);
            if (inspecting) {
                // Every packet still went through the complete synthesis filter
                // bank. Inspection needs the trimmed count, never PCM packing.
                written+=Math.max(0,end-start);
            } else if (left.length==n && right.length==n) {
                out.block(left,right,start,end);
            } else {
                // Some HE-AAC layouts use different input and output lengths.
                for (int i=start;i<end;i++)
                    out.add(AacSamples.pcm(left[left.length*i/n]),
                            out.channels==1?0:AacSamples.pcm(right[right.length*i/n]));
            }
        }
        private void decodeAac(int duration) throws Exception {
            var tables=feed.index();
            var index=tables.aac(feed);
            var anchor=inspecting?mark:tables.before(beginMs,mark);
            var decoder=net.sourceforge.jaad.aac.Decoder.create(index.config());
            if (decoder==null) throw new PlaybackPlan.Incompatible();
            var config=decoder.getConfig();
            var elements=new SyntacticElements(config);
            var decoded=new AacSamples();
            var bits=new AacBits();
            byte[] data=new byte[2048];
            Pcm out=null;
            long sample=anchor.sample();
            int next=-1;
            DataInputStream in=null;
            try {
                var fragments=index.fragments();
                var packets=fragments==null?index.fixed():fragments.first(feed,anchor.offset(),this::resume);
                int i=packets.start(anchor.offset());
                boolean initial=anchor.offset()==0;
                while (!cancelled) {
                    if (i==packets.offsets().length) {
                        if (fragments==null) break;
                        packets=fragments.page(feed,packets.next(),this::resume);
                        if (packets==null) break;
                        i=0;
                    }
                    int offset=packets.offsets()[i];
                    if (next!=offset) {
                        if (in!=null) in.close();
                        in=new DataInputStream(feed.cursor(new EncodedAudio.Mark(0,offset,0),this::resume));
                    }
                    int n=packets.sizes()[i];
                    if (n<1 || n>65536) throw new PlaybackPlan.Incompatible();
                    if (n>data.length) data=new byte[Math.max(n,data.length*2)];
                    in.readFully(data,0,n);
                    next=offset+n;
                    // Use JAAD's public syntax and synthesis stages directly.
                    // This avoids copying or padding the packet, and lets
                    // incomplete input propagate even on the final frame.
                    bits.start(data,n);
                    if (n>=4 && ADIFHeader.isPresent(bits))
                        config.setAudioDecoderInfo(ADIFHeader.readHeader(bits).getFirstPCE());
                    if (!config.getProfile().isDecodingSupported()) throw new PlaybackPlan.Incompatible();
                    elements.startNewFrame();
                    elements.decode(bits);
                    decoded.channels=elements.process();
                    decoded.length=config.getSampleLength();
                    decoded.hz=config.getOutputFrequency().getFrequency();
                    if (decoded.length<=0 || decoded.length>4096) throw new PlaybackPlan.Incompatible();
                    int channels=decoded.channels.size();
                    if (out==null) {
                        out=new Pcm(decoded.hz,channels,duration);
                        if (initial) sample=-(long)index.delay()*rate/index.timescale();
                    }
                    if (rate!=decoded.hz || channels!=out.channels) throw new PlaybackPlan.Incompatible();
                    if ((i&31)==0) {
                        checkpoint(sample,offset);
                        if (inspecting) tables.remember(sample,offset,rate);
                    }
                    acceptAac(decoded,out,sample);
                    sample+=decoded.length;
                    if (sample>=out.limit) break;
                    i++;
                    // AAC access units have a fixed sample count. Skip packet
                    // data on late joins, keeping a second of synthesis preroll.
                    if (sample+2L*rate<first) {
                        int skip=(int)Math.min(packets.offsets().length-i,(first-sample-rate)/decoded.length);
                        i+=skip;
                        sample+=(long)skip*decoded.length;
                    }
                }
            } finally { if (in!=null) in.close(); }
            if (out==null) throw new PlaybackPlan.Incompatible();
            out.finish(sample);
        }
        private void decodeWave(int duration) throws Exception {
            var wave=feed.index().wave(feed);
            var out=new Pcm(wave.rate(),wave.channels(),duration);
            long sample=Math.min(first,wave.length()/wave.frame());
            int offset=wave.start()+Math.toIntExact(sample*wave.frame());
            int remaining=wave.start()+wave.length()-offset;
            var page=ByteBuffer.allocate(4096*wave.frame()).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            try (var data=new DataInputStream(feed.cursor(new EncodedAudio.Mark(sample,offset,rate),this::resume))) {
                while (!cancelled && remaining>0 && sample<out.limit) {
                    checkpoint(sample,offset);
                    int bytes=Math.min(remaining,page.capacity());
                    data.readFully(page.array(),0,bytes);
                    page.clear().limit(bytes);
                    while (page.hasRemaining() && sample<out.limit) {
                        out.add(wave.sample(page),wave.channels()==1?0:wave.sample(page));
                        sample++;
                    }
                    offset+=bytes;
                    remaining-=bytes;
                }
            }
            out.finish(sample);
        }
        // Vanilla's Vorbis decoder requires the stream headers. Never persist a
        // partial-page checkpoint that cannot reinitialize the decoder.
        private void decodeVorbis(int duration) throws Exception {
            try (var in=feed.cursor(new EncodedAudio.Mark(0,0,0),this::resume);
                 var vorbis=new net.minecraft.client.sounds.JOrbisAudioStream(in)) {
                var info=vorbis.getFormat();
                var out=new Pcm((int)info.getSampleRate(),info.getChannels(),duration);
                long sample=0;
                final class Block implements it.unimi.dsi.fastutil.floats.FloatConsumer {
                    final short[] data=new short[32768];
                    int count;
                    @Override public void accept(float v) {
                        if (count>=data.length) throw new PlaybackPlan.Incompatible();
                        data[count++]=(short)Math.clamp(Math.round(v*32767f),-32768,32767);
                    }
                }
                var block=new Block();
                int index=0;
                while (!cancelled && sample<out.limit) {
                    if ((index++&31)==0) checkpoint(-1,0);
                    block.count=0;
                    if (!vorbis.readChunk(block)) break;
                    if (block.count%out.channels!=0) throw new PlaybackPlan.Incompatible();
                    for (int i=0;i<block.count && sample<out.limit;i+=out.channels) {
                        if (sample>=first) out.add(block.data[i],out.channels==1?0:block.data[i+1]);
                        sample++;
                    }
                }
                out.finish(sample);
            }
        }
        private void decodeFlac(int duration) throws Exception {
            var index=feed.index().flac(feed);
            int start=mark.offset()==0?index.start():mark.offset();
            try (var in=new SequenceInputStream(new ByteArrayInputStream(index.header()),
                    feed.cursor(new EncodedAudio.Mark(0,start,0),this::resume))) {
                var decoder=new org.jflac.FLACDecoder(in);
                var info=decoder.readStreamInfo();
                int bits=info.getBitsPerSample();
                if ((bits!=16 && bits!=24 && bits!=8) || info.getMaxBlockSize()<16)
                    throw new PlaybackPlan.Incompatible();
                Pcm out=new Pcm(info.getSampleRate(),info.getChannels(),duration);
                long sample=mark.sample();
                int group=0;
                while (!cancelled && sample<out.limit) {
                    int byteOffset=Math.toIntExact(start+decoder.getTotalBytesRead()-index.header().length);
                    var frame=decoder.readNextFrame();
                    if (frame==null) break;
                    if (frame.header.sampleRate!=rate || frame.header.channels!=out.channels ||
                        bits!=frame.header.bitsPerSample || frame.header.blockSize<=0)
                        throw new PlaybackPlan.Incompatible();
                    if ((group++&7)==0) checkpoint(sample,byteOffset);
                    var data=decoder.getChannelData();
                    int[] left=data[0].getOutput(),right=data[out.channels-1].getOutput();
                    for (int i=(int)Math.max(0,first-sample);i<frame.header.blockSize && sample+i<out.limit;i++)
                        out.add((left[i]<<(24-bits))>>8,(right[i]<<(24-bits))>>8);
                    sample+=frame.header.blockSize;
                }
                if (sample==mark.sample() && !cancelled) throw new PlaybackPlan.Incompatible();
                if (inspecting && info.getTotalSamples()>0 && info.getTotalSamples()!=sample)
                    throw new Music.PlaybackError("FLAC 帧数不符，文件可能已损坏");
                out.finish(sample);
            }
        }
        private void decode(int duration) throws Exception {
            try (var in=new BufferedInputStream(feed.cursor(mark,this::resume),16384)) {
                in.mark(10);
                var tag=in.readNBytes(10);
                in.reset();
                if (tag.length==10 && (new String(tag,4,4,java.nio.charset.StandardCharsets.US_ASCII).equals("ftyp")
                        || tag[0]=='f' && tag[1]=='L' && tag[2]=='a' && tag[3]=='C'
                        || tag[0]=='O' && tag[1]=='g' && tag[2]=='g' && tag[3]=='S'))
                    throw new PlaybackPlan.Incompatible();
                int skipped=0,lead=0;
                if (tag.length==10 && tag[0]=='I' && tag[1]=='D' && tag[2]=='3') {
                    int size=0;
                    for (int i=6;i<10;i++) size=(size<<7)|(tag[i]&127);
                    if (size>1024*1024) throw new Music.PlaybackError("音频标签过大，请换一首歌");
                    skipped=size+10;
                    in.skipNBytes(skipped);
                }
                if (mark.offset()==0) {
                    in.mark(192);
                    lead=AudioIndex.mp3Lead(in.readNBytes(192));
                    in.reset();
                }
                var bits=new Bitstream(in);
                try { decodeFrames(bits,duration,skipped,lead); }
                finally { bits.close(); }
            }
        }
        private void decodeFrames(Bitstream bits,int duration,int skipped,int lead) throws Exception {
            var decoder=new Decoder();
            // Checkpoints after the first frame already use the trimmed clock.
            long sample=mark.sample()-lead, limit=0;
            int byteOffset=mark.offset()+skipped+Math.max(0,bits.header_pos());
            int channels=0, filled=0, index=0;
            byte[] buffer=null;
            Header frame;
            while (!cancelled && (frame=bits.readFrame())!=null) {
                try {
                    if (frame.layer()!=3) throw new Music.PlaybackError("当前音源不是 MP3 格式");
                    int layout=frame.mode()==Header.SINGLE_CHANNEL?1:2;
                    if (format==null) {
                        int hz=frame.frequency();
                        if (hz<8000 || hz>48000 || mark.rate()!=0 && mark.rate()!=hz)
                            throw new Music.PlaybackError("不支持此音频采样率或声道");
                        channels=layout;
                        synchronized (AudioSession.this) {
                            rate=hz;
                            format=new AudioFormat(rate,16,preview?channels:1,true,false);
                            stride=format.getFrameSize();
                            frames=rate/4;
                            first=written=beginMs*rate/1000;
                        }
                        limit=(long)duration*rate/1000;
                        buffer=new byte[frames*stride];
                    }
                    if (frame.frequency()!=rate || channels!=layout)
                        throw new Music.PlaybackError("音频格式发生变化，无法继续");
                    if ((index++ & 31)==0) {
                        // A muted or de-selected late join may still be walking
                        // the prefix of a long track. Suspend demand immediately.
                        checkpoint(sample,byteOffset);
                    }
                    byteOffset+=frame.framesize+4;
                    int n=frame.version()==Header.MPEG1?1152:576;
                    // Walk headers for the skipped section, retaining a second of decoder
                    // preroll for Layer III's bit reservoir and synthesis filters.
                    if (sample+n+rate<first) { sample+=n; continue; }
                    SampleBuffer decoded=(SampleBuffer)decoder.decodeFrame(frame,bits);
                    int count=decoded.getBufferLength()/channels;
                    if (count!=n && sample>=first) throw new Music.PlaybackError("音频解码失败，请换一首歌");
                    short[] samples=decoded.getBuffer();
                    for (int i=(int)Math.max(0,first-sample); i<count && sample+i<limit; i++) {
                        if (stride==4) {
                            short a=samples[2*i], b=samples[2*i+1];
                            buffer[filled++]=(byte)a;buffer[filled++]=(byte)(a>>8);
                            buffer[filled++]=(byte)b;buffer[filled++]=(byte)(b>>8);
                        } else {
                            int v=channels==1?samples[i]:(samples[2*i]+samples[2*i+1])/2;
                            buffer[filled++]=(byte)v;buffer[filled++]=(byte)(v>>8);
                        }
                        if (filled==buffer.length) {
                            byte[] spare=publish(buffer);
                            buffer=spare==null?new byte[buffer.length]:spare;
                            filled=0;
                        }
                    }
                    sample+=n;
                    if (sample>=limit) break;
                } finally { bits.closeFrame(); }
            }
            if (filled>0 && !cancelled) publish(Arrays.copyOf(buffer,filled));
            if (!inspecting && !cancelled && rate>0 && sample*1000/rate+2000<duration)
                throw new Music.PlaybackError("音源提前中断，请重试");
        }
    }
}
