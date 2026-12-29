package dev.limao.cloudvinyl.client;

import com.sun.management.ThreadMXBean;
import java.lang.invoke.*;
import java.lang.management.ManagementFactory;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/**
 * CPU time for actual client stage lookup and 10 ms PCM analysis, without a
 * game, graphics device or network. Run against the unmodified and current
 * classes with the same Java 25 runtime. Static MethodHandles let the same
 * binary exercise the private membership cache of both builds. Stage
 * timings cover membership and falloff queries on fixed layouts, not
 * layout changes, collision checks or rendering. PCM timings include
 * one Pulse sample per hop, with a page boundary every seventh split hop.
 *
 * After gradlew :client:exportTestClasspath, from the root on Linux:
 * CP=client/build/classes/java/main:server/build/classes/java/main:$(cat client/build/test-runtime.txt)
 * javac -proc:none -cp "$CP" -d /tmp/dancebench tools/dsp/DanceBenchmark.java
 * java -Xms160m -Xmx256m -XX:ActiveProcessorCount=2 -Dwarm=7 -Drepeat=15 \
 *      -cp "/tmp/dancebench:$CP" dev.limao.cloudvinyl.client.DanceBenchmark
 */
public final class DanceBenchmark {
    static final ThreadMXBean CPU=ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    static final int WARMUP=Integer.getInteger("warm",5), REPEATS=Integer.getInteger("repeat",11);
    static final int TICKS=96;
    static final List<DanceStage.Show> shows;
    static final MethodHandle make,locate,weight,best,add,rebuild;
    static final VarHandle revision;
    static final Class<?> actor;
    static volatile long sink;
    static int tick;
    static {
        try {
            if (!CPU.isThreadCpuTimeEnabled()) CPU.setThreadCpuTimeEnabled(true);
            if (!CPU.isThreadAllocatedMemoryEnabled()) CPU.setThreadAllocatedMemoryEnabled(true);
            var root=MethodHandles.privateLookupIn(DanceStage.class,MethodHandles.lookup());
            @SuppressWarnings("unchecked")
            var active=(List<DanceStage.Show>)root.findStaticVarHandle(DanceStage.class,"active",List.class).get();
            shows=active;
            revision=root.findStaticVarHandle(DanceStage.class,"revision",int.class);
            actor=Class.forName(DanceStage.class.getName()+"$Participation");
            var own=MethodHandles.privateLookupIn(actor,MethodHandles.lookup());
            make=own.findConstructor(actor,MethodType.methodType(void.class)).asType(MethodType.methodType(Object.class));
            var type=MethodType.methodType(void.class,Vec3.class,double.class,int.class);
            var addType=MethodType.methodType(void.class,BlockPos.class);
            MethodHandle find,commit,place;
            try {
                var layout=Class.forName(DanceStage.class.getName()+"$Layout");
                var instance=root.findStaticVarHandle(DanceStage.class,"layout",layout).get();
                find=MethodHandles.insertArguments(own.findVirtual(actor,"locate",type.insertParameterTypes(0,layout)),1,instance);
                commit=root.findVirtual(layout,"rebuild",MethodType.methodType(void.class,List.class)).bindTo(instance);
                place=root.findVirtual(DanceStage.Show.class,"add",addType.changeReturnType(boolean.class));
            } catch (ClassNotFoundException | NoSuchFieldException test5) {
                find=MethodHandles.dropArguments(own.findVirtual(actor,"locate",type.dropParameterTypes(2,3)),3,int.class);
                commit=MethodHandles.empty(MethodType.methodType(void.class,List.class));
                place=root.findVirtual(DanceStage.Show.class,"add",addType);
            }
            locate=find.asType(type.insertParameterTypes(0,Object.class));
            add=place.asType(addType.insertParameterTypes(0,DanceStage.Show.class));
            rebuild=commit;
            best=own.findGetter(actor,"best",DanceStage.Show.class).asType(MethodType.methodType(DanceStage.Show.class,Object.class));
            weight=own.findGetter(actor,"weight",float.class).asType(MethodType.methodType(float.class,Object.class));
        } catch (ReflectiveOperationException e) {throw new AssertionError(e);}
    }

    interface Work {long run() throws Throwable;}
    static void measure(String label,int operations,Work work) throws Throwable {
        long[] timings=new long[REPEATS];
        long total=0;
        long checksum=0;
        for (int i=-WARMUP;i<REPEATS;i++) {
            long bytes=CPU.getCurrentThreadAllocatedBytes();
            long start=CPU.getCurrentThreadCpuTime();
            long sum=work.run();
            long elapsed=CPU.getCurrentThreadCpuTime()-start;
            long used=CPU.getCurrentThreadAllocatedBytes()-bytes;
            sink=sum;
            if (i>=0) {
                if (i>0 && checksum!=sum) throw new AssertionError("Unstable "+label);
                checksum=sum;
                timings[i]=elapsed;
                total+=used;
            }
        }
        Arrays.sort(timings);
        System.out.printf(Locale.ROOT,"%s,%d,%.2f,%.2f,%.3f,%d%n",label,operations,
            timings[REPEATS/2]/(double)operations,timings[(REPEATS-1)*95/100]/(double)operations,
            total/((double)operations*REPEATS),checksum);
    }

