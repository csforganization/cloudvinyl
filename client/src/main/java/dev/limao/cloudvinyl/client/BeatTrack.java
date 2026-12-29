package dev.limao.cloudvinyl.client;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * One streaming detector per active show, in the song's time domain. Process
 * 10 ms hops and retain timestamped envelopes. A decoder may be five seconds
 * ahead, so the latest decoded buffer is never the on-screen beat.
 */
final class BeatTrack {
    static final int HOP=10, LOOK_AHEAD=140;
    private static final int SLOTS=128;
    private final float[] energy=new float[SLOTS], air=new float[SLOTS];
    private final long[] hits=new long[12];
    private final float[] weights=new float[hits.length];
    private long lastHop=Long.MIN_VALUE, lastHit=-10000;
    private int count;
    private double low,sub,body,dc,edge,mean,prevBass,prevEdge,peak=.05,hatPeak=.015;
    private double bassFloor,edgeFloor,pending,reference,maxBass;
    private long candidate=-1;
    private int confidence,quietHops;
    private double period=500;
    private boolean ready;
    private float smoothed,treble;
    private int hz,step;
    private double lp,hp,mid,loMid;
    record Pulse(float level,float highs,float flash,float squash,float sway,float turn,long beat,double period) {
        static final Pulse STILL=new Pulse(0,0,0,0,0,0,0,500);
    }
    long next(long position) {
        long target=position/HOP;
        // Skip a long pause, seek or a restarted decoder. Limit catch-up work
        // on a slow frame while seeding the envelope from the actual audio.
        if (lastHop==Long.MIN_VALUE || target<lastHop-LOOK_AHEAD/HOP-5 || target>lastHop+75) {
            reset(Math.max(-1,target-46));
        }
        return (lastHop+1)*HOP;
    }
    void reset(long hop) {
        Arrays.fill(energy,0);Arrays.fill(air,0);
        lastHop=hop;lastHit=-10000;count=0;period=500;
        ready=false;
        low=sub=body=dc=edge=mean=prevBass=prevEdge=0;
        bassFloor=edgeFloor=pending=reference=maxBass=0;
        candidate=-1;confidence=quietHops=0;
        peak=.05;hatPeak=.015;smoothed=treble=0;
    }
    private void format(int rate) {
        hz=rate;
        step=Math.max(1,rate/12000);
        double dt=2*Math.PI*step/rate;
        lp=1-Math.exp(-dt*156);
        hp=1-Math.exp(-dt*27);
        mid=1-Math.exp(-dt*1850);
        loMid=1-Math.exp(-dt*330);
    }
    private static final VarHandle MONO=MethodHandles.byteArrayViewVarHandle(short[].class,ByteOrder.LITTLE_ENDIAN);
    // Unroll the box filters used at 44.1 and 48 kHz. Signed little-endian
    // loads are byte-aligned and independent of the host byte order.
    private static int sum(byte[] pcm,int at,int n) {
        int j=at<<1;
        if (n==4) return (short)MONO.get(pcm,j)+(short)MONO.get(pcm,j+2)
            +(short)MONO.get(pcm,j+4)+(short)MONO.get(pcm,j+6);
        if (n==3) return (short)MONO.get(pcm,j)+(short)MONO.get(pcm,j+2)+(short)MONO.get(pcm,j+4);
        int sum=0;
        for (int end=j+(n<<1);j<end;j+=2) sum+=(short)MONO.get(pcm,j);
        return sum;
    }
    /** Little endian, signed mono. A hop can straddle two immutable pages. */
    void push(long ms,int rate,byte[] page,int offset,int length,byte[] tail,int rest) {
        if (rate!=hz) format(rate);
        double bass=0,full=0,high=0,punch=0;
        int n=0;
        for (int i=0;i<length+rest;i+=step) {
            // Box decimation keeps high frequency energy out of the kick band.
            int span=Math.min(step,length+rest-i);
            int sum;
            if (i+span<=length) sum=sum(page,offset+i,span);
            else if (i>=length) sum=sum(tail,i-length,span);
            else sum=sum(page,offset+i,length-i)+sum(tail,0,i+span-length);
            double x=sum/(32768.0*span);
            dc+=hp*(x-dc);
            x-=dc;
            low+=lp*(x-low);
            sub+=lp*(low-sub);
            body+=mid*(x-body);
            edge+=loMid*(x-edge);
            punch+=(edge-sub)*(edge-sub);
            bass+=sub*sub;
            full+=x*x;
            high+=(x-body)*(x-body);
            n++;
        }
        lastHop=ms/HOP;
        if (n==0) return;
        double b=Math.sqrt(bass/n),a=Math.sqrt(full/n),h=Math.sqrt(high/n);
        if (a<.006) {
            if (++quietHops==90) {reference=0;confidence=0;}
        } else quietHops=0;
        peak=Math.max(.022,Math.max(a,peak*.994));
        hatPeak=Math.max(.008,Math.max(h,hatPeak*.987));
        // The fast upper-bass edge separates the attack of a kick from
        // sustained bass. Keep hats and broadband noise on the light channel.
        double e=Math.sqrt(punch/n);
        double flux=Math.max(0,b-bassFloor)+.63*Math.max(0,e-edgeFloor);
        double rise=Math.max(0,b-prevBass)+.63*Math.max(0,e-prevEdge);
        double score=.46*flux+.54*rise;
        double threshold=Math.max(.010,Math.max(mean*.22,peak*.065));
        if ((ready || ms<30) && score>threshold && b>Math.max(.006,a*.20)
                && b>mean*1.035 && ms-lastHit>=215) {
            if (candidate<0) {
                candidate=ms;
                maxBass=b;
            }
            pending=Math.max(pending,score);
        }
        // Compare the attack with the next two hops before committing.
        // There is ample decoded PCM ahead of the audible cursor, so this
        // never delays either the sound or the lead-in of the movement.
        if (candidate>=0) {
            maxBass=Math.max(maxBass,b);
            if (ms-candidate>=20) {
                onset(candidate+2,pending,maxBass);
                candidate=-1;pending=0;
            }
        }
        if (!ready) {bassFloor=b;edgeFloor=e;}
        bassFloor+=(b-bassFloor)*.38;
        edgeFloor+=(e-edgeFloor)*.38;
        mean+=(b-mean)*(b>mean?.082:.041);
        prevBass=b;prevEdge=e;ready=true;
        float loud=(float)Math.min(1,(a*.58+b*.72)/peak);
        smoothed+=(loud-smoothed)*(loud>smoothed?.65f:.085f);
        treble+=((float)(h/hatPeak)-treble)*.38f;
        int slot=(int)lastHop&(SLOTS-1);
        energy[slot]=smoothed;air[slot]=treble;
    }
    private void onset(long ms,double attack,double bass) {
        long since=ms-lastHit;
        double score=attack*.62+bass*.38;
        double multiple=Math.max(1,Math.rint(since/period));
        boolean aligned=Math.abs(since-period*multiple)<period*.13;
        // An early off-beat should not spend the refractory window needed
        // by the next downbeat. Let an equally strong new tempo take over.
        if (attack<bass*.29 || since<215) return;
        double ratio;
        if (aligned && confidence>=1) ratio=.32;
        else if (since<period*.77) ratio=count==1 && since>=320?.67:.80;
        else ratio=confidence>=2?.73:.53;
        double required=reference*ratio;
        if (since>2*period && !aligned) required*=Math.max(.30,1-(since/period-2)*.055);
        if (score<required) return;
        if (since<period*2.3 && aligned) confidence=Math.min(5,confidence+1);
        else confidence=Math.max(0,confidence-1);
        reference=since>period*2.3?score:reference+(score-reference)*(score>reference?.62:.18);
        hit(ms,(float)Math.clamp(.58+.42*score/Math.max(.012,reference),.52,1));
    }
    private void hit(long ms,float amount) {
        long delta=ms-lastHit;
        if (delta>=275 && delta<=900) {
            // Recent median rejects a single off-beat. Re-lock after a real
            // tempo change without generating beats through a quiet break.
            long d1=delta,d2=delta;
            if (count>=2) d1=lastHit-hits[(count-2)%hits.length];
            if (count>=3) d2=hits[(count-2)%hits.length]-hits[(count-3)%hits.length];
            long median=Math.clamp(delta,Math.min(d1,d2),Math.max(d1,d2));
            if (median>=275 && median<=900) period+=(median-period)*(count<3?.66:.42);
        }
        lastHit=ms;
        hits[count%hits.length]=ms;
        weights[count%hits.length]=amount;
        count++;
    }
    private static float smooth(double t) {
        t=Math.clamp(t,0,1);
        return (float)(t*t*(3-2*t));
    }
    static Pulse pose(float level,float highs,long age,float strength,long beat,double period) {
        // The sole stays fixed. Begin compressing just before impact, hold
        // for a few frames, then overshoot slightly and settle back to rest.
        double phase=age/Math.clamp(period,320,680);
        float down=smooth((phase+.16)/.16)*(1-smooth((phase-.085)/.29));
        float up=smooth((phase-.29)/.135)*(1-smooth((phase-.425)/.31));
        float squash=strength*(down-.196f*up);
        float flash=strength*smooth((age+23)/23.0)*(1-smooth((phase-.015)/.46));
        // Return to centre before the next anticipation window. No snap at
        // the sign change and no metronome through a break in the music.
        double swingPhase=age/period;
        float sway=(beat%2==0?1:-1)*strength*smooth(swingPhase/.40)*(1-smooth((swingPhase-.40)/.44));
        float turn=.32f+.68f*flash;
        return new Pulse(level,highs,flash,squash,sway,turn,beat,period);
    }

