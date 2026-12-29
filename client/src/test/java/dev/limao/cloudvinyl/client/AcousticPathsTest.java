package dev.limao.cloudvinyl.client;

import java.nio.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static dev.limao.cloudvinyl.client.RoomSampler.*;
import static dev.limao.cloudvinyl.client.RoomReverb.*;
import static dev.limao.cloudvinyl.client.AcousticPaths.Route.*;

class AcousticPathsTest {
    private static final int CLOSED=VoxelRay.THIN|AcousticMaterial.TIMBER.code|VoxelRay.panel(3,0,3);
    private static final int OPEN=VoxelRay.THIN|VoxelRay.OPEN|AcousticMaterial.TIMBER.code|VoxelRay.panel(1,0,3);
    private static final Surface BOX=(x,y,z)-> y<0 || y>=6 || Math.abs(x)>6 || Math.abs(z)>8?58:0;
    static Surface wall(int door,int shift) {
        return (x,y,z)->z==0 && y>=0 && y<6?(x==shift && y<2?door:94):BOX.at(x,y,z);
    }
    private static AcousticPaths.Result sample(Surface map,int bx,boolean water) {
        Room room=measure(map,0,1,-4,true),source=measure(map,bx,0,4,false);
        var field=new AcousticField();field.start(.5,1.62,-3.5);field.advance(map,24);
        return new AcousticPaths().trace(map,field,room,Profile.between(room,source,8,water,1),1,.5,1.62,-3.5,bx,0,4);
    }
    static AcousticPaths.Result sample(Surface map) {return sample(map,0,false);}
    @Test void androidDetectionForGraphicsAndNativeLibrariesIsIndependentOfCpuArchitecture() {
        assertFalse(ClientPlatform.android("Windows 11","OpenJDK",false));
        assertFalse(ClientPlatform.android("Mac OS X","Apple Silicon",false));
        assertFalse(ClientPlatform.android("Linux","aarch64 OpenJDK",false));
        assertTrue(ClientPlatform.android("Linux","OpenJDK",true));
        assertTrue(ClientPlatform.android("Linux","Dalvik",false));
        assertTrue(ClientPlatform.android("Android","OpenJDK",false));
        assertTrue(ClientPlatform.android("Linux","PojavLauncher",false));
        assertTrue(ClientPlatform.android("Linux","Zalith Launcher",false));
        assertFalse(ClientPlatform.android("iOS","Java",false));
    }
    @Test void negativeCoordinatesAndCornerTiesNeverHitAnAdjacentVoxel() {
        var ray=new VoxelRay();ray.diffuse();
        for (int k:new int[]{0,-10000,29999844,-29999844}) {
            assertEquals(0,ray.cast((x,y,z)->x==z?0:94,k+.5,-61.1,k+.5,k-7.5,-61.1,k-7.5,true));
            assertEquals(94,ray.cast((x,y,z)->x==k-3?94:0,k+.5,1,k+.5,k-5.5,1,k+.5,true));
            assertEquals(k-2,ray.hitX,1e-6);assertEquals(1,ray.face);
            assertEquals(1,ray.thickness,1e-6);
        }
        assertEquals(0,ray.cast((x,y,z)->x==4?94:0,.5,1,.5,4,1,.5,true));
        assertEquals(0,ray.cast((x,y,z)->94,1,1,1,1,1,1,false));
        ray.emitter(0,0,2);
        assertEquals(0,ray.cast((x,y,z)->z==2?94:0,.5,.5,.5,.5,.5,2.5,true));
    }
    @Test void openDoorStillHasAnEdgeAndSlabsHaveAFreeHalf() {
        var ray=new VoxelRay();ray.diffuse();
        Surface door=(x,y,z)->z==0?OPEN:0;
        assertEquals(0,ray.cast(door,.5,.5,-2,.5,.5,2,true));
        assertEquals(OPEN,ray.cast(door,.05,.5,-2,.05,.5,2,true));
        Surface slab=(x,y,z)->z==0?94|VoxelRay.panel(2,0,8):0;
        assertEquals(0,ray.cast(slab,.5,.8,-2,.5,.8,2,false));
        assertTrue(ray.cast(slab,.5,.2,-2,.5,.2,2,false)>0);
    }
    @Test void doorOpenPanelAndSolidWallHaveThreeDistinctTransmissions() {
        var open=sample(wall(OPEN,0));var shut=sample(wall(CLOSED,0));var stone=sample(wall(94,0));
        assertEquals(open.profile().space(),shut.profile().space());
        assertEquals(DIRECT,open.route());
        assertEquals(TRANSMITTED,shut.route());
        assertEquals(TRANSMITTED,stone.route());
        assertEquals(0,open.loss());
        assertTrue(shut.loss()>.3 && shut.loss()<stone.loss());
        assertEquals(0,stone.steer());assertEquals(0,stone.reflections());
        assertTrue(shut.profile().toneHz()>stone.profile().toneHz());
    }
    @Test void doorOnEitherSideBendsTheSoundTowardAnActualOpening() {
        for (int side:new int[]{-1,1}) {
            var path=sample(wall(0,side*2));
            assertEquals(EDGE,path.route());assertTrue(path.steer()>.65f);
            assertTrue(path.extraMs()>1 && path.extraMs()<10);
            assertEquals(side*2+.5,path.x(),.01);
            var closed=sample(wall(94,0));
            // The two paths remain independent: the same physical wall,
            // plus a separate arrival from the opening.
            assertEquals(closed.directHF(),path.directHF());
            assertEquals(closed.directGain(),path.directGain());
            assertTrue(path.returnGain()>closed.returnGain());
            assertEquals(path.extraMs(),path.profile().pattern().a(),.00001);
            assertTrue(path.profile().pattern().g1()>.5f);
        }
    }
    @Test void cornerCanBeReachedButASecondBarrierInvalidatesThePath() {
        Surface corner=(x,y,z)->x>=1 && z<3?94:BOX.at(x,y,z);
        var path=sample(corner,5,false);
        assertEquals(EDGE,path.route());
        assertTrue(path.z()>=3 && path.x()<1.1);
        assertTrue(path.extraMs()>5);
        var sealed=sample((x,y,z)->z==0?94:corner.at(x,y,z),5,false);
        assertEquals(TRANSMITTED,sealed.route());assertEquals(0,sealed.steer());
    }
    @Test void finiteReflectorNeedsBothClearLegsAndAPhysicalBouncePoint() {
        Surface whole=(x,y,z)->x==4?94:0;
        Surface gap=(x,y,z)->x==4 && z!=0?94:0;
        var wall=sample(whole);var broken=sample(gap);
        assertEquals(DIRECT,wall.route());assertTrue(wall.reflections()>=1);
        assertEquals(0,broken.reflections());
        assertEquals(0,sample((x,y,z)->x==4 && z==-4?94:0).reflections());
        double dx=8,dy=1.12;
        double ms=(Math.sqrt(dx*dx+dy*dy+49)-Math.sqrt(dx*dx+dy*dy))*1000/343;
        assertEquals(ms,wall.profile().pattern().b(),.01);
    }
    @Test void crossingACellBeforeTheNextSurveyDoesNotMoveTheWallOrFloor() {
        for (int axis=0;axis<3;axis++) {
            Surface map=switch (axis) {
                case 0 -> (x,y,z)->x==5?94:0;
                case 1 -> (x,y,z)->y<0?94:0;
                default -> (x,y,z)->z==-9?94:0;
            };
            var scene=new AcousticScene(1);
            scene.debug=true;
            var source=new AcousticScene.Source(0,0,4);
            for (int step=0;step<2;step++) {
                double move=.30*step;
                scene.add(source,8);
                scene.update(map,.88+move,1.88+move,-3.88-move,100L*step,false,.65f,true,0);
                assertEquals(1,scene.scans);
                assertEquals(step+1,scene.rays);
                assertEquals(1,source.sketch.count);
                assertEquals(axis==0?5:axis==1?0:-8,source.sketch.echoes[axis],1e-6);
            }
        }
    }
    @Test void smallMovementsAlongAnEaveDoNotToggleTheRoomAndStoppingCommitsTheNewSpace() {
        Surface eave=(x,y,z)->y<0 || y>=9 && x>=0 || Math.abs(z)>12 || Math.abs(x)>12?72:0;
        assertEquals(Space.HALL,measure(eave,0,1,-4,true).space());
        assertEquals(Space.CLIFF,measure(eave,-1,1,-4,true).space());
        for (boolean traced:new boolean[]{false,true}) {
            var scene=new AcousticScene(1);
            var source=new AcousticScene.Source(0,0,4);
            for (int tick=0;tick<68;tick++) {
                double x=tick<60 && tick/3%2==0?.10:-.10;
                scene.add(source,8);
                scene.update(eave,x,1.62,-3.5,50L*tick,false,.65f,traced,0);
                // Last move out is tick 57. No new scan is needed after stopping.
                assertEquals(tick<61?Space.HALL:Space.CLIFF,source.profile.space());
                if (traced) assertEquals(DIRECT,source.result.route());
            }
            assertEquals(20,scene.scans);
            scene.add(source,8);
            scene.update(eave,5,1.62,-3.5,3500,false,.65f,traced,0);
            assertEquals(Space.HALL,source.profile.space());
        }
    }
    @Test void aWalkThroughTheSameHallRetainsItsMaterialResponseDuringDiffuseSweeps() {
        Surface hall=(x,y,z)->y<0 || y>=11 || Math.abs(z)>16 || Math.abs(x)>18?AcousticMaterial.TIMBER.code:0;
        var scene=new AcousticScene(1);
        var source=new AcousticScene.Source(4,1,10);
        int samples=0;
        float last=0;
        for (int tick=0;tick<260;tick++) {
            double x=-12+.216*Math.abs(tick%224-112);
            scene.add(source,Math.hypot(4.5-x,10));
            scene.update(hall,x,1.62,.5,50L*tick,false,.65f,true,0);
            assertTrue(scene.reads<=AcousticScene.MAX_READS);
            if (tick<8 || source.lastTrace!=50L*tick) continue;
            assertEquals(Space.HALL,source.profile.space());
            assertEquals(DIRECT,source.result.route());
            assertTrue(source.result.returnHF()<.95f,"Lost field on tick "+tick);
            float tone=source.profile.toneHz();
            if (samples++>0) assertEquals(last,tone,100,"Spectral jump on tick "+tick);
            last=tone;
        }
        assertTrue(samples>100 && scene.completed>12);
        // A watched wall invalidates the old field even if its room class
        // and material are unchanged and a sweep is already in flight.
        Surface closed=(x,y,z)->z==5?AcousticMaterial.TIMBER.code:hall.at(x,y,z);
        scene.changed(4,1,5);
        scene.add(source,10);
        scene.update(closed,5.5,1.62,.5,13100,false,.65f,true,0);
        assertEquals(TRANSMITTED,source.result.route());
        assertEquals(1,source.result.returnHF());
        assertEquals(0,source.profile.wet());
    }
    @Test void sprintingPastSevenEmittersKeepsTheRoomButTeleportingDropsTheOldSweep() {
        Surface hall=(x,y,z)->y<0 || y>=12 || Math.abs(z)>16 || Math.abs(x)>18?AcousticMaterial.TIMBER.code:0;
        var scene=new AcousticScene(7);
        var sources=new AcousticScene.Source[7];
        for (int i=0;i<sources.length;i++) sources[i]=new AcousticScene.Source(4+i,1,10-i);
        for (int tick=0;tick<240;tick++) {
            double x=-12+.36*Math.abs(tick%160-80);
            for (var s:sources) scene.add(s,Math.hypot(s.x+.5-x,s.z));
            scene.update(hall,x,1.62,.5,50L*tick,false,.65f,true,0);
            if (tick>=12) for (var s:sources) {
                assertTrue(50L*tick-s.lastTrace<=200);
                assertTrue(s.result.returnHF()<.95f);
            }
        }
        assertEquals(0,scene.exhaustions);
        scene.add(sources[0],11);
        scene.update(hall,-7.5,1.62,.5,12000,false,.65f,true,0);
        assertEquals(1,sources[0].result.returnHF());
    }
    @Test void unknownCellsDoNotMakeAReflectingOrMufflingWall() {
        var unseen=sample(wall(-1,0));
        assertEquals(UNKNOWN,unseen.route());
        assertEquals(0,unseen.steer());assertEquals(0,unseen.loss());
        var f=new AcousticField();f.start(.5,1.6,-3.5);f.advance((x,y,z)->-1,24);
        assertFalse(f.ready);
    }
    @Test void sharedThreeBounceFieldLosesEnergyAtOpeningsAndSoftWalls() {
        AcousticField[] fields={new AcousticField(),new AcousticField(),new AcousticField(),new AcousticField()};
        Surface[] surfaces={BOX,(x,y,z)->BOX.at(x,y,z)!=0?12:0,(x,y,z)->z>0?0:BOX.at(x,y,z),(x,y,z)->0};
        for (int i=0;i<4;i++) {
            var f=fields[i];f.start(.5,1.62,-3.5);
            for (int j=0;j<6;j++) f.advance(surfaces[i],4);
            assertTrue(f.ready && f.done());
        }
        assertEquals(1,fields[0].closure);
        assertTrue(fields[2].closure<fields[0].closure);
        assertTrue(fields[1].returnEnergy<fields[0].returnEnergy*.4f);
        assertEquals(0,fields[3].returnEnergy);
    }
    @Test void theWallReducesBassAndAttenuatesHighFrequenciesMore() {
        var a=sample(wall(OPEN,0)).profile();var b=sample(wall(94,0)).profile();
        double[] low=new double[2],high=new double[2];
        int k=0;
        for (var p:List.of(a,b)) {
            var dsp=new RoomReverb(48000,p);
            var buffer=ByteBuffer.allocate(48000).order(ByteOrder.LITTLE_ENDIAN);
            dsp.process(buffer.position(buffer.capacity()),p);
            buffer.clear().putShort((short)24000).position(2*96);dsp.process(buffer,p);
            for (int i=0;i<96;i++) {
                low[k]+=buffer.getShort(2*i);high[k]+=buffer.getShort(2*i)*(1-2*(i&1));
            }
            k++;
        }
        assertEquals(low[0]*b.directGain(),low[1],12);
        assertTrue(low[1]>.4*low[0] && low[1]<.45*low[0]);
        assertTrue(high[1]<.32*high[0]*b.directGain());
        var underwater=sample(wall(94,0),0,true);
        assertEquals(.15*Math.pow(.5,underwater.wallMetres()),underwater.directHF(),1e-6);
        assertEquals(1-underwater.directHF(),underwater.profile().immersion(),1e-6);
    }
    @Test void sevenSimultaneousStartsAreFilteredBeforeTheFirstTwoFullTracesFinish() {
        var scene=new AcousticScene(7);
        var sources=new AcousticScene.Source[7];
        for (int i=0;i<sources.length;i++) {
            sources[i]=new AcousticScene.Source(i-3,0,4);
            scene.add(sources[i],8);
        }
        Surface sealed=(x,y,z)->z>=-2 && z<4?AcousticMaterial.STONE.code:BOX.at(x,y,z);
        scene.update(sealed,.5,1.62,-3.5,0,false,.65f,true,0);
        assertTrue(scene.rays<=2 && scene.reads<=AcousticScene.MAX_READS);
        for (var s:sources) {
            assertNotNull(s.result);
            assertEquals(TRANSMITTED,s.result.route());
            assertTrue(s.result.wallMetres()>=6);
            assertSame(s.profile,s.result.profile());
            assertTrue(s.profile.directGain()<.007 && s.profile.immersion()>.999);
            assertEquals(0,s.profile.wet());
        }
    }
    @Test void lateBandIsBoundedAndNeverCarriesOverFromAnEarlierSurvey() {
        var field=new AcousticField();
        for (int width:new int[]{30,1,22,80}) {
            field.start(.5,.5,.5);
            field.advance((x,y,z)->Math.max(Math.abs(y),Math.max(Math.abs(x),Math.abs(z)))>=width?
                AcousticMaterial.STONE.code:0,24);
            assertTrue(field.ready);
            assertTrue(field.lateGain>=0 && field.lateGain<=10f/17);
            assertEquals(width==30 || width==22,field.lateGain>0);
        }
    }
    @Test void stationarySevenVoicesShareTheSurveyWithNoReadsBetweenUpdates() {
        var scene=new AcousticScene(7);
        var sources=new ArrayList<AcousticScene.Source>();
        for (int i=0;i<7;i++) sources.add(new AcousticScene.Source(i-3,0,4));
        int empty=0;
        for (int tick=0;tick<20;tick++) {
            long rays=scene.rays;
            for (var s:sources) scene.add(s,8);
            scene.update(BOX,.5,1.62,-3.5,50*tick,false,1,true,0);
            assertTrue(scene.rays-rays<=2 && scene.reads<=AcousticScene.MAX_READS);
            if (scene.reads==0) empty++;
        }
        assertEquals(1,scene.scans);assertEquals(1,scene.completed);assertTrue(empty>=8);
        for (var s:sources) assertEquals(DIRECT,s.result.route());
        scene.update((x,y,z)->fail("inactive world read"),0,0,0,1000,false,0,false,0);
        assertEquals(0,scene.reads);
    }
    @Test void changedBlocksTriggerEarlyRefreshAndDisablingStopsTracing() {
        var scene=new AcousticScene(1);
        var s=new AcousticScene.Source(0,0,4);
        scene.add(s,8);scene.update(wall(CLOSED,0),.5,1.62,-3.5,0,false,1,true,0);
        assertEquals(TRANSMITTED,s.result.route());
        scene.changed(0,1,0);
        scene.add(s,8);scene.update(wall(OPEN,0),.5,1.62,-3.5,100,false,1,true,0);
        assertEquals(DIRECT,s.result.route());
        long rays=scene.rays;
        scene.add(s,8);scene.update(BOX,.5,1.62,-3.5,150,false,1,false,0);
        assertNull(s.result);assertEquals(rays,scene.rays);assertTrue(s.profile.wet()>0);
        s.off();assertSame(Profile.DRY,s.profile);
    }
    @Test void anUnobservedChangeDoesNotInvalidateCachedRays() {
        var scene=new AcousticScene(1);
        var s=new AcousticScene.Source(0,0,4);
        for (int i=0;i<10;i++) {
            scene.add(s,8);scene.update(BOX,.5,1.62,-3.5,i*50,false,1,true,0);
        }
        long scans=scene.scans,rays=scene.rays;
        scene.changed(17,14,12);
        scene.add(s,8);scene.update(BOX,.5,1.62,-3.5,550,false,1,true,0);
        assertEquals(scans,scene.scans);assertEquals(rays,scene.rays);
        assertEquals(0,scene.reads);
        scene.changed(0,1,-1);
        scene.add(s,8);scene.update(BOX,.5,1.62,-3.5,600,false,1,true,0);
        assertTrue(scene.scans>scans && scene.rays>rays);
    }
    @Test void hardBudgetDefersWorkAndNeverPublishesAHalfTracedPath() {
        var scene=new AcousticScene(1);var s=new AcousticScene.Source(0,0,4);
        scene.add(s,8);scene.update(BOX,.5,1.62,-3.5,0,false,1,true,0);
        var before=s.result;
        scene.add(s,8);scene.update((x,y,z)->0,.5,1.65,-5.5,2400,false,1,true,1);
        assertSame(before,s.result);assertEquals(1,scene.exhaustions);
        assertTrue(scene.reads<AcousticScene.MAX_READS);
        scene.add(s,8);scene.update(BOX,.5,1.65,-5.5,2450,false,1,true,0);
        assertNotSame(before,s.result);
    }
    @Test void ceilingPathClearsTheFarEdgeOfTheBarrierAndHasThePredictedDelay() {
        // Coordinates of the offline spatial recordings, translated up by sixty blocks.
        // Both room heights hide the player from the jukebox. At six blocks
        // the return hits the wall on its way down to the source.
        for (int height:new int[]{6,8}) {
            Surface wall=(x,y,z)->y<0 || y>=height || Math.abs(x)>7 || z< -8 || z>6?58:z==0 && y<3?94:0;
            Room ear=measure(wall,0,1,-5,true),box=measure(wall,0,0,2,false);
            double direct=Math.hypot(7,1.62-.5);
            var path=new AcousticPaths().trace(wall,null,ear,Profile.between(ear,box,direct,false,.65f),
                                               .65f,.5,1.62,-4.5,0,0,2);
            if (height==6) {
                assertEquals(TRANSMITTED,path.route());
                assertEquals(0,path.extraMs());
            } else {
                assertEquals(REFLECTED,path.route());
                assertEquals(height,path.y(),.003);
                double indirect=Math.hypot(7,2*height-1.62-.5);
                assertEquals((indirect-direct)*1000/343,path.extraMs(),.001);
                assertTrue(path.steer()>0);
            }
        }
    }
    @Test void sevenDistantEmittersMakeProgressUnderContinuousMovementAndUpdates() {
        // Every diagonal spans several chunks. Rotate the iteration order as
        // nearby boxes enter or leave, with a listener walking back and forth.
        Surface hall=(x,y,z)-> Math.abs(x)>25 || Math.abs(z)>25 || y<0 || y>=24?94:0;
        var scene=new AcousticScene(7);
        var emitters=new AcousticScene.Source[7];
        var seen=new int[7];
        for (int i=0;i<7;i++) emitters[i]=new AcousticScene.Source(17+i,15+i,20);
        for (int tick=0;tick<600;tick++) {
            double x=-19.5+Math.abs(tick%32-16)*.22;
            for (int i=0;i<7;i++) {
                var s=emitters[(i+tick)%7];
                double distance=Math.sqrt(Math.pow(s.x+.5-x,2)+Math.pow(s.y+.5-1.62,2)+40*40);
                assertTrue(distance<64);
                scene.add(s,distance);
            }
            scene.changed(-18,1,-20);
            long before=scene.rays;
            scene.update(hall,x,1.62,-19.5,tick*50L,false,.65f,true,0);
            assertTrue(scene.reads<=AcousticScene.MAX_READS && scene.rays-before<=2);
            for (int i=0;i<7;i++) {
                var s=emitters[i];
                if (s.lastTrace==tick*50L) {
                    seen[i]++;
                    assertEquals(DIRECT,s.result.route());
                    assertSame(s.result.profile(),s.profile);
                }
                if (tick>=20) assertTrue(tick*50L-s.lastTrace<=1000,"starved emitter "+i);
            }
        }
        assertTrue(scene.completed>0);
        for (int updates:seen) assertTrue(updates>=50);
    }
    @Test void aDoorChangeWhileDiffusePathsAreInFlightNeverReusesTheOldOpening() {
        var scene=new AcousticScene(1);
        var box=new AcousticScene.Source(0,0,4);
        for (int tick=0;tick<64;tick++) {
            // Close and re-open partway through a six-tick diffuse sweep.
            if (tick==3 || tick==25) {
                scene.changed(0,0,0);
                scene.changed(0,1,0);
            }
            boolean open=tick<3 || tick>=25;
            scene.add(box,8);
            scene.update(wall(open?OPEN:94,0),.5,1.62,-3.5,50L*tick,false,.65f,true,0);
            if (tick!=3 && tick!=25) {
                assertEquals(open?DIRECT:TRANSMITTED,box.result.route());
                if (!open) assertEquals(0,box.result.reflections());
            }
        }
        assertTrue(scene.completed>=3);
    }

