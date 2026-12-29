package dev.limao.cloudvinyl.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import java.nio.*;
import java.util.*;
import static dev.limao.cloudvinyl.client.NativeReverb.Backend;
import static dev.limao.cloudvinyl.client.RoomReverb.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class NativeReverbTest {
    private static final Room HALL=new Room(Space.HALL,1,.63f,24,44,15,8,1,1.5f,.58f,0,Walls.NONE);
    private static final Room FIELD=new Room(Space.FIELD,0,.32f,64,64,32,32,0,1,.48f,0,Walls.NONE);
    private static final Profile MUSIC=Profile.between(HALL,HALL,8,false,1);
    private static final Profile GROUND=Profile.between(FIELD,FIELD,8,false,1);
    private static ByteBuffer buffer(int bytes) {return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());}
    private static Backend enabled() {
        NativeReverb.enable(true);
        Backend backend=NativeReverb.backend();
        assumeTrue(backend!=Backend.JAVA,"No SIMD on this runner. See the separate Java fallback suite.");
        return backend;
    }
    @AfterEach void restore() {NativeReverb.enable(false);}

    @Test void platformsAreExplicitAndUnknownArchitecturesUseJava() {
        assertEquals("windows-x86_64",NativeReverb.platform("Windows 11","amd64",false));
        assertEquals("windows-x86",NativeReverb.platform("Windows 10","i686",false));
        assertEquals("linux-x86",NativeReverb.platform("Linux","i386",false));
        assertEquals("macos-x86_64",NativeReverb.platform("Darwin","x86_64",false));
        assertEquals("macos-arm64",NativeReverb.platform("Mac OS X","aarch64",false));
        assertEquals("android-arm64",NativeReverb.platform("Linux","arm64",true));
        assertEquals("android-arm64",NativeReverb.platform("Android","arm64-v8a",false));
        assertNull(NativeBinaries.find(NativeReverb.platform("Linux","riscv64",false)));
        assertNull(NativeBinaries.find(NativeReverb.platform("x","../test",false)));
    }
    @Test void everyBundledLibraryMatchesItsCompiledDigest() throws Exception {
        for (String key:List.of("linux-x86","linux-x86_64","linux-arm64","android-arm64",
                "windows-x86","windows-x86_64","macos-arm64","macos-x86_64")) {
            var lib=NativeBinaries.find(key);
            try (var in=getClass().getResourceAsStream("/dev/limao/cloudvinyl/natives/"+lib.file())) {
                assertNotNull(in);
                byte[] data=in.readAllBytes();
                assertEquals(lib.sha256(),HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(data)));
            }
        }
    }
    @Test void enabledNativeMatchesAllEnvironmentsIncludingDryAndRapidTransitions() {
        compare(enabled());
    }
    @Test void baselineVectorPathAlsoMatchesWhenAvx2Available() {
        Backend cpu=enabled();
        compare(cpu==Backend.AVX2?Backend.SSE2:cpu);
    }
    @Test void movingThroughRoomsAndOpeningsIsContinuousOnTheActualOpenAlPageSize() {
        var cpu=enabled();
        var hole=AcousticPathsTest.sample(AcousticPathsTest.wall(0,2)).profile();
        var closed=AcousticPathsTest.partition(6,.65f).profile();
        var water=Profile.between(HALL,HALL,5,true,1);
        var route=List.of(MUSIC,GROUND,MUSIC,GROUND,hole,closed,closed,closed,closed,
            hole,MUSIC,water,GROUND,MUSIC,hole);
        for (int hz:new int[]{44100,48000,96000}) {
            int frames=hz/14;
            var dsp=new RoomEffect(hz);
            var ref=new RoomReverb(hz,MUSIC);
            var a=buffer(2*frames);
            var b=buffer(2*frames);
            double w=2*Math.PI*100/hz,coefficient=2*Math.cos(w);
            int previous=0,last=0;
            for (int page=0;page<5*route.size();page++) {
                Profile target=route.get(page%route.size());
                a.clear();
                for (int i=0;i<frames;i++) a.putShort((short)Math.round(3500*Math.sin(w*(page*frames+i))));
                b.clear().put(0,a,0,a.position()).position(a.position());
                assertEquals(ref.process(a,target),dsp.process(b,target));
                assertEquals(cpu.label,dsp.backend());
                assertEquals(-1,a.flip().mismatch(b.flip()));
                // A pure tone follows x[n+1] = 2 cos(w) x[n] - x[n-1].
                // Test both samples straddling the boundary, including
                // when a new target arrives mid-fade or behind a wall.
                if (page!=0) {
                    int first=b.getShort(0);
                    assertEquals(coefficient*last-previous,first,12,"Boundary before page "+page);
                    assertEquals(coefficient*first-last,b.getShort(2),12,"Boundary after page "+page);
                }
                previous=b.getShort(2*frames-4);
                last=b.getShort(2*frames-2);
            }
        }
    }
    private static void compare(Backend cpu) {
        List<Profile> scene=new ArrayList<>(List.of(GROUND,Profile.DRY,Profile.DRY,MUSIC));
        for (Space space:Space.values()) {
            Room ear=new Room(space,.87f,.71f,15,20,8,3,.89f,1.5f,.48f,.64f,Walls.NONE);
            for (int d:new int[]{2,9,37}) scene.add(Profile.between(ear,HALL,d,space==Space.WATER,d==37?.24f:.9f));
        }
        // Hold the same tap pattern while varying gain, then release the
        // feedback network completely and allocate it again in a new room.
        for(int depth:new int[]{1,3,6,0,2}) scene.add(AcousticPathsTest.partition(depth,.65f).profile());
        scene.addAll(List.of(MUSIC,Profile.between(HALL,HALL,8,false,.3f),GROUND,GROUND,GROUND,
            MUSIC,Profile.DRY,Profile.DRY,Profile.DRY,MUSIC));
        for (int hz:new int[]{8000,11025,22050,32000,44100,48000,88200,96000,176400,192000}) {
            Random random=new Random(156+hz);
            RoomReverb ref=new RoomReverb(hz,GROUND);
            NativeReverb actual=new NativeReverb(hz,cpu);
            byte[] source=new byte[hz/2+37];
            var a=buffer(source.length);
            var b=buffer(source.length);
            for (int step=0;step<scene.size();step++) {
                Profile target=scene.get(step);
                for (int bytes:new int[]{1,14,243+random.nextInt(656),hz/2}) {
                    random.nextBytes(source);
                    a.clear().put(source).position(bytes);
                    b.clear().put(source).position(bytes);
                    boolean alive=ref.process(a,target);
                    assertEquals(alive,actual.process(b,target));
                    assertEquals(bytes,b.position());
                    int error=a.clear().mismatch(b.clear());
                    assertEquals(-1,error,cpu+" @ "+hz+" step "+step+" "+target.space()+" offset "+error);
                }
            }
        }
    }
    @Test void badBuffersCannotReachAudioMemory() {
        var dsp=new NativeReverb(48000,enabled());
        assertThrows(IllegalArgumentException.class,()->dsp.process(ByteBuffer.allocate(32),MUSIC));
        assertThrows(IllegalArgumentException.class,()->dsp.process(buffer(32).asReadOnlyBuffer(),MUSIC));
        assertThrows(IllegalArgumentException.class,()->dsp.process(buffer(32).order(ByteOrder.BIG_ENDIAN),MUSIC));
        assertThrows(IllegalStateException.class,()->dsp.process(buffer(33).position(1).slice()
            .order(ByteOrder.nativeOrder()).position(32),MUSIC));
        assertThrows(IllegalArgumentException.class,()->new NativeReverb(500000,enabled()));
    }
    @Test void toggleDoesNotMoveOrClearAudioAndReleasesAfterDry() {
        var wanted=enabled();
        var dsp=new RoomEffect(48000);
        var data=buffer(8192);
        for (int n=0;n<24;n++) {
            boolean use=(n/3)%2==0;
            NativeReverb.enable(use);
            data.clear();
            while (data.hasRemaining()) data.putShort((short)4000);
            assertTrue(dsp.process(data,MUSIC));
            assertEquals((use?wanted:Backend.JAVA).label,dsp.backend());
            assertEquals(data.capacity(),data.position());
            assertTrue(data.getShort(0)>0);
        }
        for(int i=0;i<4;i++) dsp.process(data,Profile.DRY);
        assertFalse(dsp.process(data,Profile.DRY));
    }
    @Test void multipleCursorsNeverShareState() {
        var a=new NativeReverb(48000,enabled());
        var b=new NativeReverb(48000,enabled());
        for (int i=0;i<12;i++) {
            var input=buffer(4800).position(4800);
            var silent=buffer(4800).position(4800);
            input.putShort(256,(short)31000);
            a.process(input,MUSIC);
            b.process(silent,MUSIC);
            assertEquals(buffer(4800),silent.flip());
        }
    }

    @Test void nativeStartsSealedAndRemainsBitExactAcrossWallAndOpening() {
        var cpu=enabled();
        var sealed=AcousticPathsTest.partition(6,.65f).profile();
        var aperture=AcousticPathsTest.sample(AcousticPathsTest.wall(0,2)).profile();
        var dsp=new NativeReverb(48000,cpu);
        var ref=new RoomReverb(48000,sealed);
        var a=buffer(8192);var b=buffer(8192);
        byte[] raw=new byte[8192];
        var random=new Random(3353);
        for(var scene:List.of(sealed,aperture,sealed,MUSIC,sealed,Profile.DRY)) {
            for(int i=0;i<7;i++) {
                random.nextBytes(raw);
                a.clear().put(raw);b.clear().put(raw);
                assertEquals(ref.process(a,scene),dsp.process(b,scene));
                assertEquals(-1,a.flip().mismatch(b.flip()));
            }
        }
    }
}
