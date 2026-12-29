package dev.limao.cloudvinyl.client;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.UUID;
import static org.lwjgl.openal.AL10.*;
import static org.lwjgl.openal.AL11.AL_SAMPLE_OFFSET;

/**
 * Playback phase for one tuned disc. Vanilla owns every voice and its gain.
 * On the sound executor, join the sample currently leaving another voice,
 * not the time at which a network or decoder task happened to finish.
 */
final class TunedAudio {
    static final class Group {
        final long song;
        final int run;
        final UUID stamp;
        // A retired voice must never pin its PCM ring or compressed response.
        // The list is private to the vanilla sound executor, even during reload.
        private final ArrayList<WeakReference<TunedAudio>> voices=new ArrayList<>();
        Group(long song,int run,UUID stamp) {this.song=song;this.run=run;this.stamp=stamp;}
        boolean matches(long song,int run,UUID stamp) {
            return this.song==song && this.run==run &&
                (run>0 || stamp!=null && stamp.equals(this.stamp));
        }
        private void join(TunedAudio voice) {
            voices.removeIf(ref -> {
                var v=ref.get();
                return v==null || v.pipe.closed() || v==voice;
            });
            voices.add(new WeakReference<>(voice));
        }
        private TunedAudio leader(TunedAudio voice) {
            for (int i=0;i<voices.size();i++) {
                var other=voices.get(i).get();
                if (other==voice) break;
                if (other!=null && !other.pipe.blocksResume() && !other.pipe.stalled() &&
                        alGetSourcei(other.id,AL_SOURCE_STATE)==AL_PLAYING) return other;
            }
            return null;
        }
    }

    /** The queue varies from four 250 ms pages to four ~71 ms pages, including
     * mixed sizes during a transition. A short final page or an underrun
     * must not change the absolute timestamp of a later page. */
    static final class Pages {
        private final long[] starts=new long[4];
        private final int[] frames=new int[4];
        private int next,size;
        void add(long start,int count) {
            starts[next]=start;frames[next]=count;
            next=(next+1)&3;
            size=Math.min(size+1,4);
        }
        int remaining(int queued,int offset) {
            if (queued>size || queued<0 || offset<0) return -1;
            int total=0;
            for (int i=queued;i>0;i--) total+=frames[(next-i)&3];
            return total-offset;
        }
        long sample(int queued,int offset) {
            if (queued>size || offset<0) return -1;
            for (int i=queued;i>0;i--) {
                int j=(next-i)&3;
                if (offset<frames[j]) return starts[j]<0?-1:starts[j]+offset;
                offset-=frames[j];
            }
            return -1;
        }
        int offset(int queued,long sample) {
            if (queued>size || sample<0) return -1;
            int skip=0;
            for (int i=queued;i>0;i--) {
                int j=(next-i)&3;
                long delta=sample-starts[j];
                if (starts[j]>=0 && delta>=0 && delta<frames[j]) return skip+(int)delta;
                skip+=frames[j];
            }
            return -1;
        }
    }
    final Group group;
    final Pages pages=new Pages();
    private final AudioPipe pipe;
    private final int rate;
    private int id;
    private long nextCheck;
    private boolean recovering;
    volatile long adjustmentMs;

