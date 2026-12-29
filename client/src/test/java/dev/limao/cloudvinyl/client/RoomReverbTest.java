package dev.limao.cloudvinyl.client;

import org.junit.jupiter.api.Test;
import java.nio.*;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static dev.limao.cloudvinyl.client.RoomReverb.*;
import static dev.limao.cloudvinyl.client.RoomSampler.*;

class RoomReverbTest {
    private static Room sample(Surface map) {return measure(map,0,0,0,true);}
    private static Room box(int w,int h,int d,int material) {
        return sample((x,y,z)->y<=-2 || y>=h || Math.abs(x)>=w || Math.abs(z)>=d?material:0);
    }
    private static Room room(int size,int surface) {return box(size,size,size,surface);}
    private static final Room STONE=room(5,94), HALL=box(12,14,22,58), CAVE=box(12,14,22,ROCK|94);
    private static final Room FIELD=sample((x,y,z)->y<=-2?37:0);
    private static final Room TUNNEL=box(3,3,24,ROCK|94);
    private static Profile profile(Room room) {return Profile.between(room,room,12,false,1);}
    private static final Profile LARGE=profile(STONE);
    private static ByteBuffer silence(int samples) {
        return ByteBuffer.allocateDirect(samples*2).order(ByteOrder.LITTLE_ENDIAN).position(samples*2);
    }
    private static long energy(ByteBuffer b,int begin,int end) {
        long sum=0;
        for (int i=begin*2;i<end*2;i+=2) sum+=(long)b.getShort(i)*b.getShort(i);
        return sum;
    }
    private static long energy(ByteBuffer b,int begin) {return energy(b,begin,b.position()/2);}
    private static ByteBuffer impulse(Profile p,int hz,int samples) {
        var r=new RoomReverb(hz,p);
        r.process(silence(hz/2),p);
        var first=silence(samples);
        first.putShort(0,(short)26000);
        r.process(first,p);
        return first;
    }

    @Test void disabledStrengthAndUnloadedAirAreExactlyDry() {
        assertSame(Profile.DRY,profile(Room.OPEN));
        assertSame(Profile.DRY,Profile.between(STONE,STONE,16,true,0));
        var data=ByteBuffer.allocate(512);
        while (data.hasRemaining()) data.putShort((short)data.position());
        var copy=data.array().clone();
        assertFalse(new RoomReverb(44100,Profile.DRY).process(data,Profile.DRY));
        assertArrayEquals(copy,data.array());
    }

    @Test void clientProbesStopAtUnloadedChunksAndHaveStrictBounds() {
        var count=new AtomicInteger();
        assertSame(Room.OPEN,sample((x,y,z)->{count.incrementAndGet();return -1;}));
        assertEquals(14,count.get());
        count.set(0);
        sample((x,y,z)->{count.incrementAndGet();return 0;});
        assertEquals(8+32*5+24*8,count.get());
        count.set(0);
        measure((x,y,z)->{count.incrementAndGet();return 0;},0,0,0,false);
        assertEquals(8+5*14,count.get());
    }

    @Test void caveSurveyAtTheEmitterReachesTheSameWallsAsTheListener() {
        Surface vault=(x,y,z)->y<0 || y>=14 || Math.abs(x)>=12 || Math.abs(z)>=22?
            ROCK|AcousticMaterial.STONE.code:0;
        Room ear=measure(vault,0,1,-2,true);
        Room source=emitter(vault,0,0,2,1.62,ear.space());
        assertEquals(Space.CAVE,ear.space());
        assertEquals(Space.CAVE,source.space());
        assertEquals(23,source.width());
        assertEquals(43,source.depth());
        assertEquals(14,source.height());
        assertEquals(1,source.enclosure());
        assertEquals(ear.distances().south(),source.distances().north());
    }
    @Test void naturalRoofThicknessAndShapeMatterMoreThanAltitude() {
        assertEquals(Space.FIELD,FIELD.space());
        assertEquals(Space.FOREST,sample((x,y,z)->y==5 || y==4?LEAVES|19:0).space());
        assertEquals(Space.CLIFF,sample((x,y,z)->z==11?ROCK|94:0).space());
        assertEquals(Space.ROOM,STONE.space());
        assertEquals(Space.HALL,HALL.space());
        assertEquals(Space.CAVE,CAVE.space());
        assertEquals(Space.TUNNEL,TUNNEL.space());
        for (int altitude:new int[]{-55,0,180}) {
            Room hall=measure((x,y,z)->y-altitude==14 || y-altitude==-2 ||
                Math.abs(x)==12 || Math.abs(z)==22?ROCK|94:0,0,altitude,0,true);
            assertEquals(Space.HALL,hall.space());
            assertEquals(23,hall.width());
            assertEquals(15,hall.height());
        }
        var mouth=sample((x,y,z)->Math.abs(x)==1 || y==7?94:0);
        assertNotEquals(Space.CAVE,mouth.space());
    }