    static AcousticPaths.Result partition(int thickness,float strength) {
        Surface map=(x,y,z)->z>=0 && z<thickness?AcousticMaterial.STONE.code:
            (y<0 || y>=8 || Math.abs(x)>8 || Math.abs(z)>12)?AcousticMaterial.TIMBER.code:0;
        Room room=measure(map,0,1,-4,true),source=measure(map,0,1,9,false);
        var field=new AcousticField();field.start(.5,1.5,-3.5);field.advance(map,24);
        return new AcousticPaths().trace(map,field,room,Profile.between(room,source,13,false,strength),
            strength,.5,1.5,-3.5,0,1,9);
    }
    @Test void sealedPartitionsKeepAttenuatingAfterThreeBlocksWithNoWetLeak() {
        for (int blocks:new int[]{1,2,3,6,9}) {
            var path=partition(blocks,.65f);
            assertEquals(TRANSMITTED,path.route());
            assertEquals(blocks,path.wallMetres(),.00001);
            assertEquals(1,path.layers());
            assertEquals(Math.pow(.25,blocks),path.directHF(),1e-7);
            assertEquals(Math.pow(.5,blocks)*Math.pow(.25,.1*blocks),path.directGain(),1e-7);
            assertEquals(0,path.returnGain());assertEquals(0,path.profile().wet());
            assertTrue(path.profile().active());
            assertEquals(0,path.profile().pattern().tail());
            assertEquals(path.directGain(),partition(blocks,1).directGain());
        }
        assertTrue(partition(3,.15f).directGain()>partition(3,.65f).directGain());
        assertEquals(1,partition(0,.65f).directGain());
    }
    @Test void wallIsAppliedFromTheFirstSampleAndRestoresWithoutRestarting() {
        var sealed=partition(6,.65f).profile();
        var open=partition(0,.65f).profile();
        var engine=new RoomReverb(48000,sealed);
        var pcm=ByteBuffer.allocate(48000).order(ByteOrder.nativeOrder());
        pcm.putShort((short)30000).position(pcm.capacity());
        assertTrue(engine.process(pcm,sealed));
        assertTrue(Math.abs(pcm.getShort(0))<4,"No unfiltered start");
        for (int i=4000;i<pcm.capacity();i+=2) assertEquals(0,pcm.getShort(i));
        pcm.clear().putShort(36000,(short)30000).position(pcm.capacity());
        assertTrue(engine.process(pcm,open));assertEquals(30000,pcm.getShort(36000),5);
        for(int i=0;i<3;i++) engine.process(pcm,sealed);
        pcm.clear().putShort((short)30000).position(pcm.capacity());
        assertTrue(engine.process(pcm,sealed));
        assertTrue(Math.abs(pcm.getShort(0))<4);
    }
    @Test void aHalfSlabAndSixBlocksOfAirDoNotCountAsSevenSolidBlocks() {
        Surface map=(x,y,z)->z==0?AcousticMaterial.STONE.code|VoxelRay.panel(3,0,8):
            z==7?AcousticMaterial.STONE.code:0;
        var r=new VoxelRay();r.diffuse();
        r.cast(map,.5,.5,-2,.5,.5,10,true);
        assertEquals(2,r.layers);assertEquals(1.5,r.thickness,1e-6);
        assertEquals(.125,r.high(false),1e-6);
    }
}
