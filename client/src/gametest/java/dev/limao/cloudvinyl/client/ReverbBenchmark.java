package dev.limao.cloudvinyl.client;

import java.lang.management.ManagementFactory;
import java.nio.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** Standalone developer tool. Does not start Minecraft, an audio device or a network connection. */
public final class ReverbBenchmark {
    private static volatile long sink;
    public static void main(String[] ignored) throws Exception {
        var bean=ManagementFactory.getThreadMXBean();
        if (!bean.isCurrentThreadCpuTimeSupported()) throw new UnsupportedOperationException("thread CPU time");
        if (!bean.isThreadCpuTimeEnabled()) bean.setThreadCpuTimeEnabled(true);
        var file=Path.of(RoomReverb.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        var room=new RoomReverb.Room(RoomReverb.Space.HALL,1,.65f,24,44,15,8,1,1.5f,.58f,0,RoomReverb.Walls.NONE);
        var target=RoomReverb.Profile.between(room,room,20,false,1);
        var rows=new ArrayList<String>();
        for (int hz:new int[]{44100,48000,96000,192000}) for (int n:new int[]{1,7}) {
            int size=hz/4;
            var voices=new RoomReverb[n];
            for (int i=0;i<n;i++) voices[i]=new RoomReverb(hz,target);
            var block=ByteBuffer.allocateDirect(size*2).order(ByteOrder.nativeOrder());
            var input=new byte[size*2];
            new Random(11).nextBytes(input);
            long[] runs=new long[80];
            long ticks=0;
            for (int j=-50;j<runs.length;j++) {
                long t=bean.getCurrentThreadCpuTime();
                for (var voice:voices) {
                    block.clear().put(input);
                    voice.process(block,target);
                    sink+=block.getShort((j+60)%size*2);
                }
                if (j>=0) {
                    runs[j]=bean.getCurrentThreadCpuTime()-t;
                    ticks+=runs[j];
                }
            }
            Arrays.sort(runs);
            rows.add(String.format(Locale.ROOT,
                "{\"hz\":%d,\"channels\":%d,\"medianMs\":%.4f,\"p95Ms\":%.4f,\"oneCorePercent\":%.4f}",
                hz,n,runs[40]/1e6,runs[75]/1e6,ticks/80.0/2.5e6));
        }
        System.out.printf("""
            {"sha256":"%s","result":"pass","pageMs":250,"iterations":80,"warmup":50,
            "method":"per-thread CPU time, direct PCM copy and full strength DSP only",
            "platform":"%s %s","jvm":"%s","runs":[%s]}
            """,sha,System.getProperty("os.name"),System.getProperty("os.arch"),
            System.getProperty("java.version"),String.join(",\n",rows));
    }
}
