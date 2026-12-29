package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.music.Music;
import dev.limao.cloudvinyl.music.PlaybackPlan;
import javazoom.jl.decoder.*;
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
            var mark = media == null ? null : media.before(begin);
            for (var w:windows) {
                if (w.feed==selected) continue;
                var candidate=w.feed.before(begin);
                if (candidate!=null && (mark==null || candidate.sample()>mark.sample())) {
                    mark=candidate;selected=w.feed;
                }
            }
            if (mark == null) {
                // Only reachable on first play or seeking behind an evicted long-track window.
                var old = media;
                if (old==null) {
                    media=new EncodedAudio(source,id,preview,plan,variant);
                    mark=media.before(0);
                } else {
                    mark=old.historical(begin);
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

    final class Window {
        // 12 seconds per independent timeline, filled lazily. The mixer reads at
        // most 250 ms per call. The producer stays at most 5 seconds ahead.
        private static final int PAGES = 48;
        final List<AudioPipe> readers = new ArrayList<>();
        EncodedAudio feed;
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
                    if (other.feed!=old && other.feed.covers(offset)) {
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
            if (cancelled || failure!=null) return false;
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
        private void publish(byte[] page) throws InterruptedException {
            synchronized (AudioSession.this) {
                while (!cancelled && !needsMore()) AudioSession.this.wait();
                if (cancelled) throw new InterruptedException();
                pcm[(int)(pageCount++%PAGES)]=page;
                written+=page.length/stride;
                long atNanos=System.nanoTime();
                for (var reader:List.copyOf(readers)) update(reader,atNanos);
            }
        }
        // A tuned join is strictly an in-memory operation. A slow second
        // rendition must not hold up the first player's device or open a URL.
        boolean align(AudioPipe pipe,long sample) {
            synchronized (AudioSession.this) {
                if (cancelled || pipe.closed() || pipe.window!=this || sample<oldest() ||
                        sample>=written || !ended && written-sample<rate/4) return false;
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
                var codec=feed.variant().encoding().codec();
                try {
                    switch (codec) {
                        case MP3 -> decode(duration);
                        case M4A -> decodeAac(duration);
                        case FLAC -> decodeFlac(duration);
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
                if (filled==page.length) {
                    publish(page);
                    page=new byte[page.length];
                    filled=0;
                }
            }
            void finish(long sample) throws Exception {
                if (filled>0 && !cancelled) publish(Arrays.copyOf(page,filled));
                if (!cancelled && sample+rate*2L<limit) throw new Music.PlaybackError("音源提前中断，请重试");
            }
        }
        private void checkpoint(long sample,int offset) throws InterruptedException {
            synchronized (AudioSession.this) {
                while (!cancelled && readers.isEmpty()) AudioSession.this.wait();
                if (cancelled) throw new InterruptedException();
            }
            if (sample>=0) feed.mark(sample,offset,rate);
        }
        private static final class AacSamples implements net.sourceforge.jaad.aac.Receiver {
            List<float[]> channels;
            int length,hz;
            @Override public void accept(List<float[]> samples,int count,int sampleRate) {
                channels=samples;length=count;hz=sampleRate;
            }
            private int sample(int channel,int i) {
                float[] samples=channels.get(channel);
                return Math.clamp(Math.round(samples[samples.length*i/length]),Short.MIN_VALUE,Short.MAX_VALUE);
            }
        }
        private void decodeAac(int duration) throws Exception {
            var index=feed.index().aac(feed);
            var decoder=net.sourceforge.jaad.aac.Decoder.create(index.config());
            if (decoder==null) throw new PlaybackPlan.Incompatible();
            var decoded=new AacSamples();
            Pcm out=null;
            long sample=mark.sample();
            int next=-1;
            DataInputStream in=null;
            try {
                for (int i=index.start(mark.offset());!cancelled && i<index.offsets().length;i++) {
                    int offset=index.offsets()[i];
                    if (next!=offset) {
                        if (in!=null) in.close();
                        in=new DataInputStream(feed.cursor(new EncodedAudio.Mark(0,offset,0),this::resume));
                    }
                    int n=index.sizes()[i];
                    byte[] data=new byte[n];
                    in.readFully(data);
                    next=offset+n;
                    decoded.length=0;
                    decoder.decodeFrame(data,decoded);
                    if (decoded.length<=0 || decoded.length>4096) throw new PlaybackPlan.Incompatible();
                    int channels=decoded.channels.size();
                    if (out==null) {
                        out=new Pcm(decoded.hz,channels,duration);
                        if (i==0) sample=-(long)index.delay()*rate/index.timescale();
                    }
                    if (rate!=decoded.hz || channels!=out.channels) throw new PlaybackPlan.Incompatible();
                    if ((i&31)==0) checkpoint(sample,offset);
                    for (int j=(int)Math.max(0,first-sample);j<decoded.length && sample+j<out.limit;j++)
                        out.add(decoded.sample(0,j),channels>1?decoded.sample(1,j):0);
                    sample+=decoded.length;
                    if (sample>=out.limit) break;
                    // AAC access units have a fixed sample count. Skip packet
                    // data on late joins, keeping a second of synthesis preroll.
                    if (sample+2L*rate<first) {
                        int skip=(int)Math.min(index.offsets().length-i-1,(first-sample-rate)/decoded.length);
                        i+=skip;
                        sample+=(long)skip*decoded.length;
                    }
                }
            } finally { if (in!=null) in.close(); }
            if (out==null) throw new PlaybackPlan.Incompatible();
            out.finish(sample);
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
                            publish(buffer);
                            buffer=new byte[buffer.length];filled=0;
                        }
                    }
                    sample+=n;
                    if (sample>=limit) break;
                } finally { bits.closeFrame(); }
            }
            if (filled>0 && !cancelled) publish(Arrays.copyOf(buffer,filled));
            if (!cancelled && rate>0 && sample*1000/rate+2000<duration)
                throw new Music.PlaybackError("音源提前中断，请重试");
        }
    }
}
