package dev.limao.cloudvinyl.client;

import com.sun.management.OperatingSystemMXBean;
import com.sun.management.ThreadMXBean;
import dev.limao.cloudvinyl.music.PlaybackPlan;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.zip.CRC32;

/**
 * Standalone Java 25 benchmark. Compile against the two main class directories
 * and client/build/test-runtime.txt. No Minecraft process, network or sound card.
 * Generate the public fixture with
 * ffmpeg -v error -f lavfi -i anoisesrc=duration=300:sample_rate=48000:amplitude=0.03:seed=2321
 *   -ac 2 -threads 1 -c:a aac -b:a 288k -movflags +empty_moov+default_base_moof+dash
 *   -frag_duration 500000 -f mp4 fragmented.m4a
 * Run with [-Dwarmup=2 -Druns=5] and the path to the generated fixture.
 * Optional CV_SAMPLE_M4A is tested separately, with no path, metadata or checksum logged.
 * -Dseek=true instead measures cold playheads seeking through the generated fixture.
 */
public final class MediaBenchmark {
    private static final OperatingSystemMXBean OS=ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class);
    private static final ThreadMXBean THREADS=ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    private static final int WARMUP=Integer.getInteger("warmup",2), RUNS=Integer.getInteger("runs",5);

    // Count the entire JVM, including the virtual decoder and I/O reader.
    private record Start(long cpu,long alloc,long wall) {
        static Start now() {
            return new Start(OS.getProcessCpuTime(),THREADS.getTotalThreadAllocatedBytes(),System.nanoTime());
        }
        void print(String source,int run,String operation,long checksum) {
            var end=now();
            if (run<=0) return;
            System.out.printf(Locale.ROOT,"%s,%d,%s,%.2f,%.3f,%.2f,%s%n",source,run,operation,
                (end.cpu-cpu)/1e6,(end.alloc-alloc)/1048576d,(end.wall-wall)/1e6,
                source.equals("generated") && checksum>=0?Long.toHexString(checksum):"-");
        }
    }

    private static long decode(CustomMedia.Tested tested,boolean stereo) throws Exception {
        var track=tested.track("Signal","");
        // Freeze the initial position to sample zero for repeatable mono mixes.
        var clock=new PlaybackClock();
        clock.change(true,0);
        try (var session=new AudioSession(track.id(),stereo,CustomMedia.plan(track,stereo));
             var pipe=new AudioPipe(clock).prepare(session,0,0).get(20,TimeUnit.SECONDS)) {
            var output=ByteBuffer.allocate(65536);
            var crc=new CRC32();
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(90);
            while (true) {
                if (System.nanoTime()>deadline) throw new AssertionError("Decode timeout");
                // Drain the real decoder ring faster than real time. Skip the
                // vanilla underrun concealment and any OpenAL/device processing.
                boolean ended=pipe.window.ended;
                pipe.window.copy(pipe,output.clear());
                if (output.position()!=0) crc.update(output.flip());
                else if (ended) break;
                else LockSupport.parkNanos(200_000);
            }
            if (pipe.error()!=null || pipe.window.failure!=null || session.decoders()!=1 ||
                    Math.abs(pipe.cursor*1000L/tested.ref().rate()-tested.duration())>2)
                throw new AssertionError("Incomplete decoder output");
            return crc.getValue();
        }
    }

    private static void run(String source,String path,int iteration) throws Exception {
        var start=Start.now();
        try (var tested=CustomMedia.inspect(false,path,s->{})) {
            if (tested.ref().format()!=PlaybackPlan.Codec.M4A) throw new AssertionError("Expected AAC");
            start.print(source,iteration,"inspect",-1);
            for (boolean stereo:new boolean[]{true,false}) {
                start=Start.now();
                long crc=decode(tested,stereo);
                start.print(source,iteration,stereo?"preview":"mono",crc);
            }
        } finally { CustomMedia.clear(); }
    }

    private static void seek(String fixture) throws Exception {
        try (var tested=CustomMedia.inspect(false,fixture,s->{})) {
            var track=tested.track("Signal","");
            for (int i=1-WARMUP;i<=RUNS;i++) {
                var start=Start.now();
                for (int offset:new int[]{130000,286000,294000,24140}) {
                    Thread worker;
                    try (var session=new AudioSession(track.id(),true,CustomMedia.plan(track,true));
                         var pipe=new AudioPipe().prepare(session,offset,0).get(20,TimeUnit.SECONDS)) {
                        worker=pipe.window.worker;
                        if (pipe.startMs()!=offset || pipe.read(8192).remaining()!=8192 || pipe.error()!=null)
                            throw new AssertionError("Invalid seek");
                    }
                    worker.join(5000);
                    if (worker.isAlive()) throw new AssertionError("Decoder did not stop");
                }
                start.print("generated",i,"four_seeks",-1);
            }
        } finally {CustomMedia.clear();}
    }

    public static void main(String[] args) throws Exception {
        if (!THREADS.isThreadAllocatedMemoryEnabled()) THREADS.setThreadAllocatedMemoryEnabled(true);
        String sample=System.getenv("CV_SAMPLE_M4A");
        System.out.println("source,iteration,operation,cpu_ms,alloc_MiB,elapsed_ms,generated_crc32");
        if (Boolean.getBoolean("seek")) { seek(args[0]);return; }
        for (int i=1-WARMUP;i<=RUNS;i++) {
            if (args.length>0) run("generated",args[0],i);
            if (sample!=null && !sample.isBlank()) {
                try {run("private",sample,i);}
                catch (Exception e) {throw new AssertionError("Local M4A check failed: "+e.getClass().getSimpleName());}
            }
        }
    }
}
