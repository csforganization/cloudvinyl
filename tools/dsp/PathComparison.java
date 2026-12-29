package dev.limao.cloudvinyl.client;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.nio.*;
import java.util.*;
import static dev.limao.cloudvinyl.client.RoomReverb.*;

/** Replay measured acoustic profiles at the actual traced page sizes. No game, network or audio device. */
public final class PathComparison {
    static final int HZ=48000, WARM=84, STEPS=240;
    static final ThreadMXBean CPU=ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    static final String BACKEND=initialize();
    static String initialize() {
        NativeReverb.enable(true);
        var k=NativeReverb.backend();
        if (k==NativeReverb.Backend.JAVA) throw new IllegalStateException("Native backend unavailable");
        if (!CPU.isThreadCpuTimeEnabled()) CPU.setThreadCpuTimeEnabled(true);
        if (!CPU.isThreadAllocatedMemoryEnabled()) CPU.setThreadAllocatedMemoryEnabled(true);
        return k.label;
    }
    static Profile profile(String raw) {
        String[] fields=raw.split(",");
        if (fields.length!=21) throw new IllegalArgumentException(raw);
        float[] f=new float[20];
        for (int i=0;i<f.length;i++) f[i]=Float.parseFloat(fields[i+1]);
        return new Profile(Space.valueOf(fields[0]),f[0],f[1],f[2],f[3],f[4],f[5],
            new Pattern(f[6],f[7],f[8],f[9],f[10],f[11],f[12],f[13],f[14],f[15],f[16],f[17]),f[18],f[19]);
    }
    static String run(Profile[] targets,int voices,boolean moving,boolean reserve) {
        // Exercise the exact normal and slow-render queue decisions from the shipped client.
        var queue=new PlaybackQueue();
        long now=2_000_000_000L;
        queue.written(14,now-190_000_000L);
        if (reserve) queue.due(true,now,now-180_000_000L);
        int pages=queue.pages(true,true,now), count=HZ/pages;
        var noise=new Random(155);
        var input=new byte[voices][2*count];
        var output=new ByteBuffer[2][voices];
        var processors=new RoomEffect[2][voices];
        long[][] cost=new long[2][STEPS];
        long[] bytes=new long[2];
        for (int k=0;k<2;k++) for (int v=0;v<voices;v++) {
            output[k][v]=ByteBuffer.allocateDirect(2*count).order(ByteOrder.nativeOrder());
            processors[k][v]=new RoomEffect(HZ);
        }
        Profile[] profiles=new Profile[voices];
        for (int n=-WARM;n<STEPS;n++) {
            for (int v=0;v<voices;v++) {
                noise.nextBytes(input[v]);
                profiles[v]=targets[moving?((n+WARM)/2+v)%targets.length:0];
            }
            for (int side=0;side<2;side++) {
                // Give each set of cursors only its own backend, alternating order.
                int k=(side+n)&1;
                NativeReverb.enable(k==1);
                long beforeBytes=CPU.getCurrentThreadAllocatedBytes();
                long start=CPU.getCurrentThreadCpuTime();
                for (int v=0;v<voices;v++) {
                    var pcm=output[k][v].clear().put(input[v]);
                    if (!processors[k][v].process(pcm,profiles[v])) throw new AssertionError("Effect disabled");
                }
                long elapsed=CPU.getCurrentThreadCpuTime()-start;
                long allocated=CPU.getCurrentThreadAllocatedBytes()-beforeBytes;
                if (n>=0) {
                    cost[k][n]=elapsed;
                    bytes[k]+=allocated;
                }
            }
            for (int v=0;v<voices;v++) {
                if (!processors[0][v].backend().equals("Java") || !processors[1][v].backend().equals(BACKEND))
                    throw new AssertionError("Unexpected backend");
                if (output[0][v].flip().mismatch(output[1][v].flip())!=-1)
                    throw new AssertionError("Different PCM in voice "+v+" page "+n);
            }
        }
        var rows=new ArrayList<String>();
        for (int k=0;k<2;k++) {
            Arrays.sort(cost[k]);
            double mean=Arrays.stream(cost[k]).average().orElseThrow();
            rows.add(String.format(Locale.ROOT,
                "\"%s\":{\"oneCorePercent\":%.5f,\"medianUs\":%.3f,\"p95Us\":%.3f,\"p99Us\":%.3f,\"heapBytesPerBatch\":%.2f}",
                k==0?"java":"native",mean*HZ/(count*1e7),cost[k][STEPS/2]*.001,cost[k][STEPS*95/100-1]*.001,
                cost[k][(STEPS*99+99)/100-1]*.001,bytes[k]/(double)STEPS));
        }
        return String.format(Locale.ROOT,
            "{\"voices\":%d,\"moving\":%s,\"reserve\":%s,\"frames\":%d,\"checked\":%d,%s}",
            voices,moving,reserve,count,(WARM+STEPS)*voices*count,String.join(",",rows));
    }
    public static void main(String[] args) {
        var data=Arrays.stream(args).map(PathComparison::profile).toArray(Profile[]::new);
        if (data[0].space()!=Space.HALL) throw new AssertionError("Expected a concert hall");
        run(data,7,true,false);
        var rows=new ArrayList<String>();
        for (int n:new int[]{1,7}) for (boolean moving:new boolean[]{false,true})
            rows.add(run(data,n,moving,false));
        rows.add(run(data,7,true,true));
        System.out.printf(Locale.ROOT,
            "{\"hz\":%d,\"warmup\":%d,\"iterations\":%d,\"backend\":\"%s\",\"runs\":[%s]}%n",
            HZ,WARM,STEPS,BACKEND,String.join(",",rows));
    }
}