    static Object[] actors(int count) throws Throwable {
        Object[] entries=new Object[count];
        for (int i=0;i<count;i++) entries[i]=(Object)make.invokeExact();
        return entries;
    }
    static void layout(int lamps,int channels) throws Throwable {
        shows.clear();
        for(int i=0;i<channels;i++) shows.add(new DanceStage.Show(i+1));
        int rows=(int)Math.sqrt(lamps);
        for(int i=0;i<lamps;i++) {
            int x=i%rows,z=i/rows;
            add.invokeExact(shows.get((x*3+z*5)%channels),new BlockPos((x-rows/2)*4,7,(z-rows/2)*4));
        }
        // Optional layout commit in newer builds. Lamp positions remain
        // fixed through every query, just as in an installed lighting rig.
        rebuild.invokeExact(shows);
    }
    static void stage(String label,int count,int lamps,int channels,int mode,int passes,double radius) throws Throwable {
        layout(lamps,channels);
        var entries=actors(count);
        var positions=new Vec3[TICKS][count];
        var random=new Random(2835);
        double side=(Math.sqrt(lamps)-1)*4+6;
        for (int i=0;i<count;i++) {
            double x=(random.nextDouble()-.5)*side,z=(random.nextDouble()-.5)*side;
            Vec3 start=new Vec3(x,0,z);
            double angle=random.nextDouble()*2*Math.PI;
            for (int t=0;t<TICKS;t++) {
                double travel=3.6*Math.sin(angle+t*.062);
                positions[t][i]=switch(mode) {
                    case 0->start;
                    case 1->new Vec3(x,0,z);
                    case 2->new Vec3(x+travel,0,z+3.1*Math.cos(angle+t*.065));
                    default->new Vec3((random.nextDouble()-.5)*side,0,(random.nextDouble()-.5)*side);
                };
            }
        }
        int batch=Math.max(1,1024/count);
        measure(label,count*TICKS*passes*batch,()->{
            long sum=1;
            for(int r=0;r<batch;r++) for (var row:positions) {
                revision.set(++tick);
                for (int p=0;p<passes;p++) for(int i=0;i<count;i++) {
                    Object entry=entries[i];
                    locate.invokeExact(entry,row[i],radius,tick);
                    var chosen=(DanceStage.Show)best.invokeExact(entry);
                    float value=(float)weight.invokeExact(entry);
                    sum=31*sum+(chosen==null?0:chosen.run)*32767+Float.floatToRawIntBits(value);
                }
            }
            return sum;
        });
    }
    static void pcm(int rate,int split) throws Throwable {
        int size=rate/100;
        final int pages=127;
        var data=new byte[pages][2*size];
        var tail=new byte[pages][2*size];
        var rng=new Random(1337);
        for(int i=0;i<pages;i++) {rng.nextBytes(data[i]);rng.nextBytes(tail[i]);}
        var detector=new BeatTrack();
        int hops=4096;
        measure("pcm_"+rate+(split==0?"":"_split"),hops,()->{
            detector.reset(-1);
            long hash=0;
            for(int i=0;i<hops;i++) {
                int page=i%pages,rest=split!=0 && i%7==0?size/3:0;
                detector.push(i*10L,rate,data[page],0,size-rest,tail[page],rest);
                var pulse=detector.sample(Math.max(0,i*10L-140));
                hash=31*hash+Float.floatToRawIntBits(pulse.level());
                hash=31*hash+Float.floatToRawIntBits(pulse.highs());
                hash=31*hash+Float.floatToRawIntBits(pulse.squash());
            }
            return hash;
        });
    }
    public static void main(String[] args) throws Throwable {
        System.out.println("workload,operations,median_ns_per_op,p95_ns_per_op,bytes_per_op,checksum");
        if (args.length==0 || args[0].equals("stage")) {
            stage("walk_64_8_warm",64,64,8,2,1,64);
            stage("walk_64_single_lamp",64,1,1,2,1,64);
            stage("walk_64_4",64,4,4,2,1,64);
            stage("still_64_1",64,64,1,0,1,64);
            stage("walk_64_1",64,64,1,2,1,64);
            stage("walk_64_1_boundary",64,64,1,2,1,8);
            stage("still_64_8",64,64,8,0,1,64);
            stage("walk_64_8",64,64,8,2,1,64);
            stage("walk_64_8_passes4",64,64,8,2,4,64);
            stage("walk_64_8_boundary",64,64,8,2,1,8);
            stage("still_512_16",512,256,16,0,1,64);
            stage("equals_512_16",512,256,16,1,1,64);
            stage("walk_512_16",512,256,16,2,1,64);
            stage("random_512_16",512,256,16,3,1,64);
        }
        if (args.length==0 || args[0].equals("pcm")) {
            pcm(48000,0);
            pcm(44100,1);
            pcm(48000,1);
            pcm(96000,1);
            pcm(192000,1);
        }
    }
}
