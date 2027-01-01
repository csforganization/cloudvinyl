package dev.limao.cloudvinyl.client;

import net.minecraft.client.sounds.AudioStream;
import javax.sound.sampled.AudioFormat;
import java.nio.*;
import java.util.concurrent.*;

/** One independent OpenAL cursor. Closing a channel never closes another listener's stream. */
public final class AudioPipe implements AudioStream {
    private final PlaybackClock clock;
    public AudioPipe() { this(null); }
    AudioPipe(PlaybackClock clock) { this.clock=clock; }
    final CompletableFuture<AudioPipe> ready = new CompletableFuture<>();
    volatile AudioSession.Window window;
    long cursor;
    private AudioSession session;
    private boolean owned;
    private volatile AudioFormat format;
    private volatile RoomReverb.Profile room=RoomReverb.Profile.DRY;
    // Publish a scene only after a real PCM page has passed through the DSP.
    // The game thread's requested scene can be ahead of the audio thread.
    private volatile RoomReverb.Space processedSpace;
    RoomReverb.Space processedSpace() {return processedSpace;}
    private volatile RoomEffect reverb;
    public String reverbBackend() {
        var current=reverb;
        return current==null?"":current.backend();
    }
    final PlaybackQueue queue=new PlaybackQueue();
    TunedAudio tuning;
    public void beforePlay(int source) {if (tuning!=null) tuning.start(source);}
    public void checkPhase() {if (tuning!=null) tuning.update();}
    long adjustmentMs() {return tuning==null?0:tuning.adjustmentMs;}
    private ByteBuffer page;
    private volatile AcousticPaths.Result path;
    private volatile AcousticPaths.Route processedRoute;
    String routeLabel() {
        var route=processedRoute;
        if (route==null) return "light";
        return switch (route) {
            case DIRECT -> "direct";
            case EDGE -> "edge";
            case REFLECTED -> "reflected";
            case TRANSMITTED -> "transmitted";
            case UNKNOWN -> "unknown";
        };
    }
    AcousticPaths.Result path() {return path;}
    boolean responsive() {return path!=null;}
    void room(RoomReverb.Profile target) {room(target,null);}
    void room(RoomReverb.Profile target,AcousticPaths.Result path) {
        if (this.path!=path) this.path=path;
        if (room!=target) room=target;
    }
    private volatile boolean closed, stalled;
    private long offset, requestNanos, startMs;
    private volatile Throwable error;
    private volatile long bytesRead, silenceBytes;

    public CompletableFuture<AudioPipe> prepare(long id, boolean preview, long offset, long requestNanos) {
        owned=true;
        return prepare(new AudioSession(id,preview),offset,requestNanos);
    }
    CompletableFuture<AudioPipe> prepare(AudioSession source,long offset,long requestNanos) {
        this.session=source;
        this.offset=Math.max(0,offset);
        this.requestNanos=requestNanos;
        ready.orTimeout(25,TimeUnit.SECONDS).whenComplete((v,e)->{
            if (e!=null && !closed) { error=e;close(); }
        });
        source.attach(this,this.offset);
        return ready;
    }
    long requestedMs(boolean preview,long atNanos) {
        if (clock!=null) atNanos=clock.at(atNanos);
        return offset+(preview?0:Math.max(0,(atNanos-requestNanos)/1_000_000L));
    }
    void start(AudioFormat format,long sample) {
        this.format=format;
        cursor=sample;
        startMs=sample*1000L/(long)format.getSampleRate();
        ready.complete(this);
    }
    // The decoder can finish while the game thread is still rendering a
    // long frame. Refresh the cursor before handing it to the sound engine.
    // Never move an audible voice, a preview or a cursor waiting for data.
    long startAt(long atNanos) {
        if (session.preview || closed || bytesRead!=0 || silenceBytes!=0) return startMs;
        int rate=(int)format.getSampleRate();
        long desired=requestedMs(false,atNanos)*rate/1000;
        if (desired>cursor && window.align(this,desired,rate)) startMs=desired*1000/rate;
        return startMs;
    }
    void fail(Throwable cause) {
        if (!closed) { error=cause;ready.completeExceptionally(cause); }
    }
    void cancel() {
        closed=true;
        ready.cancel(false);
    }
    @Override public AudioFormat getFormat() { return format; }
    @Override public ByteBuffer read(int bytes) {
        if (closed || format==null || bytes<format.getFrameSize()) return null;
        int stride=format.getFrameSize();
        // Keep four buffers for short frame stalls. Smaller pages on an
        // active effect reduce the response time when diving or walking indoors.
        var target=room;
        var currentPath=path;
        int pages=queue.pages(currentPath!=null,target.active(),System.nanoTime());
        int count=Math.min(bytes/stride,(int)format.getSampleRate()/pages)*stride;
        // Channel uploads the current page synchronously to OpenAL before
        // requesting the next one. Each cursor owns its own direct buffer.
        if (page==null || page.capacity()<count) page=ByteBuffer.allocateDirect(count).order(ByteOrder.nativeOrder());
        var out=page.clear().limit(count);
        if (tuning!=null) tuning.prime();
        window.copy(this,out);
        if (out.position()==0) {
            if (closed || window.ended) return null;
            // Vanilla keeps four buffers. A short placeholder covers short render
            // stalls without advancing this cursor or reopening the stream.
            // A reused page must never replay the previous samples on a stall.
            while (out.remaining()>=8) out.putLong(0L);
            while (out.hasRemaining()) out.put((byte)0);
            silenceBytes+=count;
            if (tuning!=null && !stalled) tuning.gap();
            stalled=true;
            reverb=null;
            processedSpace=null;
            processedRoute=null;
        } else {
            if (target.active() && reverb==null) reverb=new RoomEffect((int)format.getSampleRate());
            if (reverb!=null && !reverb.process(out,target)) reverb=null;
            processedSpace=reverb!=null && target.active()?target.space():null;
            processedRoute=processedSpace==null || currentPath==null?null:currentPath.route();
            bytesRead+=out.position();
            stalled=false;
        }
        if (tuning!=null) {
            int frames=out.position()/stride;
            tuning.pages.add(stalled?-1:cursor-frames,frames);
        }
        queue.written(pages,System.nanoTime());
        return out.flip();
    }
    public long bytesRead() { return bytesRead; }
    // Read by the vanilla sound executor. A volume update must never unpause
    // a closed channel or one belonging to a paused integrated server.
    public boolean blocksResume() { return closed || clock!=null && clock.paused(); }
    boolean closed() { return closed; }
    public boolean connected() { return lengthMs()>0; }
    public boolean stalled() { return stalled && !closed && !window.ended; }
    public long underrunMs() { return format==null ? 0 : silenceBytes*1000L/(format.getFrameSize()*(long)format.getSampleRate()); }
    public long startMs() { return startMs; }
    public int lengthMs() { return window==null?0:window.feed.lengthMs(); }
    public Throwable error() { return error; }
    @Override public void close() {
        if (closed) return;
        cancel();
        if (session!=null) {
            session.detach(this);
            if (owned) session.close();
        }
    }
}