    @Test void cornersKeepTheirHallWhileSideWallArrivalsMoveCloser() {
        Surface building=(x,y,z)->y==14 || y==-2 || Math.abs(x)==12 || Math.abs(z)==22?58:0;
        for (int x:new int[]{-11,11}) for (int z:new int[]{-21,21}) {
            Room edge=measure(building,x,0,z,true);
            assertEquals(Space.HALL,edge.space());
            assertEquals(.5f,edge.nearest());
            assertTrue(Profile.between(edge,HALL,24,false,1).pattern().a()<profile(HALL).pattern().a());
        }
        Walls a=new Walls(2,8,6,12), b=new Walls(2,8,10,8);
        assertEquals((float)((Math.sqrt(32)-4)*2.915),a.first(b,4),.0001f);
        assertTrue(Float.isInfinite(a.first(Walls.NONE,4)));
    }
    @Test void hallSurvivesSkylightChandelierSmallDoorAndHighWindows() {
        for (int mode=0;mode<4;mode++) {
            int variant=mode;
            Surface building=(x,y,z)-> {
                if (y<=-2) return 58;
                if (y==2 && x==0 && z==0 && variant==1) return 94;
                if (y==12 && !(variant==0 && Math.abs(x)<2 && Math.abs(z)<2)) return 58;
                if (Math.abs(x)==10 || Math.abs(z)==16)
                    return (variant==2 && x==0 && z==16 && y<=1)?0:58;
                return 0;
            };
            Room hall=sample(building);
            assertEquals(Space.HALL,hall.space(),"variant "+mode);
            assertEquals(13,hall.height());
        }
        assertEquals(Space.HALL,box(6,5,9,58).space());
        assertEquals(Space.HALL,box(38,20,40,94).space());
        assertEquals(Space.HALL,box(14,38,18,94).space());
        assertEquals(Space.CLIFF,sample((x,y,z)->Math.abs(x)==9 || Math.abs(z)==13?94:0).space());
        assertEquals(Space.ROOM,box(8,3,12,58).space());
        assertEquals(Space.ROOM,box(4,12,4,94).space());
    }
    @Test void hallHasAnAudibleDiffuseReturnAtCloseRangeWithoutChangingTheAttack() {
        for (float strength:new float[]{.65f,1f}) {
            var hall=Profile.between(HALL,HALL,2,false,strength);
            var signal=impulse(hall,48000,48000);
            assertEquals(26000,signal.getShort(0));
            double ratio=(double)energy(signal,4800,27840)/(26000L*26000);
            assertTrue(ratio>.006*strength*strength,"weak late field: "+ratio);
            assertTrue(ratio<.25*strength*strength,"late field overwhelms attack: "+ratio);
        }
        assertTrue(profile(HALL).pattern().tail()>profile(STONE).pattern().tail());
    }

    @Test void highListenerSeesTheWholeHallBesideUnderAndInFrontOfASuspendedRecord() {
        for (int height:new int[]{9,14,19,31,42}) {
            Surface hall=(x,y,z)->(x==-5 && z==0 && y==height-1) || y==-1 || y==height ||
                Math.abs(x)==22 || Math.abs(z)==16?58:0;
            for (int[] p:new int[][]{{-5,height-1,-2},{-5,height-2,0},{-5,1,0},{0,height-1,0},
                    {-5,height-1,-14},{-21,height-1,-15},{20,height-1,15}}) {
                var r=measure(hall,p[0],p[1],p[2],true);
                assertEquals(Space.HALL,r.space(),r.toString());
                assertEquals(height,r.height(),r.toString());
                assertEquals(31,r.width());
                assertEquals(p[1]+.5f,r.floor());
            }
        }
    }

