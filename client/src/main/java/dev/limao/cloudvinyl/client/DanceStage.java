package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.SpotlightEntity;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientBlockEntityEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.*;

/** A stage exists only while its chunks are visible to this client. The
 * camera update freezes the pose for all models and lamps of the same frame. */
public final class DanceStage {
    private DanceStage() {}
    private static final Set<SpotlightEntity> loaded=Collections.newSetFromMap(new IdentityHashMap<>());
    private static final Int2ObjectOpenHashMap<Show> shows=new Int2ObjectOpenHashMap<>();
    private static final List<Show> active=new ArrayList<>();
    private static final Int2ObjectOpenHashMap<Participation> actors=new Int2ObjectOpenHashMap<>();
    private static final Layout layout=new Layout();
    private static int revision;
    private static long frameAt;
    private static float cameraOffset;
    private static double displayLead=12;
    static final class Show {
        final int run;
        final BeatTrack track=new BeatTrack();
        final BeatTrack.Spin spin=new BeatTrack.Spin();
        float yaw;
        boolean spinning,playersTurn;
        final List<BlockPos> lamps=new ArrayList<>();
        int seen,scanned;
        long start,position=-1,base=-1;
        long lastAudio=-1;
        double time;
        boolean analyzed;
        BeatTrack.Pulse pulse=BeatTrack.Pulse.STILL;
        Move playerPose,creaturePose;
        Show(int run) {this.run=run;}
        // Reuse immutable positions while the same lamps are active. A changed
        // iteration order can trigger an extra rebuild but never mask a change.
        boolean add(BlockPos pos) {
            int i=scanned++;
            if (i==lamps.size()) lamps.add(pos);
            else if (lamps.get(i)==pos) return false;
            else lamps.set(i,pos);
            return true;
        }
        boolean finishScan() {
            if (scanned==lamps.size()) return false;
            lamps.subList(scanned,lamps.size()).clear();
            return true;
        }
        void update(long now,long serverMs) {
            long cursor=Listening.analyze(run,track,Math.round(displayLead)-Preferences.data.stageOffsetMs);
            analyzed=cursor>=0;
            if (base<0) base=now-Math.max(0,serverMs);
            // Silent/remote stages still pan together. Never open a song to
            // drive a light, or keep a sound alive after it leaves earshot.
            long next=now-base;
            if (analyzed) {
                next=cursor;
                base=now-cursor;lastAudio=now;
            }
            if (next<position && position-next<120) next=position;
            position=next;
            time=position*.001;
            pulse=analyzed || lastAudio>=0 && now-lastAudio<110 ? track.sample(position) : BeatTrack.Pulse.STILL;
            var prefs=Preferences.data;
            var policy=CloudClient.catalog;
            choreograph(now,prefs.danceMotion.spins(policy.spinDancers),policy.playerMotion && prefs.playerMotion);
        }
        void choreograph(long now,boolean turn,boolean players) {
            if (turn!=spinning) spin.reset();
            spinning=turn;
            playersTurn=players;
            yaw=turn?spin.advance(now,pulse):pulse.sway()*44;
            creaturePose=move(pulse,yaw,1);
            playerPose=players?creaturePose:move(pulse,0,1);
        }
        Move pose(boolean player,float weight) {
            if (weight>=1) return player?playerPose:creaturePose;
            // Scaling a wrapped angle would reverse a spin at the boundary.
            float angle=player && !playersTurn?0:spinning?yaw:yaw*weight;
            return move(pulse,angle,weight);
        }
    }
    public record Move(float width,float height,float yaw) {}
    static Move move(BeatTrack.Pulse p,float yaw,float weight) {
        float squash=p.squash()*weight;
        if (Math.abs(squash)<.0001 && Math.abs(yaw)<.001) return null;
        return new Move(1+.305f*squash,1-.555f*squash,yaw);
    }
    static void register() {
        ClientBlockEntityEvents.BLOCK_ENTITY_LOAD.register((be,world)->{
            if (be instanceof SpotlightEntity lamp) loaded.add(lamp);
        });
        ClientBlockEntityEvents.BLOCK_ENTITY_UNLOAD.register((be,world)->{
            if (be instanceof SpotlightEntity lamp) {loaded.remove(lamp);SpotlightRenderer.forget(lamp);}
        });
    }
    static void clear() {
        loaded.clear();active.clear();shows.clear();actors.clear();layout.rebuild(active);
        frameAt=0;cameraOffset=0;displayLead=12;
        SpotlightRenderer.reset();
    }
    static void tick(Minecraft mc) {
        if (mc.level==null) {
            if (!loaded.isEmpty() || !active.isEmpty()) clear();
            return;
        }
        SpotlightRenderer.prune(mc.level);
        if (loaded.isEmpty() && active.isEmpty()) return;
        revision++;
        active.clear();
        boolean changed=false;
        for (var it=loaded.iterator();it.hasNext();) {
            var lamp=it.next();
            if (lamp.isRemoved() || lamp.getLevel()!=mc.level) {
                it.remove();SpotlightRenderer.forget(lamp);continue;
            }
            if (!lamp.active() || !CloudClient.catalog.spotlights) continue;
            int id=lamp.run();
            var show=shows.get(id);
            if (show==null) {show=new Show(id);shows.put(id,show);}
            if (show.seen!=revision) {
                show.seen=revision;show.start=lamp.start();show.scanned=0;
                active.add(show);
            }
            changed|=show.add(lamp.getBlockPos());
        }
        if (active.isEmpty() || actors.size()>4096) actors.clear();
        else if ((revision&63)==0) actors.values().removeIf(entry->entry.tick!=revision-1);
        if (shows.size()!=active.size()) {
            shows.values().removeIf(show->show.seen!=revision);
            changed=true;
        }
        for (int i=0;i<active.size();i++) changed|=active.get(i).finishScan();
        if (changed) layout.rebuild(active);
    }
    static Show show(int run) {return shows.get(run);}
    public static boolean audioDriven(int run) {
        var show=shows.get(run);
        return show!=null && show.analyzed;
    }
    static final class Layout {
        private int version;
        private Cluster root;
        private Light solo;
        void rebuild(List<Show> groups) {
            version++;
            root=null;solo=null;
            int count=0;
            for (var show:groups) count+=show.lamps.size();
            if (count==0) return;
            var lights=new Light[count];
            int n=0;
            for (var show:groups) for (var lamp:show.lamps)
                lights[n++]=new Light(show,lamp.getX()+.5,lamp.getY()+.5,lamp.getZ()+.5);
            root=new Cluster(lights,0,count);
            if (groups.size()==1) solo=lights[0];
        }
    }
    private record Light(Show show,double x,double y,double z) {}
    /** Static, balanced bounding volume tree, rebuilt on layout changes only.
     * Search the nearest branch first; equal distances must still break ties by run. */
    private static final class Cluster {
        private static final Comparator<Light> X=Comparator.comparingDouble(Light::x),
            Y=Comparator.comparingDouble(Light::y),Z=Comparator.comparingDouble(Light::z);
        final double x0,x1,y0,y1,z0,z1;
        final Cluster left,right;
        final Light[] lights;
        final int from,to;
        Cluster(Light[] lights,int from,int to) {
            this.lights=lights;this.from=from;this.to=to;
            var first=lights[from];
            double minX=first.x,minY=first.y,minZ=first.z,maxX=minX,maxY=minY,maxZ=minZ;
            for (int i=from+1;i<to;i++) {
                var lamp=lights[i];
                minX=Math.min(minX,lamp.x);minY=Math.min(minY,lamp.y);minZ=Math.min(minZ,lamp.z);
                maxX=Math.max(maxX,lamp.x);maxY=Math.max(maxY,lamp.y);maxZ=Math.max(maxZ,lamp.z);
            }
            x0=minX;x1=maxX;y0=minY;y1=maxY;z0=minZ;z1=maxZ;
            if (to-from<=8) {left=right=null;return;}
            double dx=x1-x0,dy=y1-y0,dz=z1-z0;
            Arrays.sort(lights,from,to,dx>=dy && dx>=dz ? X : dy>=dz ? Y : Z);
            int mid=(from+to)>>>1;
            left=new Cluster(lights,from,mid);
            right=new Cluster(lights,mid,to);
        }
        double distance(Vec3 pos) {
            return pos.distanceToSqr(Math.clamp(pos.x,x0,x1),Math.clamp(pos.y,y0,y1),Math.clamp(pos.z,z0,z1));
        }
        void find(Participation actor,Vec3 pos) {
            if (left!=null) {
                double a=left.distance(pos),b=right.distance(pos);
                if (a<=b) {
                    if (a<=actor.nearest) left.find(actor,pos);
                    if (b<=actor.nearest) right.find(actor,pos);
                } else {
                    if (b<=actor.nearest) right.find(actor,pos);
                    if (a<=actor.nearest) left.find(actor,pos);
                }
                return;
            }
            for (int i=from;i<to;i++) {
                var light=lights[i];
                double d=pos.distanceToSqr(light.x,light.y,light.z);
                if (d<actor.nearest || d==actor.nearest && actor.best!=null && actor.best.run>light.show.run) {
                    actor.best=light.show;actor.nearest=d;
                }
            }
        }
    }
    /** Reuse membership across frames, camera passes and renderers. Pose
     * envelopes are still sampled per frame. No live entity is retained. */
    static final class Participation {
        int tick,version;
        double radius,nearest;
        Vec3 at;
        Show best;
        float weight;
        boolean supportChecked,supported;
        // A stationary remote actor (e.g. a NoAI exhibit) can spawn directly
        // on a floor without ever sending a landing packet. Mirror vanilla's
        // thin support slice. Block collisions only use resident chunks.
        boolean supported(LivingEntity actor) {
            if (supportChecked) return supported;
            var box=actor.getBoundingBox();
            var sole=new AABB(box.minX,box.minY-1e-6,box.minZ,box.maxX,box.minY,box.maxZ);
            supported=!actor.level().noBlockCollision(actor,sole);
            supportChecked=true;
            return supported;
        }
        void locate(Layout stage,Vec3 pos,double range,int now) {
            // A stable stage can outlive the floor under an actor. Refresh
            // support every tick even when the nearest light is unchanged.
            if (tick!=now || at!=pos) supportChecked=false;
            tick=now;
            Vec3 old=at;
            at=pos;
            if (version==stage.version && radius==range && (old==pos || pos.equals(old))) return;
            radius=range;version=stage.version;
            double edge=Math.min(2,range*.2),full=(range-edge)*(range-edge);
            nearest=range*range;
            best=null;
            weight=1;
            if (stage.root==null) return;
            // Inside the unattenuated region of a single channel any one
            // lamp is sufficient. All other queries need the exact nearest.
            var solo=stage.solo;
            if (solo!=null) {
                double d=pos.distanceToSqr(solo.x,solo.y,solo.z);
                if (d<=full && d<nearest) {best=solo.show;return;}
            }
            if (stage.root.distance(pos)<nearest) stage.root.find(this,pos);
            if (best!=null && nearest>full) weight=(float)((range-Math.sqrt(nearest))/edge);
        }
    }
    public static Move pose(Entity actor) {
        if (active.isEmpty() || !CloudClient.catalog.dancing || !Preferences.data.danceModels ||
            !(actor instanceof LivingEntity living) || !living.isAlive() ||
            living.isPassenger() || living.isSleeping() || living.isSwimming() || living.isFallFlying() ||
            living.isSpectator() || living instanceof Player p && p.getAbilities().flying) return null;
        boolean checkFeet=!living.onGround();
        if (checkFeet && (living.isLocalInstanceAuthoritative() || living.position().distanceToSqr(living.xo,living.yo,living.zo)>1e-6))
            return null;
        int id=living.getId();
        var entry=actors.get(id);
        if (entry==null) {entry=new Participation();actors.put(id,entry);}
        entry.locate(layout,living.position(),CloudClient.catalog.spotlightRange,revision);
        if (entry.best==null || checkFeet && !entry.supported(living)) return null;
        return entry.best.pose(living instanceof Player,entry.weight);
    }
    public static float frame(Entity viewer,boolean firstPerson,float partial) {
        if (active.isEmpty() && cameraOffset==0) return 0;
        long now=Listening.showTime();
        if (viewer==null || !viewer.level().isClientSide()) return 0;
        var mc=Minecraft.getInstance();
        if (mc.isPaused()) return firstPerson?cameraOffset:0;
        long dt=frameAt==0?16:Math.clamp(now-frameAt,0,150);
        frameAt=now;
        // Estimate the next presentation, without letting the odd long
        // frame or multiple camera passes shift the following downbeat.
        if (dt>0 && dt<=80) displayLead+=(Math.min(32,dt*.75)-displayLead)*.10;
        for (int i=0;i<active.size();i++) {
            var show=active.get(i);
            show.update(now,(viewer.level().getGameTime()-show.start)*50L+(long)(partial*50));
        }
        SpotlightRenderer.frame(now);
        if (!firstPerson || mc.player!=viewer || !Preferences.data.danceCamera) return cameraOffset=0;
        var pose=pose(viewer);
        // Camera movement is deliberately shallower than the model animation.
        // It never changes pitch, the player's eye position, reach, or physics.
        float goal=pose==null?0:Math.clamp((pose.height-1)*viewer.getEyeHeight()*.26f,-.23f,.05f);
        cameraOffset+=(goal-cameraOffset)*(float)(1-Math.exp(-dt/15.0));
        if (Math.abs(cameraOffset)<.0005 && goal==0) cameraOffset=0;
        return cameraOffset;
    }
}
