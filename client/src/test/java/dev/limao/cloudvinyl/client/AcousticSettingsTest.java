package dev.limao.cloudvinyl.client;

import org.junit.jupiter.api.Test;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Random;
import static dev.limao.cloudvinyl.Catalog.JSON;
import static dev.limao.cloudvinyl.client.AcousticSettings.*;
import static dev.limao.cloudvinyl.client.AcousticSettings.Parameter.*;
import static dev.limao.cloudvinyl.client.AcousticPaths.Route.*;
import static dev.limao.cloudvinyl.client.AcousticMaterial.*;
import static dev.limao.cloudvinyl.client.RoomReverb.*;
import static dev.limao.cloudvinyl.client.RoomSampler.*;
import static org.junit.jupiter.api.Assertions.*;

class AcousticSettingsTest {
    private static final Surface ROOM=(x,y,z)->y<0 || y>=6 || Math.abs(x)>6 || Math.abs(z)>8?TIMBER.code:0;
    private static Surface yard(int height) {
        return (x,y,z)->y<0 || (Math.abs(x)==7 || Math.abs(z)==7) && y<height?STONE.code:0;
    }
    private static AcousticField field(Surface world,AcousticSettings settings) {
        var field=new AcousticField(settings);
        field.start(.5,1.62,-1.5);
        while (!field.done()) field.advance(world,4);
        return field;
    }
    private static AcousticPaths.Result trace(Surface world,AcousticSettings settings) {
        var ear=measure(world,0,1,-2,true);
        var base=Profile.between(ear,measure(world,0,0,2,false),Math.hypot(4,1.12),false,.65f);
        return new AcousticPaths(settings).trace(world,field(world,settings),ear,base,.65f,.5,1.62,-1.5,0,0,2);
    }
    @Test void everySectionAtAllExtremesProducesStableAudioDuringLiveChanges() {
        Surface[] scenes={ROOM,yard(12),(x,y,z)->y<0?STONE.code:0,
            (x,y,z)->z==0 && x!=2?STONE.code:ROOM.at(x,y,z),
            (x,y,z)->y<0 || z==0?STONE.code:y<3?WATER.code:0};
        var profiles=new ArrayList<Profile>();
        for (var section:Section.values()) for (int mask=0;mask<256;mask++) {
            var config=DEFAULT;
            for (int j=0;j<section.rows.length;j++) {
                var p=section.rows[j];
                config=config.with(p,(mask&(1<<j))==0?p.min:p.max);
            }
            for (var scene:scenes) {
                var target=trace(scene,config).profile();
                assertTrue(target.decaySec()>=.08f && target.decaySec()<=4);
                assertTrue(target.directGain()>=0 && target.directGain()<=1);
                assertTrue(target.wet()>=0 && target.wet()<=1);
                assertTrue(Float.isFinite(target.pattern().tail()) && target.pattern().tail()>=0);
                profiles.add(target);
            }
        }
        var random=new Random(1217);
        Collections.shuffle(profiles,random);
        var prior=NativeReverb.backend();
        try {
            NativeReverb.enable(true);
            var backend=NativeReverb.backend();
            for (int hz:new int[]{8000,48000,192000}) {
                var java=new RoomReverb(hz,profiles.getFirst());
                var effect=new RoomEffect(hz);
                var samples=new byte[2*(hz/65)];
                var a=ByteBuffer.allocateDirect(samples.length).order(ByteOrder.nativeOrder());
                var b=ByteBuffer.allocateDirect(samples.length).order(ByteOrder.nativeOrder());
                for (var target:profiles) {
                    random.nextBytes(samples);
                    a.clear().put(samples);b.clear().put(samples);
                    assertEquals(java.process(a,target),effect.process(b,target));
                    assertEquals(backend.label,effect.backend());
                    assertEquals(-1,a.flip().mismatch(b.flip()));
                }
            }
        } finally {NativeReverb.enable(prior!=NativeReverb.Backend.JAVA);}
    }
    @Test void badEntriesStayLocalAndSavedValuesAreBounded() {
        assertSame(AUTO,JSON.fromJson("{}",AcousticSettings.class));
        assertSame(AUTO,JSON.fromJson("[]",AcousticSettings.class));
        var mixed=JSON.fromJson("""
            {"rays":100000000000,"bounces":-6,"range":37,"adaptation":null,
             "occlusion":false,"diffraction":0,"reflections":"invalid","decay":200}
            """,AcousticSettings.class);
        assertEquals(48,mixed.get(RAYS));assertEquals(1,mixed.get(BOUNCES));assertEquals(37,mixed.get(RANGE));
        assertEquals(65,mixed.get(ADAPTATION));assertEquals(100,mixed.get(OCCLUSION));
        assertEquals(0,mixed.get(DIFFRACTION));assertEquals(100,mixed.get(REFLECTIONS));
        assertEquals(150,mixed.get(DECAY));
        var saved=JSON.toJson(mixed);
        assertEquals(saved,JSON.toJson(JSON.fromJson(saved,AcousticSettings.class)));
        for (var p:Parameter.values()) {
            assertEquals(p.normal,DEFAULT.get(p));
            assertEquals(p.min,mixed.with(p,Integer.MIN_VALUE).get(p));
            assertEquals(p.max,mixed.with(p,Integer.MAX_VALUE).get(p));
        }
    }
    @Test void eachDeviceTierRespectsLauncherLimitsAndDoesNotTreatEveryArmCpuAsAPhone() {
        assertEquals(Quality.ECO,Quality.recommend(false,2,8192));
        assertEquals(Quality.ECO,Quality.recommend(false,8,900));
        assertEquals(Quality.LOW,Quality.recommend(false,8,1536));
        assertEquals(Quality.LOW,Quality.recommend(true,4,2304));
        assertEquals(Quality.MEDIUM,Quality.recommend(false,4,2304));
        assertEquals(Quality.MEDIUM,Quality.recommend(true,16,8192));
        assertEquals(Quality.MEDIUM,Quality.recommend(false,8,4096));
        assertEquals(Quality.HIGH,Quality.recommend(false,10,4096));
        assertEquals(Quality.LOW,Quality.recommend(true,7,4096));
        assertEquals(Quality.LOW,Quality.recommend(true,8,3071));
        assertEquals(Quality.MEDIUM,Quality.recommend(true,8,3072));
        assertEquals(Quality.ECO,Quality.recommend(true,6,1535));
        assertEquals(Quality.HIGH,Quality.recommend(false,16,6144));
        assertEquals(Quality.ULTRA,Quality.recommend(false,16,8192));
        assertSame(AUTO,JSON.fromJson(JSON.toJson(AUTO),AcousticSettings.class));
        assertSame(AUTO,JSON.fromJson("{\"preset\":\"broken\",\"occlusion\":false}",AcousticSettings.class));
        assertEquals("AUTO",AUTO.preset());
        assertSame(AUTO,AUTO.with(RAYS,AUTO.get(RAYS)));
        assertFalse(AUTO.hasCustom());
    }
    @Test void autoUsesTheWholeRecommendedProfileAndNeverRaisesItOnAResourceCut() {
        int[] threads={1,2,3,4,7,8,9,10,15,16,24};
        int[] heaps={768,1023,1024,1535,1536,2047,2048,3071,3072,4095,4096,8191,8192,16384};
        // Minimum JVM limits for each consecutive tier, desktop then Android.
        for (boolean phone:new boolean[]{false,true}) for (int cores:threads) for (int heap:heaps) {
            var minimum=phone?new int[][]{{3,1536},{8,3072}}:
                new int[][]{{3,1024},{4,2048},{10,4096},{16,8192}};
            int expected=0;
            for (var row:minimum) if (cores>=row[0] && heap>=row[1]) expected++;
            assertEquals(Quality.values()[expected],Quality.recommend(phone,cores,heap),
                "phone="+phone+" threads="+cores+" heap="+heap);
        }
        int[][] values={{12,1,24,2,48,1,3},{18,2,36,3,70,2,5},{24,3,50,4,94,3,8},
                        {36,5,56,6,110,5,12},{48,8,64,8,128,8,16}};
        for (var q:Quality.values()) {
            var selected=DEFAULT.with(q);
            int[] row=values[q.ordinal()];
            for (var p:Parameter.values()) {
                int expected=switch (p) {
                    case RAYS -> row[0];
                    case BOUNCES -> row[1];
                    case RANGE -> row[2];
                    case BENDS,RIM_ATTEMPTS,OPENING_CHECKS -> row[3];
                    case PATH_LENGTH -> row[4];
                    case CONNECTIONS -> row[5];
                    case BLOCKED_CONNECTIONS -> row[6];
                    default -> p.normal;
                };
                assertEquals(expected,selected.get(p),q+" "+p);
                if (q==RECOMMENDED) assertEquals(expected,AUTO.get(p));
            }
        }
    }
    @Test void allControlsAreReachableAndOnlySharedFieldInputsInvalidateTheGrid() {
        var keys=new HashSet<String>();
        var rows=EnumSet.noneOf(Parameter.class);
        var inputs=EnumSet.of(RAYS,BOUNCES,RANGE,PATH_LENGTH,SCATTER,AIR_ABSORPTION);
        for (var section:Section.values()) {
            assertEquals(8,section.rows.length);
            for (var p:section.rows) {
                assertTrue(rows.add(p));assertTrue(keys.add(p.key));
                assertEquals(p==RAYS?2:1,p.step);
                for (int i=p.min;i<=p.max;i+=p.step) {
                    var edited=DEFAULT.with(p,i);
                    assertEquals(i,edited.get(p));
                    assertEquals(i==p.normal || !inputs.contains(p),edited.sameSampling(DEFAULT),p.key);
                    assertEquals(i,JSON.fromJson(JSON.toJson(edited),AcousticSettings.class).get(p));
                }
            }
        }
        assertEquals(32,rows.size());assertEquals(EnumSet.allOf(Parameter.class),rows);
    }
    @Test void olderEightValueFilesAndSavedCustomSlotsHaveDeviceIndependentDefaults() {
        String old="""
            {"rays":36,"bounces":4,"range":60,"adaptation":0,"occlusion":85,
             "diffraction":70,"reflections":65,"decay":95}
            """.trim();
        var legacy=JSON.fromJson(old,AcousticSettings.class);
        var selected=JSON.fromJson("{\"preset\":\"CUSTOM\","+old.substring(1),AcousticSettings.class);
        var slot=JSON.fromJson("{\"preset\":\"ULTRA\",\"custom\":"+old+"}",AcousticSettings.class);
        assertEquals("ULTRA",slot.preset());
        assertEquals(8,slot.get(BENDS));assertEquals(8,slot.get(BOUNCES));
        var saved=JSON.fromJson(JSON.toJson(slot.followDevice()),AcousticSettings.class);
        assertTrue(saved.automatic);
        for (var entry:new AcousticSettings[]{legacy,selected,slot.recall(),saved.recall()}) {
            assertEquals("CUSTOM",entry.preset());
            assertEquals(JSON.toJson(legacy),JSON.toJson(entry));
            for (var p:Parameter.values()) if (p.ordinal()>DECAY.ordinal()) assertEquals(p.normal,entry.get(p));
            assertEquals(36,entry.get(RAYS));assertEquals(4,entry.get(BOUNCES));assertEquals(60,entry.get(RANGE));
            assertEquals(0,entry.get(ADAPTATION));assertEquals(85,entry.get(OCCLUSION));
            assertEquals(70,entry.get(DIFFRACTION));assertEquals(65,entry.get(REFLECTIONS));assertEquals(95,entry.get(DECAY));
        }
        var partial=JSON.fromJson("""
            {"preset":"HIGH","bends":9,"rays":15,"tailTone":103,"preDelay":-4,"connections":null}
            """,AcousticSettings.class);
        assertEquals("CUSTOM",partial.preset());assertEquals(16,partial.get(RAYS));
        assertEquals(8,partial.get(BENDS));assertEquals(5,partial.get(BOUNCES));assertEquals(5,partial.get(CONNECTIONS));
        assertEquals(103,partial.get(TAIL_TONE));assertEquals(0,partial.get(PRE_DELAY));
    }
    @Test void editingAnythingIsCustomUntilAPresetIsExplicitlyChosen() {
        for (var p:Parameter.values()) {
            var custom=DEFAULT.with(p,p.normal==p.max?p.min:p.max);
            assertEquals("CUSTOM",custom.preset());
            assertEquals("CUSTOM",custom.with(p,p.normal).preset());
            assertEquals("CUSTOM",JSON.fromJson(JSON.toJson(custom),AcousticSettings.class).preset());
        }
        var custom=DEFAULT.with(OCCLUSION,75).with(DECAY,120);
        for (var q:Quality.values()) {
            var selected=custom.with(q);
            assertEquals(q.name(),selected.preset());assertEquals(q.rays,selected.get(RAYS));
            assertEquals(q.bounces,selected.get(BOUNCES));assertEquals(q.range,selected.get(RANGE));
            assertEquals(100,selected.get(OCCLUSION));assertEquals(100,selected.get(DECAY));
            for (var s:new AcousticSettings[]{selected,selected.followDevice()}) {
                var reloaded=JSON.fromJson(JSON.toJson(s),AcousticSettings.class);
                assertEquals(s.preset(),reloaded.preset());
                assertEquals(JSON.toJson(custom),JSON.toJson(reloaded.recall()));
            }
        }
        var edited=JSON.fromJson("{\"preset\":\"low\",\"decay\":115}",AcousticSettings.class);
        assertEquals("CUSTOM",edited.preset());assertEquals(115,edited.get(DECAY));
        assertEquals(Quality.LOW.range,edited.get(RANGE));
        var flat=JSON.fromJson("{\"rays\":24,\"bounces\":3,\"range\":50}",AcousticSettings.class);
        assertEquals("CUSTOM",flat.preset());
        assertTrue(flat.sameSampling(DEFAULT));
    }
    @Test void customBounceLimitSurvivesReloadAndPresetChanges() {
        assertEquals(3,DEFAULT.get(BOUNCES));
        assertEquals(8,Quality.ULTRA.bounces);
        for (int depth:new int[]{1,4,5,8,9}) {
            int expected=Math.min(depth,8);
            var settings=JSON.fromJson("{\"bounces\":"+depth+"}",AcousticSettings.class);
            assertEquals(expected,settings.get(BOUNCES));
            assertEquals("CUSTOM",settings.preset());
            assertEquals(expected,JSON.fromJson(JSON.toJson(settings),AcousticSettings.class).get(BOUNCES));
            var selected=JSON.fromJson(JSON.toJson(settings.with(Quality.ULTRA)),AcousticSettings.class);
            assertEquals(8,selected.get(BOUNCES));
            assertEquals(expected,selected.recall().get(BOUNCES));
        }
    }
    @Test void everyDepthFitsTheDebugPath() {
        // Even eight room diagonals fit within the 94 m path budget.
        Surface room=(x,y,z)->y<0 || y>=4 || Math.abs(x)>3 || Math.abs(z)>3?TIMBER.code:0;
        for (int count=12;count<=48;count+=2) for (int depth=1;depth<=BOUNCES.max;depth++) {
            var settings=DEFAULT.with(RAYS,count).with(BOUNCES,depth);
            var f=field(room,settings);
            assertTrue(f.ready);assertEquals(1,f.closure);assertEquals(count*depth,f.nodes.length);
            for (int i=0;i<count;i++)
                assertEquals(Math.pow(.8,depth),f.nodes[(i+1)*depth-1].energy,1e-6);
            double expected=0;
            for (int i=1;i<=depth;i++) expected+=Math.pow(.8,i);
            assertEquals(expected/depth,f.returnEnergy,1e-6);
            var sketch=new AcousticSketch();
            var ear=measure(room,0,1,-2,true);
            var a=new AcousticPaths(settings).trace(room,f,ear,Profile.between(ear,ear,4,false,.65f),
                .65f,.5,1.62,-1.5,0,0,2,sketch);
            assertEquals(DIRECT,a.route());assertTrue(a.profile().active());
            assertTrue(sketch.count>0 && sketch.count<=6);
            assertTrue(sketch.path.length>=3*(depth+2));
        }
    }
    @Test void shorterProbeRangeReducesWorkWithoutTruncatingTheSourcePath() {
        int[] reads={0};
        Surface empty=(x,y,z)->{reads[0]++;return 0;};
        field(empty,DEFAULT.with(RANGE,12));
        int shortReads=reads[0];reads[0]=0;
        field(empty,DEFAULT.with(RANGE,64));
        assertTrue(reads[0]>4*shortReads);
        Surface farWall=(x,y,z)->z==44?STONE.code:0;
        var path=new AcousticPaths(DEFAULT.with(RANGE,12)).firstPage(farWall,Profile.DRY,.65f,.5,.5,.5,0,0,60);
        assertEquals(TRANSMITTED,path.route());assertEquals(1,path.wallMetres(),1e-5);
    }
    @Test void totalLengthAndDirectionalScatterAffectTheFieldButAirChangesOnlyItsColour() {
        var cfg=DEFAULT.with(Quality.ULTRA).with(SCATTER,0);
        var shortPath=field(ROOM,cfg.with(PATH_LENGTH,12));
        var longPath=field(ROOM,cfg);
        var diffuse=field(ROOM,cfg.with(SCATTER,125));
        var air=field(ROOM,cfg.with(AIR_ABSORPTION,200));
        assertEquals(0,longPath.roughness);assertTrue(diffuse.roughness>0);
        assertNotEquals(longPath.nodes[1].x,diffuse.nodes[1].x);
        assertTrue(longPath.returnEnergy>shortPath.returnEnergy);
        assertTrue(air.hfGain<longPath.hfGain);
        for (int i=0;i<air.nodes.length;i++) {
            var node=shortPath.nodes[i];
            if (node.energy>0) assertTrue(node.distance<=12.00001);
            assertEquals(longPath.nodes[i].distance,air.nodes[i].distance);
            assertEquals(longPath.nodes[i].energy,air.nodes[i].energy);
        }
    }
    @Test void normalConnectionsRequireEnoughEnergyAndDoNotUseTheObstructedBudget() {
        // Supply known two-bounce contacts. No image sources in this fixture.
        for (int count:new int[]{14,18,28,42,48}) {
            var cfg=DEFAULT.with(RAYS,count).with(BOUNCES,2).with(BLOCKED_CONNECTIONS,0);
            var f=field(ROOM,cfg);
            for (int i=0;i<count;i++) {
                var node=f.nodes[2*i+1];
                node.energy=.40f;
                node.distance=8+i;
                node.x=.5;node.y=2;node.z=0;
            }
            var pass=cfg.with(CONNECTIONS,4).with(MIN_ENERGY,39);
            for (var s:new AcousticSettings[]{pass,pass.with(CONNECTIONS,0),pass.with(MIN_ENERGY,41),
                    pass.with(EARLY_PATHS,1),pass.with(EXTRA_DISTANCE,1)}) {
                var result=new AcousticPaths(s).trace(ROOM,f,Room.OPEN,Profile.DRY,.65f,.5,1.62,-1.5,0,0,2);
                int expected=s==pass?4:s.get(EARLY_PATHS)==1?1:0;
                assertEquals(expected,result.reflections(),"rays="+count);
                assertEquals(1,result.directGain());
            }
        }
    }
    @Test void theLastRayCanBeReachedAtEveryEvenResolution() {
        for (int rays=12;rays<=48;rays+=2) {
            var settings=DEFAULT.with(RAYS,rays).with(BOUNCES,2);
            var f=field(ROOM,settings);
            var tracer=new AcousticPaths(settings);
            for (var node:f.nodes) node.energy=0;
            for (int i=1;i<f.nodes.length;i+=2) {
                f.nodes[i].energy=.6f;
                var result=tracer.trace(ROOM,f,Room.OPEN,Profile.DRY,.65f,.5,1.62,-1.5,0,0,2);
                assertEquals(1,result.reflections(),"rays="+rays+" index="+i);
                f.nodes[i].energy=0;
            }
        }
    }
    @Test void earlyAndLateGainColourAndPredelayAreIndependent() {
        var base=trace(ROOM,DEFAULT).profile();
        var first=trace(ROOM,DEFAULT.with(EARLY_GAIN,0).with(EARLY_TONE,50)).profile();
        var late=trace(ROOM,DEFAULT.with(TAIL_GAIN,0).with(TAIL_TONE,50).with(PRE_DELAY,150)).profile();
        assertTrue(base.pattern().g1()>0 && base.pattern().tail()>0);
        assertEquals(0,Math.abs(first.pattern().g1())+Math.abs(first.pattern().g2())+Math.abs(first.pattern().g3())+
            Math.abs(first.pattern().g4())+Math.abs(first.pattern().g5()));
        assertEquals(base.pattern().tail(),first.pattern().tail());
        assertEquals(base.toneHz()/2,first.toneHz());assertEquals(base.cutoffHz(),first.cutoffHz());
        assertEquals(0,late.pattern().tail());assertEquals(base.pattern().g1(),late.pattern().g1());
        assertEquals(base.toneHz(),late.toneHz());assertEquals(base.cutoffHz()/2,late.cutoffHz());
        assertEquals(base.pattern().pre()*1.5f,late.pattern().pre(),1e-5);
        assertEquals(base.directGain(),first.directGain());assertEquals(base.directGain(),late.directGain());
        Surface hall=(x,y,z)->y<0 || y>=14 || Math.abs(x)>=12 || Math.abs(z)>=22?TIMBER.code:0;
        var earlier=trace(hall,DEFAULT.with(LATE_START,10)).profile();
        var later=trace(hall,DEFAULT.with(LATE_START,100)).profile();
        assertEquals(Space.HALL,earlier.space());
        assertTrue(earlier.pattern().tail()>later.pattern().tail());
        assertEquals(earlier.pattern().pre(),later.pattern().pre());
    }
    @Test void anOffAxisWindowIncludesTheExactHorizontalAndVerticalLimits() {
        Surface map=(x,y,z)->z==0 && (x!=6 || y!=3)?STONE.code:0;
        var cfg=DEFAULT.with(REFLECTIONS,0).with(OPENING_RANGE,6).with(OPENING_HEIGHT,2);
        var aperture=trace(map,cfg);
        assertEquals(EDGE,aperture.route());assertEquals(6.5,aperture.x());assertEquals(3.5,aperture.y());
        assertEquals(TRANSMITTED,trace(map,cfg.with(OPENING_RANGE,5)).route());
        assertEquals(TRANSMITTED,trace(map,cfg.with(OPENING_HEIGHT,1)).route());
        assertEquals(TRANSMITTED,trace(map,cfg.with(OPENING_CHECKS,0)).route());
        var dark=trace(map,cfg.with(EDGE_TONE,50));
        assertEquals(aperture.profile().toneHz()/2,dark.profile().toneHz());
        assertEquals(aperture.directHF(),dark.directHF());
        var wall=trace(map,cfg.with(WALL_HIGH,0));
        assertEquals(1,wall.directHF());assertEquals(aperture.directGain(),wall.directGain());
        assertEquals(aperture.profile().toneHz(),wall.profile().toneHz());
    }
    @Test void aRaisedWindowAndAnOffsetStairwellNeedThreeClearSegments() {
        Surface window=(x,y,z)->z==0 && (x!=2 || y!=2)?STONE.code:ROOM.at(x,y,z);
        var bent=trace(window,DEFAULT);
        assertEquals(EDGE,bent.route());assertEquals(2.5,bent.x());assertEquals(2.5,bent.y());
        assertEquals(TRANSMITTED,trace((x,y,z)->z==1?STONE.code:window.at(x,y,z),DEFAULT).route());
        assertEquals(UNKNOWN,trace((x,y,z)->z==0?-1:window.at(x,y,z),DEFAULT).route());
        Surface stairs=(x,y,z)->y==3 && (x!=2 || z!=1)?STONE.code:0;
        var path=new AcousticPaths().trace(stairs,null,Room.OPEN,Profile.DRY,.65f,.5,6.62,.5,0,0,0);
        assertEquals(EDGE,path.route());assertEquals(2.5,path.x());assertEquals(1.5,path.z());
    }
    @Test void theSameRoomLabelFollowsContinuousWallHeightAndTheActualImpulseTail() {
        float previous=0,send=0;
        long power=0;
        for (int height:new int[]{2,6,12,20}) {
            var map=yard(height);
            assertEquals("courtyard",measure(map,0,1,-2,true).environmentKey());
            var p=trace(map,DEFAULT).profile();
            assertEquals(Space.CLIFF,p.space());
            assertEquals(1,p.directGain());
            assertTrue(p.decaySec()>previous);
            assertTrue(p.wet()*p.pattern().tail()>send);
            previous=p.decaySec();send=p.wet()*p.pattern().tail();
            var engine=new RoomReverb(48000,p);
            var block=ByteBuffer.allocate(48000).order(ByteOrder.nativeOrder()).position(48000);
            engine.process(block,p);
            block.putShort(0,(short)28000);
            engine.process(block,p);
            assertEquals(28000,block.getShort(0));
            long energy=0;
            // After the early taps, before the short courtyard response
            // falls below the 16-bit output floor (120 to 500 ms).
            for (int i=11520;i<48000;i+=2) {
                int sample=block.getShort(i);
                energy+=(long)sample*sample;
            }
            assertTrue(energy>power,"height="+height+" energy="+energy);power=energy;
        }
        var low=trace(yard(2),DEFAULT.with(ADAPTATION,0));
        var high=trace(yard(20),DEFAULT.with(ADAPTATION,0));
        assertEquals(low.profile().decaySec(),high.profile().decaySec(),1e-5);
        assertEquals(field(yard(6),DEFAULT).decaySec,trace(yard(6),DEFAULT.with(ADAPTATION,100)).profile().decaySec(),1e-5);
    }
    @Test void aClosedHallRetainsItsDiffuseTailAndStillAllowsFullAdaptation() {
        Surface hall=(x,y,z)->y<0 || y>=14 || Math.abs(x)>=12 || Math.abs(z)>=22?TIMBER.code:0;
        var fixed=trace(hall,DEFAULT.with(ADAPTATION,0)).profile();
        var auto=trace(hall,DEFAULT).profile();
        var measured=trace(hall,DEFAULT.with(ADAPTATION,100)).profile();
        assertEquals(Space.HALL,auto.space());
        assertEquals(fixed.directGain(),auto.directGain());
        assertEquals(fixed.pattern().a(),auto.pattern().a());
        assertEquals(field(hall,DEFAULT).decaySec,measured.decaySec(),1e-5);
        // At the default setting the calibrated response still carries
        // most of the diffuse send. The slider can reach either endpoint.
        float start=fixed.wet()*fixed.pattern().tail();
        float end=measured.wet()*measured.pattern().tail();
        float mixed=auto.wet()*auto.pattern().tail();
        assertNotEquals(start,end,1e-5);
        assertTrue(Math.abs(mixed-start)<Math.abs(mixed-end));
        assertTrue(mixed>Math.min(start,end) && mixed<Math.max(start,end));
    }
    @Test void theSurveyDistinguishesRoofAndSideCoverageWithoutExtraRays() {
        Surface shelter=(x,y,z)->y<0 || y==5 && Math.abs(x)<8 && Math.abs(z)<8?STONE.code:0;
        Surface street=(x,y,z)->y<0 || Math.abs(x)==5 && y<9?STONE.code:0;
        Surface cliff=(x,y,z)->y<0 || x==5?STONE.code:0;
        Surface shaft=(x,y,z)->y<0 || y==15 || Math.abs(x)==3 || Math.abs(z)==3?STONE.code:0;
        Surface gallery=(x,y,z)->y<0 || Math.abs(x)==5 && y<3 ||
            y==7 && Math.abs(x)<4 && Math.abs(z)<4?STONE.code:0;
        assertEquals("shelter",measure(shelter,0,1,-2,true).environmentKey());
        assertEquals("alley",measure(street,0,1,-2,true).environmentKey());
        assertEquals("cliff",measure(cliff,0,1,-2,true).environmentKey());
        assertEquals("shaft",measure(shaft,0,1,-2,true).environmentKey());
        assertEquals("gallery",measure(gallery,0,1,-2,true).environmentKey());
        var wall=trace(cliff,DEFAULT).profile();
        var between=trace(street,DEFAULT).profile();
        assertTrue(between.decaySec()>wall.decaySec());
        assertEquals(0,trace((x,y,z)->y<0?STONE.code:0,DEFAULT).profile().pattern().tail());
    }
    @Test void aFloorAloneNeverMakesExtraEchoesEvenWithHalfTheFieldUnavailable() {
        var eco=DEFAULT.with(Quality.ECO);
        Surface known=(x,y,z)->y<0?STONE.code:0;
        Surface partial=(x,y,z)->y<0?STONE.code:y>1?-1:0;
        var f=field(partial,eco);
        assertTrue(f.ready);
        assertEquals(.5f,f.confidence);
        assertEquals(0,f.diffuse);
        for (var world:new Surface[]{known,partial}) {
            var out=trace(world,eco);
            assertEquals(DIRECT,out.route());
            assertEquals(0,out.reflections());
            var taps=out.profile().pattern();
            assertTrue(taps.g1()>0);
            assertEquals(0,Math.abs(taps.g2())+Math.abs(taps.g3())+Math.abs(taps.g4())+Math.abs(taps.g5()));
            assertEquals(0,taps.tail());
        }
    }
    @Test void allPresetsRespondToWallHeightAndRetainAnOpenSky() {
        for (var q:Quality.values()) {
            var settings=DEFAULT.with(q);
            var low=trace(yard(2),settings).profile();
            var high=trace(yard(12),settings).profile();
            assertTrue(high.decaySec()>2*low.decaySec(),q.label);
            assertTrue(high.wet()*high.pattern().tail()>low.wet()*low.pattern().tail(),q.label);
            assertEquals(0,trace((x,y,z)->y<0?STONE.code:0,settings).profile().pattern().tail(),q.label);
        }
    }
    @Test void exhaustingTheTravelBudgetInALargeEnclosedChamberDoesNotRepresentAnExit() {
        // First contact lies between 35 and 62 m. Every subsequent segment
        // is shortened by the 94 m total cap, even if it misses the far wall.
        Surface chamber=(x,y,z)->Math.max(Math.max(Math.abs(x),Math.abs(y-1)),Math.abs(z+2))>=36?TIMBER.code:0;
        var f=field(chamber,DEFAULT.with(Quality.ULTRA).with(PATH_LENGTH,94));
        assertTrue(f.ready);
        assertEquals(1,f.confidence);
        assertTrue(f.closure<1);
        assertEquals(3.4f,f.decaySec,1e-5f);
    }
    @Test void wallOpeningAndReflectionControlsAreIndependent() {
        Surface sealed=(x,y,z)->z==0?STONE.code:ROOM.at(x,y,z);
        Surface hole=(x,y,z)->z==0 && x!=2?STONE.code:ROOM.at(x,y,z);
        var normal=trace(sealed,DEFAULT);
        var muted=trace(sealed,DEFAULT.with(OCCLUSION,150));
        assertTrue(muted.directGain()<normal.directGain() && muted.directHF()<normal.directHF());
        assertEquals(0,muted.profile().wet());assertEquals(0,muted.returnGain());
        var clear=trace(sealed,DEFAULT.with(OCCLUSION,0));
        assertEquals(1,clear.directGain());assertEquals(1,clear.directHF());
        Surface water=(x,y,z)->z==1?WATER.code:sealed.at(x,y,z);
        var mixed=trace(water,DEFAULT.with(OCCLUSION,0));
        var onlyWater=trace((x,y,z)->z==1?WATER.code:ROOM.at(x,y,z),DEFAULT);
        assertTrue(mixed.directHF()<1);
        assertEquals(onlyWater.directHF(),mixed.directHF(),1e-6);
        assertEquals(onlyWater.profile().directHz(),mixed.profile().directHz(),1e-4);
        var edge=trace(hole,DEFAULT);var quiet=trace(hole,DEFAULT.with(DIFFRACTION,50));
        assertEquals(EDGE,edge.route());assertEquals(EDGE,quiet.route());
        assertEquals(edge.profile().pattern().g1()/2,quiet.profile().pattern().g1(),1e-6);
        assertEquals(edge.directGain(),quiet.directGain());assertTrue(quiet.steer()<edge.steer());
        assertNotEquals(EDGE,trace(hole,DEFAULT.with(DIFFRACTION,0)).route());
        var edgeOnly=trace(hole,DEFAULT.with(REFLECTIONS,0));
        assertEquals(edge.profile().pattern().g1(),edgeOnly.profile().pattern().g1());
        assertEquals(0,edgeOnly.profile().pattern().tail());assertEquals(0,edgeOnly.reflections());
        var room=trace(ROOM,DEFAULT).profile();
        var shortRoom=trace(ROOM,DEFAULT.with(REFLECTIONS,50).with(DECAY,50)).profile();
        assertEquals(room.wet()/2,shortRoom.wet());assertEquals(room.decaySec()/2,shortRoom.decaySec());
        assertEquals(room.pattern(),shortRoom.pattern());
        assertFalse(trace(ROOM,DEFAULT.with(REFLECTIONS,0)).profile().active());
    }
    @Test void largeSweepsAndLiveEditsStayWithinBudgetAndPublishOnlyCompleteFields() {
        var scene=new AcousticScene(7);
        scene.debug=true;
        var sources=new AcousticScene.Source[7];
        for (int i=0;i<7;i++) sources[i]=new AcousticScene.Source(i-3,1,4);
        var high=DEFAULT.with(Quality.ULTRA);
        float[] beforeEdit=new float[sources.length];
        AcousticField old=null;
        for (int tick=0;tick<100;tick++) {
            if (tick==2) scene.configure(high);
            if (tick==12) {
                old=scene.visibleField();assertNotNull(old);
                for (int i=0;i<sources.length;i++) beforeEdit[i]=sources[i].profile.decaySec();
                scene.configure(high.with(DECAY,50));
            }
            if (tick==20) scene.configure(high.with(REFLECTIONS,0));
            if (tick==30) scene.configure(DEFAULT.with(Quality.ECO));
            if (tick==45) scene.configure(high);
            long before=scene.rays;
            for (var s:sources) scene.add(s,6);
            scene.update(ROOM,.5+(tick<50?0:.24*Math.abs(tick%30-15)),1.62,-1.5,tick*50L,false,.65f,true,0);
            assertTrue(scene.reads<=AcousticScene.MAX_READS && scene.rays-before<=2);
            if (tick<7 || tick>=20 && tick<32) assertNull(scene.visibleField());
            if (tick==13) assertSame(old,scene.visibleField());
            if (tick==17) for (int i=0;i<sources.length;i++)
                assertEquals(beforeEdit[i]/2,sources[i].profile.decaySec(),1e-5);
            if (tick==28) for (var s:sources) assertFalse(s.profile.active());
            if (tick==40) assertEquals(12,scene.visibleField().paths);
            if (tick>=58) for (var s:sources) assertTrue(tick*50L-s.lastTrace<=200);
        }
        assertEquals(48,scene.visibleField().paths);assertEquals(8,scene.visibleField().order);
        assertTrue(scene.completed>=5);
    }
}