    @Test void aRoofWithFourIsolatedPostsIsNotAnEnclosedRoom() {
        Surface shade=(x,y,z)->y==-2 || y==5 || Math.abs(x)==7 && Math.abs(z)==7 && y<5 ?58:0;
        for (int i=0;i<=4;i++) {
            var r=measure(shade,i,0,i,true);
            assertTrue(r.space()==Space.FIELD || r.space()==Space.CLIFF,r.toString());
            assertTrue(r.enclosure()<.35f);
        }
        Surface lamp=(x,y,z)->y==-2 || x==0 && z==0 && y==3 ?58:0;
        assertEquals(Space.FIELD,sample(lamp).space());
        assertEquals(0,sample(lamp).enclosure());
    }

    @Test void anEmbeddedRecordSamplesTheAirAtItsExposedFaceWithoutMovingTheSource() {
        Surface hall=(x,y,z)->y==-1 || y==14 || Math.abs(x)==10 || Math.abs(z)==13?58:0;
        for (int deck:new int[]{-1,14}) {
            var scene=new AcousticScene(1);
            var source=new AcousticScene.Source(0,deck,0);
            for (int i=0;i<12;i++) {
                scene.add(source,12);
                scene.update(hall,.5,6.6,3.5,i*50,false,1,true,0);
            }
            assertEquals(Space.HALL,source.room.space(),source.room.toString());
            assertEquals(14,source.room.height());
            assertEquals(19,source.room.width());
            assertEquals(deck,source.y);
            assertEquals(AcousticPaths.Route.DIRECT,source.result.route());
        }
    }
    @Test void unavailableFloorDoesNotProbePastMissingWorldOrFakeAShortCeiling() {
        var reads=new AtomicInteger();
        Surface hall=(x,y,z)->{
            reads.incrementAndGet();
            if (y< -11) fail("continued past missing floor");
            if (y==-11) return -1;
            return y==1 || Math.abs(x)==12 || Math.abs(z)==17?58:0;
        };
        var r=sample(hall);
        assertEquals(Space.HALL,r.space());
        assertTrue(r.height()>=10);
        assertEquals(0,r.ground());
        assertTrue(reads.get()<600);
    }

    @Test void listenerDistanceAndMaterialsChangeTheProfile() {
        var soft=profile(room(5,12));
        var timber=profile(room(5,58));
        assertTrue(LARGE.wet()>timber.wet() && timber.wet()>soft.wet());
        assertTrue(soft.cutoffHz()<LARGE.cutoffHz() && LARGE.decaySec()>soft.decaySec());
        assertTrue(Profile.between(STONE,Room.OPEN,12,false,1).wet()>Profile.between(Room.OPEN,STONE,12,false,1).wet());
        assertTrue(Profile.between(STONE,STONE,1,false,1).wet()<LARGE.wet());
        assertEquals(LARGE.wet()/2,Profile.between(STONE,STONE,12,false,.5f).wet());
        assertTrue(profile(HALL).decaySec()>LARGE.decaySec());
        assertTrue(profile(CAVE).decaySec()>profile(HALL).decaySec());
    }

    @Test void outdoorsKeepsTheDirectSoundAndHasNoRoomTail() {
        var field=impulse(profile(FIELD),48000,48000);
        assertEquals(26000,field.getShort(0));
        assertTrue(energy(field,1)>0);
        assertEquals(0,energy(field,4800));
        var cliff=impulse(profile(sample((x,y,z)->z==12?94:0)),48000,48000);
        assertTrue(energy(cliff,2200,5200)>energy(field,1));
        assertTrue(energy(cliff,1)<energy(impulse(LARGE,48000,48000),1));
    }

