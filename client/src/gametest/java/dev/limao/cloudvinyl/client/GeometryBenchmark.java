package dev.limao.cloudvinyl.client;

import java.lang.management.ManagementFactory;
import java.util.*;
import static dev.limao.cloudvinyl.client.RoomSampler.*;

/** Headless path scheduling and first-hit control. No game renderer or mixer. */
public final class GeometryBenchmark {
    private static volatile long check;
    private static final int[] blocks=new int[64*32*64];
    private static final Surface lab=(x,y,z)-> {
        if ((x|y|z)<0||x>=64||y>=32||z>=64) return -1;
        return blocks[x+64*(y+32*z)];
    };
    private static final java.lang.management.ThreadMXBean cpu=ManagementFactory.getThreadMXBean();
    private static void grid(boolean hall) {
        for (int z=0;z<64;z++) for (int y=0;y<32;y++) for (int x=0;x<64;x++) {
            boolean solid=x*y*z==0 || x==63 || y==31 || z==63 ||
                (hall?x==46 || x==18 || y==13 || z==5 || z==59 || z==32 && x!=32 : x==42 && z%8==2 || z==25 && y>16);
            blocks[x+64*(y+32*z)]=solid?94:0;
        }
    }
    private static void firstHits() {
        var ray=new VoxelRay();
        ray.diffuse();
        var dirs=new double[3*2048];
        int seed=11655;
        for (int i=0;i<dirs.length;i++) {
            seed=1664525*seed+1013904223;
            dirs[i]=((seed>>>8)-8388608+.5)/8388608.;
        }
        grid(false);
        var rows=new ArrayList<String>();
        for (int count:new int[]{4,24,84,256,1024,2048}) {
            long[] samples=new long[151];
            int repeats=Math.max(1,120/count);
            long sum=0;
            for (int round=-150;round<samples.length;round++) {
                long t=System.nanoTime();
                for (int k=0;k<repeats;k++) for (int i=0;i<count*3;i+=3) {
                    double dx=dirs[i],dy=dirs[i+1],dz=dirs[i+2];
                    double scale=34/Math.max(Math.abs(dx),Math.max(Math.abs(dy),Math.abs(dz)));
                    int hit=ray.cast(lab,32.5,11.5,32.5,32.5+dx*scale,11.5+dy*scale,32.5+dz*scale,false);
                    if (hit<=0) throw new AssertionError("Missing boundary");
                    sum+=ray.x+64*(ray.y+32*ray.z);
                }
                if (round>=0) samples[round]=(System.nanoTime()-t)/repeats;
            }
            check+=sum;
            Arrays.sort(samples);
            rows.add(String.format(Locale.ROOT,"{\"rays\":%d,\"medianUs\":%.3f,\"p95Us\":%.3f}",count,
                samples[75]*.001,samples[143]*.001));
        }
        System.out.println("{\"firstHits\":["+String.join(",",rows)+"],");
    }
    public static void main(String[] args) {
        if (!cpu.isThreadCpuTimeEnabled()) cpu.setThreadCpuTimeEnabled(true);
        firstHits();
        grid(true);
        final int ticks=2000,iterations=8;
        var rows=new ArrayList<String>();
        for (int n:new int[]{1,7}) for (boolean moving:new boolean[]{false,true}) for (boolean tracing:new boolean[]{false,true}) {
            var scene=new AcousticScene(7);
            var voices=new AcousticScene.Source[n];
            for (int i=0;i<n;i++) voices[i]=new AcousticScene.Source(29+i,1,38);
            long[] samples=new long[iterations];
            long visits=0,max=0,quiet=0;
            for (int run=-4;run<iterations;run++) {
                long t=cpu.getCurrentThreadCpuTime();
                for (int i=0;i<ticks;i++) {
                    int step=(run+4)*ticks+i;
                    double x=moving?32.5+((Math.abs(step%80-40)-20)*.24):32.5;
                    if (moving && step%17==0) {
                        blocks[32+64*(2+32*32)]=step%2==0?94:0;
                        scene.changed(32,2,32);
                    }
                    for (var s:voices) scene.add(s,10);
                    scene.update(lab,x,2.62,26.5,step*50L,false,1,tracing,0);
                    if (run>=0) {
                        max=Math.max(max,scene.reads);
                        visits+=scene.reads;
                        if (scene.reads==0) quiet++;
                    }
                }
                if (run>=0) samples[run]=cpu.getCurrentThreadCpuTime()-t;
                check+=scene.rays+scene.completed+(long)(voices[0].profile.wet()*10000);
            }
            Arrays.sort(samples);
            double micros=(samples[3]+samples[4])*.0005/ticks;
            if (max>AcousticScene.MAX_READS) throw new AssertionError("Unbounded scan");
            rows.add(String.format(Locale.ROOT,"{\"sources\":%d,\"moving\":%b,\"tracing\":%b,\"cpuUsPerTick\":%.4f,"+
                "\"oneCorePercentAt20Tps\":%.5f,\"meanReads\":%.1f,\"maxReads\":%d,\"idleFraction\":%.3f}",
                n,moving,tracing,micros,micros*.002,visits/(double)(iterations*ticks),max,quiet/(double)(iterations*ticks)));
        }
        System.out.println("\"scheduler\":["+String.join(",\n",rows)+"],\"result\":\"pass\"}");
    }
}