    /** The same angular velocity drives the entire group, including models
     * which enter the view halfway through a turn. Never unwind on an
     * off-beat. When the groove stops, finish in the forward direction. */
    static final class Spin {
        private double angle;
        private long previous=-1;
        void reset() {angle=0;previous=-1;}
        float advance(long time,Pulse pulse) {
            long dt=previous<0?0:Math.clamp(time-previous,0,200);
            previous=time;
            if (pulse.turn()>0) {
                angle=(angle+dt*180*pulse.turn()/Math.clamp(pulse.period(),320,720))%360;
            } else if (angle>0) {
                angle+=dt*.28;
                if (angle>=360) angle=0;
            }
            return (float)angle;
        }
    }
    Pulse sample(long position) {
        long hop=Math.min(lastHop,position/HOP);
        if (hop<0 || hop<lastHop-SLOTS+1) return Pulse.STILL;
        int slot=(int)hop&(SLOTS-1);
        long lead=Math.min(109,Math.round(period*.16));
        for (int i=count-1;i>=Math.max(0,count-hits.length);i--) {
            long age=position-hits[i%hits.length];
            if (age < -lead) continue;
            if (age>period) break;
            return pose(energy[slot],air[slot],age,weights[i%hits.length],i,period);
        }
        return new Pulse(energy[slot],air[slot],0,0,0,0,Math.max(0,count-1),period);
    }
}
