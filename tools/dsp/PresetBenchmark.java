package dev.limao.cloudvinyl.client;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Locale;
import java.util.Random;
import static dev.limao.cloudvinyl.client.AcousticMaterial.STONE;

/**
 * Run with either the current client or an older client on the class path.
 * Uses a block lookup with no world, renderer, audio device or media service.
 */
public final class PresetBenchmark {
    private static final ThreadMXBean CPU=ManagementFactory.getThreadMXBean();
    private static final int TICKS=800, WARMUP_TASKS=864, PASSES=9;
    private static volatile long sink;

    private enum Place implements RoomSampler.Surface {
        FIELD, COURT, PARTITION;
        boolean closed;
        @Override public int at(int x,int y,int z) {
            if (y<0) return STONE.code;
            if (this==FIELD) return 0;
            if ((Math.abs(x)==7 || Math.abs(z)==7) && y<12) return STONE.code;
            if (this==PARTITION && (y==6 || z==0 && (closed || x!=2 || y>2))) return STONE.code;
            return 0;
        }
    }

    // Isolate references to the new settings so the same driver also runs on 1.0.4.
    private static final class Presets {
        static void apply(AcousticScene scene,String id) {
            scene.configure(AcousticSettings.DEFAULT.with(AcousticSettings.Quality.valueOf(id)));
        }
    }
    private static final class Task {
        final Place place;
        final int count;
        final String mode;
        final boolean moving;
        final long[] cpu=new long[PASSES];
        long visits,quiet,deferred,completed;
        int maxReads;
        Task(Place place,int count,String mode,boolean moving) {
            this.place=place;this.count=count;this.mode=mode;this.moving=moving;
        }
        void run(int pass) {
            var scene=new AcousticScene(7);
            boolean tracing=!mode.equals("LIGHT");
            if (tracing && !mode.equals("BASELINE")) Presets.apply(scene,mode);
            var voices=new AcousticScene.Source[count];
            for (int i=0;i<count;i++) voices[i]=new AcousticScene.Source(i-count/2,0,2);
            int reads=0,peak=0,idle=0;
            place.closed=false;
            long before=CPU.getCurrentThreadCpuTime();
            for (int tick=0;tick<TICKS;tick++) {
                double x=moving?.5+(Math.abs(tick%80-40)-20)*.175:.5;
                if (place==Place.PARTITION && moving && tick%40==20) {
                    place.closed=!place.closed;
                    for (int y=0;y<3;y++) scene.changed(2,y,0);
                }
                for (var source:voices) {
                    double dx=source.x+.5-x;
                    scene.add(source,Math.sqrt(dx*dx+49+1.12*1.12));
                }
                // Match the game at 20 ticks/s and a 65% send. Disable the time
                // cutoff so a slow host cannot change the workload being timed.
                scene.update(place,x,1.62,-4.5,tick*50L,false,.65f,tracing,0);
                reads+=scene.reads;
                peak=Math.max(peak,scene.reads);
                if (scene.reads==0) idle++;
            }
            long elapsed=CPU.getCurrentThreadCpuTime()-before;
            if (elapsed<=0 || peak>AcousticScene.MAX_READS || reads==0 ||
                    tracing!=(scene.completed>0) || tracing!=(scene.rays>0)) throw new AssertionError(mode);
            for (var voice:voices) {
                if (tracing && voice.result==null) throw new AssertionError("Missing listener path");
                sink+=Float.floatToIntBits(voice.profile.wet());
            }
            if (pass<0) return;
            cpu[pass]=elapsed;
            visits+=reads;
            maxReads=Math.max(maxReads,peak);
            quiet+=idle;
            completed+=scene.completed;
            deferred+=scene.exhaustions;
        }
        String row() {
            var sorted=cpu.clone();
            Arrays.sort(sorted);
            return String.format(Locale.ROOT,
                "{\"place\":\"%s\",\"voices\":%d,\"moving\":%b,\"mode\":\"%s\",\"cpuUsPerTick\":%.4f,"+
                "\"meanReads\":%.2f,\"maxReads\":%d,\"idleFraction\":%.4f,\"fields\":%d,\"deferred\":%d,\"cpuNs\":%s}",
                place,count,moving,mode,sorted[PASSES/2]*.001/TICKS,visits/(double)(TICKS*PASSES),
                maxReads,quiet/(double)(TICKS*PASSES),completed,deferred,Arrays.toString(cpu));
        }
    }
    public static void main(String[] args) {
        if (!CPU.isCurrentThreadCpuTimeSupported()) throw new UnsupportedOperationException("Thread CPU time");
        if (!CPU.isThreadCpuTimeEnabled()) CPU.setThreadCpuTimeEnabled(true);
        var tasks=new ArrayList<Task>();
        for (var place:Place.values()) for (int n:new int[]{1,7}) for (boolean moving:new boolean[]{false,true})
            for (String mode:args) tasks.add(new Task(place,n,mode,moving));
        // The baseline has two modes and the preview has six. Warm the same
        // number of ticks in both VMs, independent of the length of the menu.
        int warmup=Math.ceilDiv(WARMUP_TASKS,tasks.size());
        var random=new Random(Integer.getInteger("benchmark.trial",0));
        var order=new ArrayList<>(tasks);
        for (int i=-warmup;i<PASSES;i++) {
            Collections.shuffle(order,random);
            for (var task:order) task.run(i);
        }
        System.out.println("{\"ticksPerPass\":"+TICKS+",\"passes\":"+PASSES+",\"warmup\":"+warmup+
            ",\"warmupTicks\":"+(warmup*tasks.size()*TICKS)+
            ",\"rows\":["+String.join(",\n",tasks.stream().map(Task::row).toList())+"]}");
    }
}
