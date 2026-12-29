package dev.limao.cloudvinyl.client;

import java.nio.*;
import static dev.limao.cloudvinyl.client.NativeReverb.Backend;
import static dev.limao.cloudvinyl.client.RoomReverb.Profile;

/** Per-cursor backend selection. Switching never seeks or touches shared decoded PCM. */
final class RoomEffect {
    private final int hz,fadeFrames;
    private volatile Engine current;
    private Engine fading;
    private int remaining;
    private ByteBuffer scratch;

    RoomEffect(int hz) {
        this.hz=hz;
        fadeFrames=RoomReverb.frames(hz,88);
    }
    String backend() {
        Engine engine=current;
        return engine==null?"":engine.kind.label;
    }
    boolean process(ByteBuffer pcm,Profile target) {
        Backend next=NativeReverb.backend();
        if (current==null || (next!=current.kind && target.active())) {
            if (current!=null) {
                fading=current;
                remaining=fadeFrames;
            }
            current=new Engine(hz,target,next);
        }
        int frames=Math.min(remaining,pcm.position()/2);
        if (frames>0) {
            if (scratch==null) scratch=ByteBuffer.allocateDirect(fadeFrames*2).order(ByteOrder.nativeOrder());
            scratch.clear().put(0,pcm,0,frames*2).position(frames*2);
            fading.apply(scratch,target);
        }
        boolean alive=current.apply(pcm,target);
        // At most 88 ms of overlap when the user switches backends. Both paths
        // contain the same dry signal, so this doesn't adjust the source gain.
        for (int i=0;i<frames;i++) {
            int dest=pcm.getShort(2*i);
            float ratio=(remaining-i)/(float)fadeFrames;
            pcm.putShort(2*i,(short)Math.round(dest+(scratch.getShort(2*i)-dest)*ratio));
        }
        remaining-=frames;
        if (fading!=null && remaining==0) {fading=null;scratch=null;}
        return alive;
    }

    private static final class Engine {
        private final int hz;
        private volatile Backend kind;
        private NativeReverb nativeDsp;
        private RoomReverb javaDsp;
        Engine(int hz,Profile p,Backend kind) {
            this.hz=hz;
            this.kind=kind;
            if (kind!=Backend.JAVA) {
                try {nativeDsp=new NativeReverb(hz,kind);}
                catch (RuntimeException | LinkageError | OutOfMemoryError ex) {fallback(ex);}
            }
            if (nativeDsp==null) javaDsp=new RoomReverb(hz,p);
        }
        private void fallback(Throwable failure) {
            NativeReverb.fail(failure);
            nativeDsp=null;
            kind=Backend.JAVA;
        }
        boolean apply(ByteBuffer pcm,Profile p) {
            if (nativeDsp!=null) {
                try {return nativeDsp.process(pcm,p);}
                catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
                    // Native input validation happens before the first PCM write.
                    fallback(ex);
                    javaDsp=new RoomReverb(hz,p);
                }
            }
            return javaDsp.process(pcm,p);
        }
    }
}
