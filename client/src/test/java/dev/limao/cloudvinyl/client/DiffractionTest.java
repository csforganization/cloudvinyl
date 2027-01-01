package dev.limao.cloudvinyl.client;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;
import static dev.limao.cloudvinyl.client.AcousticMaterial.*;
import static dev.limao.cloudvinyl.client.AcousticPaths.Route.*;
import static dev.limao.cloudvinyl.client.AcousticSettings.Parameter.*;
import static dev.limao.cloudvinyl.client.RoomReverb.*;
import static dev.limao.cloudvinyl.client.RoomSampler.*;
import static org.junit.jupiter.api.Assertions.*;

class DiffractionTest {
    private static final int SLAB=STONE.code|VoxelRay.panel(2,8,16);
    private static Surface platform(int radius) {
        return (x,y,z)->Math.max(Math.abs(x),Math.abs(z))>radius?0:
            y==16?SLAB:y>=17 && y<22?STONE.code:0;
    }
    private static AcousticPaths.Result trace(Surface map,AcousticSettings settings,AcousticSketch sketch) {
        return new AcousticPaths(settings).trace(map,null,Room.OPEN,Profile.DRY,.65f,.5,.5,.5,0,32,0,sketch);
    }
    private static AcousticPaths.Result trace(Surface map) {
        return trace(map,AcousticSettings.DEFAULT,null);
    }
    private static double length(AcousticSketch sketch,Surface map) {
        var ray=new VoxelRay();ray.diffuse();
        double sum=0;
        var p=sketch.path;
        for (int i=3;i<3*sketch.points;i+=3) {
            assertEquals(0,ray.cast(map,p[i-3],p[i-2],p[i-1],p[i],p[i+1],p[i+2],true));
            sum+=Math.hypot(Math.hypot(p[i]-p[i-3],p[i+1]-p[i-2]),p[i+2]-p[i-1]);
        }
        return sum;
    }
    @Test void changingTheTurnLimitDoesNotAffectAnEightBounceReflection() {
        Surface room=(x,y,z)->y<0 || y>=3 || Math.abs(x)>2 || Math.abs(z)>2 || z==0 && x!=-1?STONE.code:0;
        var cfg=AcousticSettings.DEFAULT.with(AcousticSettings.Quality.ULTRA).with(BENDS,0);
        var field=new AcousticField(cfg);
        field.start(.5,1.62,-1.5);field.advance(room,field.paths);
        var draw=new AcousticSketch();
        var path=new AcousticPaths(cfg).trace(room,field,Room.OPEN,Profile.DRY,.65f,.5,1.62,-1.5,-2,0,1,draw);
        assertEquals(REFLECTED,path.route());
        assertEquals(10,draw.points);
        assertTrue(path.profile().pattern().g2()>0);
        var muted=new AcousticPaths(cfg.with(BLOCKED_CONNECTIONS,0))
            .trace(room,field,Room.OPEN,Profile.DRY,.65f,.5,1.62,-1.5,-2,0,1,draw);
        assertEquals(TRANSMITTED,muted.route());
        assertEquals(path.directGain(),muted.directGain());
    }
    @Test void oneToEightTurnsAreRealVerifiedContactsAndRespectTheChosenLimit() {
        var draw=new AcousticSketch();
        var cfg=AcousticSettings.DEFAULT.with(BOUNCES,1).with(REFLECTIONS,0);
        Surface elbow=(x,y,z)->x>=1 && z<3?STONE.code:0;
        var corner=new AcousticPaths(cfg.with(BENDS,1)).trace(elbow,null,Room.OPEN,Profile.DRY,
            .65f,.5,.5,-3.5,5,0,4,draw);
        assertEquals(EDGE,corner.route());assertEquals(3,draw.points);
        length(draw,elbow);
        assertEquals(TRANSMITTED,new AcousticPaths(cfg.with(BENDS,0)).trace(elbow,null,Room.OPEN,Profile.DRY,
            .65f,.5,.5,-3.5,5,0,4).route());
        int[] widths={4,7,9,10,9,7,4};
        for (int turns=2;turns<=8;turns++) {
            // Start with only the widest floor. Add one lower or upper
            // storey at a time, each protruding beyond the previous chord.
            int first=3-(turns-1)/2,last=3+(turns-2)/2;
            Surface map=(x,y,z)->y%4==0 && y/4-1>=first && y/4-1<=last && x<=widths[y/4-1]?STONE.code:0;
            float forward=0;
            for (int from:new int[]{0,32}) {
                var path=new AcousticPaths(cfg.with(BENDS,turns)).trace(map,null,Room.OPEN,Profile.DRY,
                    .65f,.5,from+.5,.5,0,32-from,0,draw);
                assertEquals(EDGE,path.route(),"limit "+turns);
                assertEquals(turns+2,draw.points,"limit "+turns);
                assertEquals((length(draw,map)-32)*1000/343,path.extraMs(),1e-4);
                if (from==0) forward=path.extraMs();else assertEquals(forward,path.extraMs(),1e-4);
                var limited=new AcousticPaths(cfg.with(BENDS,turns-1)).trace(map,null,Room.OPEN,Profile.DRY,
                    .65f,.5,from+.5,.5,0,32-from,0,draw);
                assertTrue(draw.points<=turns+1);
                assertEquals(path.directGain(),limited.directGain());
                if (limited.route()==EDGE) {
                    length(draw,map);
                    assertTrue(limited.extraMs()>path.extraMs());
                }
            }
        }
    }
    @Test void aSlabAndFiveFullBlocksHaveTwoExposedRimsAndAnIndependentArrival() {
        var platform=platform(2);
        var sketch=new AcousticSketch();
        var path=trace(platform,AcousticSettings.DEFAULT,sketch);
        assertEquals(EDGE,path.route());assertEquals(4,sketch.points);
        assertEquals(5.5,path.wallMetres(),1e-6);
        assertEquals(.5,path.virtualX(),1e-6);assertEquals(.5,path.virtualZ(),1e-6);
        assertEquals(16.5,sketch.hitY,1e-6);
        assertEquals(16.5,sketch.path[4],.003);assertEquals(22,sketch.path[7],.003);
        double via=length(sketch,platform);
        assertEquals(Math.hypot(16,2.5)+5.5+Math.hypot(10.5,2.5),via,.003);
        assertEquals((via-32)*1000/343,path.extraMs(),1e-5);
        assertEquals(path.extraMs(),path.profile().pattern().a(),1e-5);
        var sealed=trace(platform(100));
        assertEquals(TRANSMITTED,sealed.route());assertEquals(0,sealed.profile().wet());
        assertEquals(sealed.directGain(),path.directGain());
        assertEquals(sealed.directHF(),path.directHF());
        assertTrue(path.profile().pattern().g1()>10*sealed.directGain());
        assertEquals(0,path.profile().pattern().tail());
        var reverse=new AcousticPaths().trace(platform,null,Room.OPEN,Profile.DRY,.65f,.5,32.5,.5,0,0,0);
        assertEquals(EDGE,reverse.route());assertEquals(path.extraMs(),reverse.extraMs(),1e-5);
        assertEquals(path.profile().pattern().g1(),reverse.profile().pattern().g1(),1e-5);
    }
    @Test void aWiderStoreyInTheMiddleRequiresARealDetour() {
        Surface tower=(x,y,z)->(y==6 || y==24) && Math.abs(x)<=2 && Math.abs(z)<=2 ||
            y==14 && x>=-8 && x<=5 && Math.abs(z)<=10?STONE.code:0;
        var sketch=new AcousticSketch();
        var path=trace(tower,AcousticSettings.DEFAULT,sketch);
        assertEquals(EDGE,path.route());assertEquals(6,sketch.points);
        assertTrue(path.x()>3 && sketch.path[6]>6 && sketch.path[9]>6);
        assertEquals(3,path.wallMetres());assertEquals(3,path.layers());
        double shortest=Math.hypot(5.5,2.5)+Math.hypot(8,3)+1+Math.hypot(10,3)+Math.hypot(7.5,2.5);
        assertEquals(shortest,length(sketch,tower),.006);
        assertEquals((length(sketch,tower)-32)*1000/343,path.extraMs(),1e-5);
        assertTrue(path.virtualX()>.5);
        // Close off that side only. A different rim is still visible.
        Surface closed=(x,y,z)->y==14 && x>5?STONE.code:tower.at(x,y,z);
        var other=trace(closed,AcousticSettings.DEFAULT,sketch);
        assertEquals(EDGE,other.route());assertTrue(other.x()<-8);
        assertTrue(other.extraMs()>path.extraMs());
        length(sketch,closed);
    }
    @Test void searchCapsControlWhichRimsAreConsideredEvenWithBothDepthsMaxed() {
        var cfg=AcousticSettings.DEFAULT.with(AcousticSettings.Quality.ULTRA).with(OPENING_CHECKS,0);
        var map=platform(12);
        var edge=trace(map,cfg.with(HORIZONTAL,13),null);
        assertEquals(EDGE,edge.route());
        assertEquals(TRANSMITTED,trace(map,cfg.with(HORIZONTAL,12),null).route());
        int extra=(int)Math.ceil(edge.extraMs()*.343);
        assertEquals(EDGE,trace(map,cfg.with(EXTRA_DISTANCE,extra),null).route());
        assertEquals(TRANSMITTED,trace(map,cfg.with(EXTRA_DISTANCE,extra-1),null).route());
        Surface wall=(x,y,z)->z>=13 && z<18 && y<8?STONE.code:0;
        for (int height:new int[]{7,8}) {
            var result=new AcousticPaths(cfg.with(VERTICAL,height))
                .trace(wall,null,Room.OPEN,Profile.DRY,.65f,.5,.5,.5,0,0,32);
            assertEquals(height==8?EDGE:TRANSMITTED,result.route());
        }
        Surface ledge=(x,y,z)->(y==6 || y==24) && Math.abs(x)<=2 && Math.abs(z)<=2 ||
            y==14 && Math.abs(x)<=5 && Math.abs(z)<=5?STONE.code:0;
        assertEquals(TRANSMITTED,trace(ledge,cfg.with(RIM_ATTEMPTS,1),null).route());
        assertEquals(EDGE,trace(ledge,cfg.with(RIM_ATTEMPTS,2),null).route());
    }
    @Test void shaftSearchHasSeparateReachAndQuotaAndChecksTheFullColumn() {
        var cfg=AcousticSettings.DEFAULT.with(OPENING_RANGE,1).with(SHAFT_RANGE,4);
        Surface map=(x,y,z)->y>=9 && y<=23 && !(x==4 && z==2 || x==1 && z==1 && y!=18)?STONE.code:0;
        assertEquals(TRANSMITTED,trace(map,cfg.with(SHAFT_RANGE,3),null).route());
        assertEquals(TRANSMITTED,trace(map,cfg.with(OPENING_CHECKS,1),null).route());
        var r=trace(map,cfg.with(OPENING_CHECKS,2),null);
        assertEquals(EDGE,r.route());
        assertEquals(4.5,r.x());assertEquals(2.5,r.z());
    }
    @Test void aShortListenerSweepStillWatchesTheFarSideOfAnEmitter() {
        var scene=new AcousticScene(1);
        scene.configure(AcousticSettings.DEFAULT.with(PATH_LENGTH,12).with(RANGE,12));
        var s=new AcousticScene.Source(60,1,0);
        Surface air=(x,y,z)->0;
        for (int i=0;i<10;i++) {
            scene.add(s,60);
            scene.update(air,.5,1.5,.5,i*50,false,.65f,true,0);
        }
        var before=s.room;
        long prior=s.lastSurvey;
        scene.changed(70,1,0);
        scene.add(s,60);
        scene.update((x,y,z)->x==70?STONE.code:0,.5,1.5,.5,500,false,.65f,true,0);
        assertTrue(s.lastSurvey>prior);
        assertNotEquals(before,s.room);
        assertEquals(9.5,s.room.distances().east());
    }
    @Test void aNarrowPlinthAboveAnOverhangDoesNotExtendTheWholeRoofUpward() {
        Surface step=(x,y,z)->y>=14 && y<20 && Math.abs(x)<=10 || y>=20 && y<32 && x==0?STONE.code:0;
        double shortest=Math.hypot(13.5,10.5)+6+Math.hypot(12,10)+Math.hypot(.5,.5);
        var sketch=new AcousticSketch();
        for (int y:new int[]{0,32}) {
            var r=new AcousticPaths().trace(step,null,Room.OPEN,Profile.DRY,.65f,.5,y+.5,.5,0,32-y,0,sketch);
            assertEquals(EDGE,r.route());assertEquals(5,sketch.points);
            assertEquals(18,r.wallMetres());
            assertEquals(shortest,length(sketch,step),.006);
            assertEquals((shortest-32)*1000/343,r.extraMs(),.02);
        }
    }
    @Test void aBroadRoofDoesNotCutOutAtTheOldShortDoorwayLimit() {
        var sketch=new AcousticSketch();
        float level=1,delay=0;
        for (int radius:new int[]{19,20,21,22,23,30,31}) {
            var map=platform(radius);
            var path=trace(map,AcousticSettings.DEFAULT,sketch);
            assertEquals(EDGE,path.route(),"radius="+radius);
            assertEquals((length(sketch,map)-32)*1000/343,path.extraMs(),1e-4);
            assertTrue(path.extraMs()>delay && path.extraMs()<208);
            float gain=path.profile().pattern().g1();
            assertTrue(gain>0 && gain<level);
            level=gain;delay=path.extraMs();
        }
        assertTrue(delay>100);
    }
    @Test void obliqueRaysFollowTheUnfoldedPathInBothDirections() {
        Surface slab=(x,y,z)->x>=-4 && x<=2 && y>=9 && y<20?STONE.code:0;
        var sketch=new AcousticSketch();
        var tracer=new AcousticPaths();
        var path=tracer.trace(slab,null,Room.OPEN,Profile.DRY,.65f,.5,.5,-6.5,0,32,7,sketch);
        assertEquals(EDGE,path.route());
        double via=Math.hypot(Math.hypot(8.5,2.5)+11+Math.hypot(12.5,2.5),14);
        assertEquals(via,length(sketch,slab),.003);
        var reverse=tracer.trace(slab,null,Room.OPEN,Profile.DRY,.65f,.5,32.5,7.5,0,0,-7);
        assertEquals(EDGE,reverse.route());assertEquals(path.extraMs(),reverse.extraMs(),1e-5);
        Surface rotated=(x,y,z)->slab.at(x,z,y);
        var horizontal=tracer.trace(rotated,null,Room.OPEN,Profile.DRY,.65f,.5,-6.5,.5,0,7,32);
        assertEquals(EDGE,horizontal.route());assertEquals(path.extraMs(),horizontal.extraMs(),1e-5);
    }
    @Test void theLastSolidExitIsSeparateFromTheSumOfCompoundVolumes() {
        int compound=STONE.code|(1<<14);
        Surface map=new Surface() {
            public int at(int x,int y,int z) {return y==10?compound:0;}
            public double[] boxes(int block) {
                // Stored in reverse order, with half a block of air between them.
                return new double[]{0,.6875,0,1,.875,1, 0,.0625,0,1,.1875,1};
            }
        };
        var ray=new VoxelRay();ray.diffuse();
        assertEquals(compound,ray.cast(map,.5,.5,.5,.5,20.5,.5,true));
        assertEquals(10.0625,ray.hitY,1e-6);
        assertEquals(.3125,ray.thickness,1e-6);
        assertEquals(10.875,.5+20*ray.solidEnd,1e-6);
        assertEquals(0,ray.cast(map,.5,.5,.5,.5,8,.5,true));assertEquals(0,ray.solidEnd);
    }
    @Test void sevenHighSourcesKeepUpdatingWhenThePlatformClosesAndReopens() {
        var scene=new AcousticScene(7);
        scene.configure(AcousticSettings.DEFAULT.with(AcousticSettings.Quality.ULTRA));
        scene.debug=true;
        var boxes=new AcousticScene.Source[7];
        for (int i=0;i<7;i++) boxes[i]=new AcousticScene.Source(i-3,56,0);
        Surface open=(x,y,z)->y>=5 && y<=44 && (y-5)%6==0 && Math.abs(x)<=10 && Math.abs(z)<=10?STONE.code:0;
        Surface sealed=(x,y,z)->y==29?STONE.code:open.at(x,y,z);
        for (int i=0;i<100;i++) {
            if (i%25==0) scene.changed(11,29,0);
            boolean closed=i/25%2!=0;
            for (var s:boxes) scene.add(s,56);
            double x=.5+Math.sin(i*.21)*2;
            scene.update(closed?sealed:open,x,.5,.5,i*50L,false,.65f,true,0);
            assertTrue(scene.reads<=AcousticScene.MAX_READS);
            if (i%25<12) continue;
            for (var s:boxes) {
                assertTrue(i*50L-s.lastTrace<600,"starved box "+s.x);
                assertEquals(closed?TRANSMITTED:EDGE,s.result.route());
                if (closed) assertEquals(0,s.profile.wet());
            }
        }
        assertTrue(scene.completed>1);
    }
    @Test void spacedFloorsDoNotCountTheAirAsStoneOrSkipASealedMiddleFloor() {
        Surface floors=(x,y,z)->y>=4 && y<=29 && (y-4)%5==0 && Math.abs(x)<=10 && Math.abs(z)<=10?STONE.code:0;
        var sketch=new AcousticSketch();
        var open=trace(floors,AcousticSettings.DEFAULT,sketch);
        assertEquals(EDGE,open.route());assertEquals(6,open.layers());assertEquals(6,open.wallMetres());
        assertEquals(4,sketch.path[4],.003);assertEquals(30,sketch.path[7],.003);
        assertEquals((length(sketch,floors)-32)*1000/343,open.extraMs(),1e-5);
        var blocked=trace((x,y,z)->y==14?STONE.code:floors.at(x,y,z));
        assertEquals(TRANSMITTED,blocked.route());assertEquals(0,blocked.profile().wet());
        var missing=trace((x,y,z)->y==14 && floors.at(x,y,z)==0?-1:floors.at(x,y,z));
        assertEquals(TRANSMITTED,missing.route());assertEquals(0,missing.returnGain());
        var disabled=trace(floors,AcousticSettings.DEFAULT.with(DIFFRACTION,0),null);
        assertEquals(TRANSMITTED,disabled.route());assertEquals(0,disabled.profile().wet());
        assertEquals(open.directGain(),disabled.directGain());
    }
    @Test void anOffsetShaftMustBeClearAllTheWayToTheFinalFloor() {
        Surface shaft=(x,y,z)->y>=6 && y<=26 && (x!=2 || z!=1)?STONE.code:0;
        var sketch=new AcousticSketch();
        var path=trace(shaft,AcousticSettings.DEFAULT,sketch);
        assertEquals(EDGE,path.route());assertEquals(2.5,path.x());assertEquals(1.5,path.z());
        assertEquals((length(sketch,shaft)-32)*1000/343,path.extraMs(),1e-5);
        assertEquals(TRANSMITTED,trace((x,y,z)->y==20?SLAB:shaft.at(x,y,z)).route());
        var pool=trace((x,y,z)->y==20 && x==2 && z==1?WATER.code:shaft.at(x,y,z));
        assertEquals(EDGE,pool.route());assertEquals(path.directGain(),pool.directGain());
        assertTrue(pool.profile().pattern().g1()<path.profile().pattern().g1());
    }
    @Test void aNearbyStairwellBeatsTheOuterRimUntilBlocked() {
        Surface roof=platform(10);
        Surface shaft=(x,y,z)->x==2 && z==1?0:roof.at(x,y,z);
        Surface blocked=(x,y,z)->x==2 && z==1 && y==19?SLAB:shaft.at(x,y,z);
        var sketch=new AcousticSketch();
        var outside=trace(roof);
        var through=trace(shaft,AcousticSettings.DEFAULT,sketch);
        assertEquals(EDGE,through.route());
        assertEquals(2.5,through.x());assertEquals(1.5,through.z());
        assertEquals(outside.directGain(),through.directGain());
        assertTrue(through.extraMs()<outside.extraMs()/5);
        assertTrue(through.profile().toneHz()>outside.profile().toneHz());
        assertEquals((length(sketch,shaft)-32)*1000/343,through.extraMs(),1e-5);
        var restored=trace(blocked);
        assertEquals(outside.extraMs(),restored.extraMs());
        assertEquals(outside.profile(),restored.profile());
    }
    @Test void aShortFramedDoorwayPreservesMoreTrebleThanAnExposedEdge() {
        var tracer=new AcousticPaths();
        for (int side:new int[]{-1,1}) {
            Surface wall=(x,y,z)->z==0 && (x!=3*side || y<0 || y>=2)?STONE.code:0;
            Surface rim=(x,y,z)->z==0 && side*x<3?STONE.code:0;
            Surface unknown=(x,y,z)->z==0 && x==4*side?-1:wall.at(x,y,z);
            var door=tracer.trace(wall,null,Room.OPEN,Profile.DRY,.65f,.5,1.62,-4.5,0,0,2);
            assertEquals(EDGE,door.route());
            assertEquals(8500,door.profile().toneHz(),.001);
            assertTrue(door.profile().pattern().g1()>.55 && door.steer()>.74);
            assertEquals(3*side+.5,door.virtualX(),1e-6);
            var rotated=tracer.trace((x,y,z)->wall.at(z,y,x),null,Room.OPEN,Profile.DRY,.65f,-4.5,1.62,.5,2,0,0);
            assertEquals(door.profile(),rotated.profile());
            for (Surface map:new Surface[]{rim,unknown}) {
                var edge=tracer.trace(map,null,Room.OPEN,Profile.DRY,.65f,.5,1.62,-4.5,0,0,2);
                assertEquals(EDGE,edge.route());
                assertEquals(door.extraMs(),edge.extraMs(),1e-5);
                assertEquals(door.directGain(),edge.directGain());
                assertTrue(edge.profile().toneHz()<door.profile().toneHz()/2);
                assertTrue(edge.profile().pattern().g1()<door.profile().pattern().g1());
            }
        }
    }
    @Test void aVerifiedDistantBounceArrivesLaterAndExcitesLessReverb() {
        var tracer=new AcousticPaths(AcousticSettings.DEFAULT.with(DIFFRACTION,0));
        var p=new Profile(Space.ROOM,.3f,1,6000,8000,0,0,
            new Pattern(4,8,12,16,20,7,.5f,.3f,.2f,.1f,.08f,1));
        float gain=1,tail=1,tone=p.toneHz();
        for (int height:new int[]{8,15,26}) {
            Surface map=(x,y,z)->y>=height || z==0 && y<4?STONE.code:0;
            var room=new Room(Space.ROOM,1,.95f,20,20,height,5,1,1.5f,0,0,Walls.NONE);
            var path=tracer.trace(map,null,room,p,.65f,.5,1.5,-3.5,0,1,4);
            assertEquals(REFLECTED,path.route());assertEquals(1,path.reflections());
            var taps=path.profile().pattern();
            assertEquals((Math.hypot(8,2*height-3)-8)*1000/343,taps.b(),1e-4);
            assertEquals(taps.b()+7,taps.pre(),1e-4);
            assertTrue(taps.g2()>0 && taps.g2()<gain);
            assertTrue(taps.tail()>0 && taps.tail()<tail);
            assertTrue(path.profile().toneHz()>0 && path.profile().toneHz()<tone);
            gain=taps.g2();tail=taps.tail();tone=path.profile().toneHz();
        }
    }
    @Test void changingOnlyTheCeilingColoursTheConnectedBounceAndItsTail() {
        var tracer=new AcousticPaths(AcousticSettings.DEFAULT.with(DIFFRACTION,0));
        var room=new Room(Space.ROOM,1,.9f,20,20,8,5,1,1.5f,0,0,Walls.NONE);
        var base=Profile.between(room,room,8,false,.65f);
        // Keep the same average room profile. Only the small reflecting
        // patch on this path changes, not the intervening stone wall.
        float tone=base.toneHz(),level=1,tail=1;
        double delay=(Math.hypot(8,13)-8)*1000/343;
        for (var surface:new AcousticMaterial[]{GLASS,STONE,TIMBER,FABRIC}) {
            Surface scene=(x,y,z)->y==8 && x==0 && z==0?surface.code:z==0 && y<4?STONE.code:0;
            var r=tracer.trace(scene,null,room,base,.65f,.5,1.5,-3.5,0,1,4);
            assertEquals(REFLECTED,r.route());
            assertEquals(delay,r.extraMs(),1e-4);
            assertEquals(.25,r.directHF(),1e-6);
            var p=r.profile();
            assertTrue(p.toneHz()>0 && p.toneHz()<tone);
            assertTrue(p.pattern().g2()>0 && p.pattern().g2()<level);
            assertTrue(p.pattern().tail()>0 && p.pattern().tail()<tail);
            level=p.pattern().g2();tone=p.toneHz();tail=p.pattern().tail();
        }
    }
    @Test void aDiffractionOnlyEntranceAttenuatesTheRoomTailToo() {
        var room=new Room(Space.ROOM,1,.9f,12,12,7,4,1,1.5f,0,0,Walls.NONE);
        var base=Profile.between(room,room,32,false,.65f);
        var map=platform(10);
        var full=new AcousticPaths().trace(map,null,Room.OPEN,base,.65f,.5,.5,.5,0,32,0).profile().pattern();
        var half=new AcousticPaths(AcousticSettings.DEFAULT.with(DIFFRACTION,50))
            .trace(map,null,Room.OPEN,base,.65f,.5,.5,.5,0,32,0).profile().pattern();
        var dry=new AcousticPaths(AcousticSettings.DEFAULT.with(REFLECTIONS,0))
            .trace(map,null,Room.OPEN,base,.65f,.5,.5,.5,0,32,0).profile().pattern();
        assertTrue(full.tail()>0 && full.tail()<base.wet()*base.pattern().tail());
        assertEquals(full.tail()/2,half.tail(),1e-6);
        assertEquals(full.g1(),dry.g1());assertEquals(0,dry.tail());
        assertTrue(full.pre()>full.a());
    }
    @Test void sparseDiagonalObstructionsLeaveRoomToFinishTheCurrentReflection() {
        // A 63 m diagonal with many blocked attempts at connecting both
        // the outer edges and the shared diffuse paths.
        int[] reads={0};
        Surface map=(x,y,z)->{
            reads[0]++;
            if (y<0 || y>=33 || x>49 || x< -29 || z>42 || z< -28) return 80;
            return y>=9 && y<=22 && (x*13+z*3+y*5)%27==0?92:0;
        };
        var ear=measure(map,0,0,0,true);
        var field=new AcousticField();field.start(.5,.5,.5);field.advance(map,24);
        reads[0]=0;
        var path=new AcousticPaths().trace(map,field,ear,Profile.DRY,.65f,.5,.5,.5,36,31,41);
        assertTrue(path.wallMetres()>0);
        assertTrue(reads[0]<AcousticScene.MAX_READS,()->"reads="+reads[0]);
    }
    @Test void actualPcmFollowsTheDetourAndLongerRoutesLoseMoreTreble() {
        double gain=1,brightness=1;
        float delay=0;
        for (int radius:new int[]{2,6,10,14}) {
            var path=trace(platform(radius));
            assertEquals(EDGE,path.route());
            var p=path.profile();
            assertTrue(path.extraMs()>delay);
            int sample=frames(48000,path.extraMs());
            var engine=new RoomReverb(48000,p);
            // Compare steady-state transfer functions, after the startup
            // fade. Otherwise a shorter path arrives earlier in the ramp.
            engine.process(ByteBuffer.allocate(24000).position(24000),p);
            var block=ByteBuffer.allocate(2*(sample+192)).order(ByteOrder.nativeOrder());
            block.putShort((short)30000).position(block.capacity());
            engine.process(block,p);
            assertTrue(Math.abs(block.getShort(0))<8);
            assertTrue(Math.abs(block.getShort(2*(sample-1)))<10);
            assertTrue(block.getShort(2*sample)>100);
            double bass=0,high=0;
            for (int i=sample;i<sample+192;i++) {
                int value=block.getShort(2*i);
                bass+=value;high+=value*Math.cos(Math.PI*(i-sample)/3);
            }
            assertTrue(bass>0 && bass/30000<gain);
            assertTrue(high>0 && high/bass<brightness);
            gain=bass/30000;brightness=high/bass;delay=path.extraMs();
        }
    }
}
