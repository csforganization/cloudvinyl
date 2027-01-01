package dev.limao.cloudvinyl.client;

import static dev.limao.cloudvinyl.client.RoomReverb.*;
import static dev.limao.cloudvinyl.client.RoomSampler.*;
import static dev.limao.cloudvinyl.client.AcousticSettings.Parameter.REFLECTIONS;

/**
 * Scheduled on the client tick. At most two full source paths, one emitter
 * survey and one small group of diffuse paths per tick. Direct startup
 * segments share the same hard budget as the full path solver.
 */
final class AcousticScene {
    static final int MAX_READS=2048;
    static final long SLICE_NS=300_000L;
    private static final class Exhausted extends RuntimeException {
        Exhausted() {super(null,null,false,false);}
    }
    private static final Exhausted STOP=new Exhausted();
    private static final class Budget implements Surface {
        Surface level;
        // Cyclic 64 x 32 x 64 bit masks. A distant alias only causes an
        // extra check, never a missed hit. Retain the last sweep during
        // rotation so even a stationary door remains watched.
        long[] seen,prior;
        long rotate;
        void watch(long now) {
            if (seen==null) {seen=new long[2048];prior=new long[2048];rotate=now+2700;}
            if (now<rotate) return;
            long[] old=prior;prior=seen;seen=old;
            java.util.Arrays.fill(seen,0);rotate=now+2700;
        }
        boolean visited(int x,int y,int z) {
            int i=((y&31)<<6)|(z&63);
            return seen!=null && ((seen[i]|prior[i])&(1L<<x))!=0;
        }
        int reads;
        long deadline;
        @Override public double[] boxes(int surface) {return level.boxes(surface);}
        @Override public int at(int x,int y,int z) {
            if (reads>=MAX_READS || (reads&63)==63 && deadline!=0 && System.nanoTime()>=deadline) throw STOP;
            reads++;
            seen[((y&31)<<6)|(z&63)]|=1L<<x;
            return level.at(x,y,z);
        }
    }
    static final class Source {
        final int x,y,z;
        Room room=Room.OPEN;
        Profile profile=Profile.DRY;
        AcousticPaths.Result result;
        AcousticSketch sketch;
        long nextSource,lastTrace=-1_000_000,lastSurvey=-1_000_000;
        long revision=-1,sourceRevision=-1,roomId=-1,fieldId=-1;
        double distance,ox,oy,oz;
        float strength;
        boolean water,tracing;
        Source(int x,int y,int z) {this.x=x;this.y=y;this.z=z;}
        void off() {
            profile=Profile.DRY;result=null;sketch=null;
            strength=0;tracing=false;
        }
        boolean moved(double x,double y,double z) {
            double dx=x-ox,dy=y-oy,dz=z-oz;
            return dx*dx+dy*dy+dz*dz>.04;
        }
    }
    private final Source[] sources;
    private final Budget budget=new Budget();
    private AcousticSettings settings=AcousticSettings.DEFAULT;
    private AcousticPaths tracer=new AcousticPaths(settings);
    private AcousticField field,working;
    private AcousticSketch drawing;
    boolean debug;
    AcousticField visibleField() {
        return debug && enabled && field!=null && field.ready && publishedRevision==revision?field:null;
    }
    private int count,earX,earY,earZ;
    private long roomId,fieldId,revision,earRevision=-1,fieldRevision=-1,lastEar,lastField,publishedRevision=-1;
    private Room survey=Room.OPEN;
    private Space workingSpace,fieldSpace;
    private long confirmAt;
    private boolean active,building,enabled;
    long nextEar,lastNanos,exhaustions,scans,rays,completed;
    int reads;
    boolean submerged;
    Room ear=Room.OPEN;

