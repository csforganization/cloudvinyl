package dev.limao.cloudvinyl.client;

import java.lang.management.ManagementFactory;
import java.nio.*;
import java.util.*;
import static dev.limao.cloudvinyl.client.RoomReverb.*;

/** Developer benchmark only. The scalar comparator lives only in the offline test directory. */
public final class NativeComparison {
    private static native long create(float[] settings);
    private static native void release(long handle);
    private static native boolean run(long handle, ByteBuffer pcm, int count, float[] changed);
    static final int WARM=66, STEPS=90;
    static final String[] NAMES={"java","scalar","sse2","avx2"};
    static final Room HALL=new Room(Space.HALL,1,.65f,24,44,15,8,1,1.5f,.58f,0,Walls.NONE);
    static final Room CAVE=new Room(Space.CAVE,1,.94f,25,48,16,4,1,1.5f,.94f,0,Walls.NONE);
    static final Profile[] TARGETS={Profile.between(HALL,HALL,20,false,1),Profile.between(CAVE,CAVE,7,false,1),
        Profile.between(CAVE,CAVE,8,true,1)};
    static final float[] TIMES={19.13f,22.43f,26.17f,29.71f,33.91f,37.37f,42.23f,47.11f,3.71f,5.39f,1.63f,7.13f};
    private static int samples(int hz,float ms) {return Math.max(1,Math.round(hz*ms*.001f));}
    private static float alpha(int hz,float cutoff) {return (float)-Math.expm1(-2*Math.PI*cutoff/hz);}
    private static float[] pack(int hz,Profile p) {
        var pattern=p.pattern();
        float[] out=new float[50];
        out[0]=p.wet()>0?1:0;out[1]=p.immersion();out[2]=alpha(hz,p.toneHz());out[3]=alpha(hz,p.cutoffHz());
        float[] times={pattern.a(),pattern.b(),pattern.c(),pattern.d(),pattern.e(),pattern.pre()};
        for (int i=0;i<times.length;i++) out[4+i]=samples(hz,times[i]);
        System.arraycopy(new float[]{pattern.g1(),pattern.g2(),pattern.g3(),pattern.g4(),pattern.g5(),pattern.tail()},0,out,10,6);
        for (int i=10;i<=15;i++) out[i]*=p.wet();
        for (int i=0;i<TIMES.length;i++) out[36+i]=samples(hz,TIMES[i])|1;
        for (int i=0;i<8;i++) {
            float seconds=out[36+i]/hz;
            out[16+i]=(float)Math.pow(.001,seconds/p.decaySec());
            out[24+i]=(float)Math.pow(.001,seconds/(p.decaySec()*(1+p.warmth())))-out[16+i];
        }
        out[32]=alpha(hz,1650);out[33]=alpha(hz,315);out[34]=1f/samples(hz,88);out[35]=16f/samples(hz,38);
        out[48]=Integer.highestOneBit(samples(hz,216))<<1;
        out[49]=Integer.highestOneBit((int)out[43])<<1;
        return out;
    }
    private static final java.lang.management.ThreadMXBean CPU=ManagementFactory.getThreadMXBean();
    private static String test(int hz,int voices,boolean moving) {
        var rng=new Random(hz+voices);
        int count=hz/6;
        var java=new RoomReverb[voices];
        long[] handles=new long[voices];
        var kernels=new NativeReverb[2][voices];
        ByteBuffer[][] blocks=new ByteBuffer[4][voices];
        byte[][] input=new byte[voices][count*2];
        long[][] elapsed=new long[4][STEPS];
        int[] difference=new int[3];
        long[] errors=new long[3];
        long checked=0;
        var config=pack(hz,TARGETS[0]);
        try {
            for(int n=0;n<voices;n++) {
                java[n]=new RoomReverb(hz,TARGETS[0]);
                for (int k=0;k<4;k++) {
                    blocks[k][n]=ByteBuffer.allocateDirect(count*2).order(ByteOrder.nativeOrder());
                    if (k==1 && (handles[n]=create(config))==0) throw new IllegalStateException("native allocation");
                    if (k>=2) kernels[k-2][n]=new NativeReverb(hz,k==2?NativeReverb.Backend.SSE2:NativeReverb.Backend.AVX2);
                }
            }
            int last=0;
            for(int step=0;step<WARM+STEPS;step++) {
                for (byte[] b:input) rng.nextBytes(b);
                int target=moving?(step/3)%3:0;
                for(int side=0;side<4;side++) {
                    int k=(step+side)%4;
                    long before=CPU.getCurrentThreadCpuTime();
                    for(int n=0;n<voices;n++) {
                        var buffer=blocks[k][n];
                        buffer.clear().put(input[n]);
                        if(k==0) java[n].process(buffer,TARGETS[target]);
                        else if (k>=2) kernels[k-2][n].process(buffer,TARGETS[target]);
                        else if (!run(handles[n],buffer,count,target==last?null:pack(hz,TARGETS[target])))
                            throw new IllegalStateException("JNI rejected input");
                    }
                    long time=CPU.getCurrentThreadCpuTime()-before;
                    if(step>=WARM) elapsed[k][step-WARM]=time;
                }
                last=target;
                // Check every actual PCM buffer, including warm-up, outside timing.
                for(int n=0;n<voices;n++) {
                    var reference=blocks[0][n].rewind();
                    for(int k=1;k<=3;k++) {
                        var test=blocks[k][n].rewind();
                        if (reference.mismatch(test)<0) continue;
                        for(int i=0;i<count*2;i+=2) {
                            int delta=Math.abs(reference.getShort(i)-test.getShort(i));
                            difference[k-1]=Math.max(difference[k-1],delta);
                            if(delta!=0) errors[k-1]++;
                        }
                    }
                    checked+=count;
                }
            }
        } finally {
            for(long handle:handles) if(handle!=0) release(handle);
        }
        var fields=new ArrayList<String>();
        for(int k=0;k<4;k++) {
            Arrays.sort(elapsed[k]);
            double median=elapsed[k][STEPS/2]/1e6;
            double mean=Arrays.stream(elapsed[k]).average().orElseThrow()/1e6;
            fields.add(String.format(Locale.ROOT,
                "\"%s\":{\"medianMs\":%.6f,\"p95Ms\":%.6f,\"oneCorePercent\":%.5f,\"maxError\":%d,\"different\":%d}",
                NAMES[k],median,elapsed[k][(int)(STEPS*.95)]/1e6,mean*hz/(10*count),k==0?0:difference[k-1],k==0?0:errors[k-1]));
        }
        return String.format(Locale.ROOT,"{\"hz\":%d,\"voices\":%d,\"moving\":%s,\"checked\":%d,%s}",
            hz,voices,moving,checked,String.join(",",fields));
    }
    public static void main(String[] argv) {
        System.load(argv[0]);
        NativeReverb.enable(true);
        if (NativeReverb.backend()!=NativeReverb.Backend.AVX2) throw new IllegalStateException("Expected AVX2");
        if(!CPU.isCurrentThreadCpuTimeSupported()) throw new UnsupportedOperationException();
        if(!CPU.isThreadCpuTimeEnabled()) CPU.setThreadCpuTimeEnabled(true);
        test(48000,7,true); // Give the JIT a representative mix of profiles before sampling.
        var data=new ArrayList<String>();
        for(int hz:new int[]{44100,48000,96000,192000}) for(int n:new int[]{1,7}) data.add(test(hz,n,false));
        data.add(test(48000,7,true));
        System.out.println("{\"warmup\":"+WARM+",\"iterations\":"+STEPS+",\"runs\":["+String.join(",\n",data)+"]}");
    }
}