    TunedAudio(Group group,AudioPipe pipe) {
        this.group=group;this.pipe=pipe;
        rate=(int)pipe.getFormat().getSampleRate();
    }
    static long convert(long sample,int from,int to) {
        return sample<0?-1:(sample*to+from/2)/from;
    }
    private long target(TunedAudio leader) {
        int count=alGetSourcei(leader.id,AL_BUFFERS_QUEUED);
        int offset=alGetSourcei(leader.id,AL_SAMPLE_OFFSET);
        return convert(leader.pages.sample(count,offset),leader.rate,rate);
    }
    void gap() {
        if (id==0 || recovering) return;
        // Relinquish leadership while this rendition is buffering. A healthy
        // voice must never rewind to match a stalled one.
        recovering=true;
        group.join(this);
    }
    void prime() {
        if (pages.size!=0 && !recovering || pipe.blocksResume()) return;
        var leader=group.leader(this);
        if (leader==null) {recovering=false;return;}
        long sample=target(leader);
        if (sample<0) return;
        if (recovering) {
            int left=pages.remaining(alGetSourcei(id,AL_BUFFERS_QUEUED),alGetSourcei(id,AL_SAMPLE_OFFSET));
            if (left<0) return;
            sample+=left;
        }
        long before=pipe.cursor;
        if (pipe.window.align(pipe,sample)) {
            adjustmentMs+=(sample-before)*1000/rate;
            nextCheck=0;
            recovering=false;
        }
    }
    void start(int source) {
        if (id!=0 || pipe.blocksResume()) return;
        id=source;
        group.join(this);
        // Pumping the initial pages may itself span a mixer quantum.
        align(true);
    }
    // Only the one voice driving a visible show requests a playhead. Read
    // OpenAL on its own executor, never on a rendering or networking thread.
    private volatile long watchUntil,observedAt,observedMs;
    private long[] latencyPair;
    private volatile int outputDelay;
    private boolean useLatency;
    long playhead(long fallback) {
        long now=System.nanoTime();
        watchUntil=now+280_000_000L;
        long at=observedAt;
        if (at==0 || now-at>180_000_000L || pipe.blocksResume()) return Math.max(0,fallback-outputDelay);
        return Math.max(0,observedMs+(now-at)/1_000_000L);
    }
    void update() {
        if (id==0 || recovering || pipe.blocksResume()) return;
        if (watchUntil!=0) {
            long at=System.nanoTime();
            if (at<=watchUntil && at-observedAt>=35_000_000L) {
                int queued=alGetSourcei(id,AL_BUFFERS_QUEUED);
                if (observedAt==0) useLatency=org.lwjgl.openal.AL.getCapabilities().AL_SOFT_source_latency;
                int offset;
                if (useLatency) {
                    // Query the exact same instant for offset (32.32 samples)
                    // and device latency (ns). Never retime the music itself.
                    if (latencyPair==null) latencyPair=new long[2];
                    org.lwjgl.openal.SOFTSourceLatency.alGetSourcei64vSOFT(id,
                        org.lwjgl.openal.SOFTSourceLatency.AL_SAMPLE_OFFSET_LATENCY_SOFT,latencyPair);
                    offset=(int)(latencyPair[0]>>32);
                    int delay=Math.clamp(latencyPair[1]/1_000_000L,0,500);
                    outputDelay=observedAt==0?delay:(outputDelay*3+delay+2)/4;
                } else offset=alGetSourcei(id,AL_SAMPLE_OFFSET);
                long sample=pages.sample(queued,offset);
                if (sample>=0) {
                    observedMs=sample*1000/rate-outputDelay;
                    observedAt=at;
                }
            }
        }
        if (group.voices.size()<2) return;
        long now=System.nanoTime();
        if (now<nextCheck) return;
        nextCheck=now+2_000_000_000L;
        if (alGetSourcei(id,AL_SOURCE_STATE)==AL_PLAYING) align(false);
    }
    private void align(boolean starting) {
        var leader=group.leader(this);
        if (leader==null) return;
        int count=alGetSourcei(id,AL_BUFFERS_QUEUED);
        int current=starting?0:alGetSourcei(id,AL_SAMPLE_OFFSET);
        long sample=target(leader);
        int desired=pages.offset(count,sample);
        if (desired<0) {
            if (sample>=0 && !starting && !pipe.window.ended && pages.sample(count,current)>=0)
                recovering=true;
            return;
        }
        if (Math.abs(desired-current)<=(starting?0:rate/1000)) return;
        // If a hardware block elapsed between the two queries, defer the
        // comparison. Do not introduce one whole block of artificial skew.
        if (!starting && current!=alGetSourcei(id,AL_SAMPLE_OFFSET)) {
            nextCheck=0;
            return;
        }
        alSourcei(id,AL_SAMPLE_OFFSET,desired);
        adjustmentMs+=(desired-current)*1000L/rate;
    }
}