    @Test void hallHasDistinctEarlyReflectionsAndASmoothLateDecay() {
        var hall=profile(HALL);
        assertTrue(hall.pattern().a()>=12 && hall.pattern().a()<=28);
        assertTrue(hall.decaySec()>1.85 && hall.decaySec()<2.3);
        int rate=48000;
        var audio=impulse(hall,rate,rate*4);
        assertEquals(0,energy(audio,1,Math.round(hall.pattern().a()*48)));
        assertTrue(energy(audio,48*12,48*60)>1_000_000);
        long a=energy(audio,48*160,48*400),b=energy(audio,48*400,48*640);
        assertTrue(a>b && b>0);
        assertTrue(b>energy(impulse(LARGE,rate,rate),48*400,48*640)*10);
        for (int i=130;i<510;i+=5) assertTrue(energy(audio,i*48,(i+5)*48)>0);
        assertEquals(0,energy(audio,rate*3));
    }

    @Test void tunnelHasAudibleLongitudinalRepeatsAndCaveAnIrregularLateCluster() {
        var tunnel=profile(TUNNEL);
        var echo=impulse(tunnel,48000,48000);
        int ms=(int)tunnel.pattern().c();
        assertTrue(ms>=36 && ms<=87);
        assertTrue(energy(echo,ms*48,(ms+2)*48)>energy(echo,(ms-8)*48,(ms-6)*48)*8);
        var cave=impulse(profile(CAVE),48000,2*48000);
        assertTrue(energy(cave,48000)>energy(impulse(profile(HALL),48000,96000),48000));
        assertTrue(energy(cave,48000)>energy(echo,24000));
    }

    @Test void immersionFiltersTheDirectHighEndWithoutMutingTheBass() {
        var water=Profile.between(HALL,HALL,4,true,1);
        assertEquals(Space.WATER,water.space());
        var out=impulse(water,48000,48000);
        assertTrue(out.getShort(0)<1800);
        float low=0,high=0;
        for (int i=0;i<144;i++) {
            low+=out.getShort(i*2);
            high+=out.getShort(i*2)*(i%2==0?1:-1);
        }
        assertEquals(26000,low,90);
        assertTrue(Math.abs(high)<600);
        assertTrue(energy(out,160)>0);
    }

    @Test void impulseStaysAtItsPositionWithDecayingReflections() {
        for (int hz:new int[]{8000,44100,48000,96000,192000}) {
            var r=new RoomReverb(hz,LARGE);
            var first=silence(hz/4);
            first.putShort(0,(short)26000);
            assertTrue(r.process(first,LARGE));
            assertEquals(26000,first.getShort(0));
            int arrival=Math.round(hz*LARGE.pattern().a()*.001f);
            for (int i=1;i<arrival;i++) assertEquals(0,first.getShort(i*2));
            assertNotEquals(0,first.getShort(arrival*2));
            long a=energy(first,1);
            assertTrue(a>500000,"missing tail at "+hz);
            var second=silence(hz/4);
            r.process(second,LARGE);
            long b=energy(second,0);
            assertTrue(b>0 && b<a);
            for (int i=0;i<8;i++) r.process(silence(hz/4),LARGE);
            var end=silence(hz/4);
            r.process(end,LARGE);
            assertEquals(0,energy(end,0),"feedback must converge");
        }
    }

    @Test void environmentCrossfadeDoesNotStepAtPageBoundaries() {
        var dsp=new RoomReverb(48000,LARGE);
        int previous=0;
        for (var p:new Profile[]{LARGE,profile(HALL),profile(CAVE),profile(TUNNEL),profile(FIELD),
                Profile.between(HALL,HALL,5,true,1),profile(STONE),Profile.DRY}) {
            var page=silence(9600);
            for (int i=0;i<9600;i++) page.putShort(i*2,(short)Math.round(7000*Math.sin(i*2*Math.PI*330/48000)));
            dsp.process(page,p);
            assertTrue(Math.abs(page.getShort(0)-previous)<900,p.space().toString());
            previous=page.getShort(19198);
        }
    }