    AcousticScene(int max) {sources=new Source[max];}
    void configure(AcousticSettings next) {
        if (settings==next) return;
        // A new grid cannot reuse nodes from an older sweep. Mix changes
        // only require retracing sources, still in oldest-first order.
        if (!settings.sameSampling(next) || next.get(REFLECTIONS)==0) {
            field=working=null;building=false;
        }
        settings=next;
        tracer=new AcousticPaths(next);
        fieldId++;
    }
    void changed(int x,int y,int z) {
        if (!active) return;
        // The listener's reflection limit is independent of detours and
        // surveys around a source up to 64 blocks away. Both can extend
        // up to 48 blocks past the source. Still filter by actual visits.
        int reach=Math.max(64+48,settings.get(AcousticSettings.Parameter.PATH_LENGTH))+2;
        if (Math.abs(x-earX)<=reach && Math.abs(z-earZ)<=reach && Math.abs(y-earY)<=reach && budget.visited(x,y,z)) revision++;
    }
    void clear() {
        active=building=enabled=false;
        reads=0;lastNanos=0;
        ear=survey=Room.OPEN;nextEar=0;earRevision=fieldRevision=-1;
        field=working=null;submerged=false;
        discard();
    }
    private void discard() {
        while (count>0) sources[--count]=null;
    }
    void add(Source s,double distance) {
        s.distance=distance;
        sources[count++]=s;
    }
    void update(Surface level,double x,double y,double z,long now,boolean underwater,float strength,boolean tracing,long slice) {
        if (count==0 || strength<=0) {
            active=building=enabled=false;
            discard();reads=0;lastNanos=0;
            return;
        }
        boolean first=!active;
        boolean switched=enabled!=tracing || first;
        active=true;enabled=tracing;
        submerged=underwater;
        int ax=(int)Math.floor(x),ay=(int)Math.floor(y),az=(int)Math.floor(z);
        boolean moved=ax!=earX || ay!=earY || az!=earZ;
        boolean jumped=Math.abs(ax-earX)>=3 || Math.abs(ay-earY)>=3 || Math.abs(az-earZ)>=3;
        long start=System.nanoTime();
        budget.watch(now);
        budget.deadline=slice>0?start+slice:0;
        budget.reads=0;
        budget.level=level;
        try {
            // First-page protection has priority over optional bounces. Up to
            // seven arrivals can share an already decoded response. Never
            // publish the unfiltered room while they await the full solver.
            if (tracing) for (int i=0;i<count;i++) {
                Source s=sources[i];
                if (s.result!=null && s.tracing) continue;
                var base=Profile.between(ear,s.room,s.distance,underwater,strength);
                var initial=tracer.firstPage(budget,base,strength,x,y,z,s.x,s.y,s.z);
                s.result=initial;s.profile=initial.profile();s.tracing=true;
                s.strength=strength;s.water=underwater;s.roomId=-1;
            }
            if (first || jumped || now>=nextEar || now-lastEar>=150 && (moved || earRevision!=revision)) {
                Room measured=RoomSampler.measure(budget,ax,ay,az,true);
                // A single cell under an eave or at a doorway can change the
                // room class. Confirm it for four ticks, using the new geometry
                // immediately for mirror tests. Never hold up a teleport.
                if (first || jumped || measured.space()==ear.space()) ear=measured;
                else if (survey==ear) confirmAt=now+200;
                survey=measured;
                earX=ax;earY=ay;earZ=az;
                lastEar=now;nextEar=now+1250;earRevision=revision;roomId++;scans++;
            }
            // Commit once even if the listener stops just beyond the doorway.
            // No extra world scan or timer is needed while standing still.
            if (survey!=ear && now>=confirmAt && earRevision==revision && ax==earX && ay==earY && az==earZ) {
                ear=survey;roomId++;
            }
            if (switched || jumped) {
                building=false;field=null;fieldRevision=-1;fieldId++;
            }
            // Oldest first, independent of the map's iteration order.
            Source emitter=null;
            for (int i=0;i<count;i++) {
                var s=sources[i];
                if ((now>=s.nextSource || s.sourceRevision!=revision && now-s.lastSurvey>=450)
                    && (emitter==null || s.lastSurvey<emitter.lastSurvey)) emitter=s;
            }
            if (emitter!=null) {
                emitter.room=RoomSampler.emitter(budget,emitter.x,emitter.y,emitter.z,y,ear.space());
                emitter.lastSurvey=now;emitter.nextSource=now+2300;
                emitter.sourceRevision=revision;emitter.roomId=-1;
            }
            for (int i=0;i<count;i++) {
                var s=sources[i];
                if (!tracing && (s.roomId!=roomId || s.strength!=strength || s.water!=underwater || s.tracing)) {
                    s.profile=Profile.between(ear,s.room,s.distance,underwater,strength);
                    s.result=null;s.sketch=null;s.strength=strength;s.water=underwater;s.tracing=tracing;
                    s.roomId=roomId;
                }
            }
            if (!tracing) return;
            if (settings.get(REFLECTIONS)>0 && !building && (field==null || now-lastField>=2200 ||
                now-lastField>=300 && (fieldRevision!=revision || fieldSpace!=ear.space() || field.moved(x,y,z)))) {
                if (working==null) working=new AcousticField(settings);
                working.start(x,y,z);building=true;fieldRevision=revision;workingSpace=ear.space();
            }
            // Up to 16 ticks between the last origin and consumption of the
            // next sweep (two six-tick scans with a cooldown). Allow 7 m for
            // sprint jumps. Actual bounce connections still expire at 1.5 m.
            AcousticField usable=field!=null && publishedRevision==revision && fieldSpace==ear.space()
                && field.within(x,y,z,7)?field:null;
            for (int n=0;n<Math.min(2,count);n++) {
                Source choice=null;
                for (int i=0;i<count;i++) {
                    var s=sources[i];
                    long age=now-s.lastTrace;
                    if (age<=0 || choice!=null && s.lastTrace>=choice.lastTrace) continue;
                    if (s.result==null || s.roomId!=roomId || s.fieldId!=fieldId ||
                            s.strength!=strength || s.water!=underwater || age>=1050 ||
                            age>=100 && (s.revision!=revision || s.moved(x,y,z))) choice=s;
                }
                if (choice==null) break;
                var s=choice;
                var base=Profile.between(ear,s.room,s.distance,underwater,strength);
                if (debug && drawing==null) drawing=new AcousticSketch();
                var path=tracer.trace(budget,usable,survey,base,strength,x,y,z,s.x,s.y,s.z,
                    debug?drawing:null,earX,earY,earZ);
                var swap=s.sketch;s.sketch=debug?drawing:null;
                if (debug) drawing=swap;
                s.lastTrace=now;s.ox=x;s.oy=y;s.oz=z;
                s.revision=revision;s.roomId=roomId;s.fieldId=fieldId;
                s.strength=strength;s.water=underwater;
                s.result=path;s.profile=path.profile();rays++;
            }
            if (building) {
                working.advance(budget,Math.max(4,Math.ceilDiv(working.paths,6)));
                if (working.done()) {
                    var swap=field;field=working;working=swap;
                    building=false;lastField=now;publishedRevision=fieldRevision;fieldSpace=workingSpace;
                    fieldId++;completed++;
                }
            }
        } catch (Exhausted stop) {
            // Only complete paths were published. Resume next tick instead
            // of blocking rendering or treating unfinished rays as walls.
            exhaustions++;
        } finally {
            budget.level=null;
            reads=budget.reads;
            lastNanos=System.nanoTime()-start;
            discard();
        }
    }
}