    private static Profile echo(float amount,float gain,float delay) {
        return new Profile(Space.HALL,amount,.8f,2500,12000,0,.1f,
            new Pattern(delay,9,10,11,12,3,gain,0,0,0,0,0));
    }
    @Test void shorterPagesKeepBothEarlyArrivalsUntilThePreviousFadeCompletes() {
        for (int hz:new int[]{8000,44100,48000,192000}) {
            var a=echo(.4f,.6f,2);
            var b=echo(.4f,-.6f,9);
            var same=echo(1,.24f,2);
            for (int count:new int[]{hz/14,hz/60,hz/300}) {
                for (var other:new Profile[]{b,same}) {
                    var dsp=new RoomReverb(hz,a);
                    var pcm=silence(count);
                    int prev=0;
                    int limit=2+(int)Math.ceil(4800.0/frames(hz,88));
                    // Let a constant input settle, then alternate targets on
                    // every page. Finally stop moving and retain the last one.
                    for (int step=-hz/count-1;step<48+hz/3/count;step++) {
                        Profile target=step<0 || step<48 && step%2!=0?a:other;
                        for (int i=0;i<count;i++) pcm.putShort(i*2,(short)10000);
                        dsp.process(pcm,target);
                        if (step>=0) {
                            assertTrue(Math.abs(pcm.getShort(0)-prev)<=limit,"Page boundary at "+hz+" Hz");
                            if (other==same) for (int i=0;i<count;i++)
                                assertEquals(12400,pcm.getShort(2*i),2,"No boost from rescaling send and taps");
                        }
                        prev=pcm.getShort(count*2-2);
                    }
                    assertEquals(other==same?12400:7600,prev,2);
                }
            }
        }
    }
    @Test void aClosingWallDoesNotWaitForAPendingReflection() {
        int hz=48000,frames=hz/60;
        var a=echo(.4f,.6f,2);
        var b=echo(.4f,-.6f,9);
        var wall=AcousticPathsTest.partition(6,.65f).profile();
        var dsp=new RoomReverb(hz,a);
        var pcm=silence(frames);
        for (int step=-40;step<=20;step++) {
            for (int i=0;i<frames;i++) pcm.putShort(i*2,(short)10000);
            dsp.process(pcm,step< -1?a:step== -1?b:wall);
            int last=pcm.getShort(frames*2-2);
            if (step==0) assertTrue(last<6500,"Wall gain should begin on first page");
            if (step>=15) assertEquals(wall.directGain()*10000,last,2);
        }
    }

    @Test void disablingReleasesHistoryWithoutChangingTheSharedPageOrAnotherVoice() {
        int n=48000/4;
        var left=new RoomReverb(48000,LARGE);
        var right=new RoomReverb(48000,LARGE);
        var input=new byte[n*2];
        new Random(81).nextBytes(input);
        var a=silence(n).clear().put(input);
        var b=silence(n).clear().put(input);
        var original=b.duplicate();
        left.process(a,LARGE);
        assertNotEquals(a.flip(),b.flip());
        assertEquals(ByteBuffer.wrap(input),original.flip());
        right.process(b.position(b.capacity()),LARGE);
        assertEquals(a,b.flip());
        var fading=silence(n);
        left.process(fading,Profile.DRY);
        assertTrue(energy(fading,0)>0);
        assertFalse(left.process(silence(n),Profile.DRY));
        var clean=silence(n);
        assertFalse(left.process(clean,Profile.DRY));
        assertEquals(0,energy(clean,0));
    }

    @Test void fullScaleSignalsDoNotWrapAndPartialBuffersKeepTheirTail() {
        var r=new RoomReverb(44100,LARGE);
        for (int sign:new int[]{1,-1}) {
            var out=silence(44100+40);
            for (int i=0;i<44100;i++) out.putShort(2*i,(short)(sign*32767));
            out.position(44100*2);
            r.process(out,LARGE);
            assertEquals(44100*2,out.position());
            for (int i=0;i<44100;i++) assertTrue(sign*out.getShort(i*2)>0);
            for (int i=44100;i<44140;i++) assertEquals(0,out.getShort(i*2));
        }
    }
}
