package dev.limao.cloudvinyl.client;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class BeatTrackTest {
    @Test void theDefaultAlternatesSmoothlyAndPlayersMayKeepOnlyTheBounce() {
        var show=new DanceStage.Show(2);
        for(int beat=0;beat<6;beat++) {
            for(int t:new int[]{-80,0,200,420,499}) {
                show.pulse=BeatTrack.pose(1,0,t,1,beat,500);
                show.choreograph(beat*500+t,false,true);
                assertSame(show.creaturePose,show.playerPose);
                assertEquals(t==200?(beat%2==0?44:-44):0,show.yaw,.001);
                if (t!=200) continue;
                assertEquals(show.yaw*.4,show.pose(true,.4f).yaw(),.001);
                show.choreograph(beat*500+t,false,false);
                assertEquals(0,show.playerPose.yaw());
                assertEquals(0,show.pose(true,.4f).yaw());
                assertEquals(show.creaturePose.height(),show.playerPose.height());
                assertNotEquals(0,show.creaturePose.yaw());
            }
        }
    }
    @Test void theClientCanFollowOrOverrideEitherServerDefault() {
        var mode=Preferences.Motion.FOLLOW;
        for(boolean server:new boolean[]{true,false}) {
            assertEquals(server,mode.spins(server));
            assertFalse(mode.next().spins(server));
            assertTrue(mode.next().next().spins(server));
            assertEquals(mode,mode.next().next().next());
        }
    }
    @Test void playerAndMobStayInPhaseEvenAtTheEdgeOfTheDanceFloor() {
        var show=new DanceStage.Show(3);
        for(int ms=0;ms<6000;ms+=16) {
            show.pulse=BeatTrack.pose(1,0,ms%500,1,ms/500,500);
            show.choreograph(ms,true,true);
            assertSame(show.playerPose,show.creaturePose);
            assertEquals(show.yaw,show.pose(true,.3f).yaw());
            assertEquals(show.yaw,show.pose(false,.5f).yaw());
        }
        show.choreograph(6000,true,false);
        assertTrue(show.playerPose==null || show.playerPose.yaw()==0);
        assertNotEquals(0,show.creaturePose.yaw());
        show.pulse=BeatTrack.Pulse.STILL;
        show.choreograph(6001,false,true);
        assertNull(show.playerPose);
        assertNull(show.creaturePose);
    }
    /** Original test impulses only. No file, encoder, network or audio device. */
    private static void feed(BeatTrack track,int rate,int ms,double hz,double volume) {
        int n=(ms+10)*rate/1000-ms*rate/1000;
        byte[] page=new byte[2*n];
        for(int i=0;i<n;i++) {
            int value=(int)(32760*volume*Math.sin((ms*.001+i/(double)rate)*Math.PI*2*hz));
            page[i*2]=(byte)value;
            page[i*2+1]=(byte)(value>>8);
        }
        track.push(ms,rate,page,0,n,null,0);
    }
    @Test void impulsesLineUpAtEveryRateAndDoNotCreateFreeRunningBeats() {
        for(int hz:new int[]{8000,12000,22050,44100,48000,96000,192000}) {
            BeatTrack track=new BeatTrack();
            var attacks=new ArrayList<Integer>();
            boolean above=false;
            for(int i=0;i<4200;i+=10) {
                int age=(i+300)%500;
                boolean kick=i<3000 && age<130;
                feed(track,hz,i,kick?65:3000,kick?.82*Math.exp(-age*.022):.007);
                if (i<90) continue;
                int pos=i-90;
                var pulse=track.sample(pos);
                boolean active=pulse.flash()>.67;
                if (active && !above) attacks.add(pos);
                above=active;
                if(i>=3800) assertEquals(0,pulse.squash());
            }
            assertEquals(6,attacks.size(),hz+" Hz "+attacks);
            for(int i=0;i<6;i++) assertEquals(200+500*i,attacks.get(i),20);
        }
    }
    @Test void catchesChangeOfTempoAndRejectsShortDoubleHits() {
        BeatTrack track=new BeatTrack();
        var hits=List.of(20,520,1020,1520,2020,2420,2820,3220,3620,4020,4420);
        int attacks=0;
        boolean old=false;
        for(int ms=0;ms<4800;ms+=10) {
            boolean on=hits.contains(ms) || hits.contains(ms-10) || hits.contains(ms-100);
            feed(track,48000,ms,70,on?.67:0);
            if(ms<90) continue;
            var p=track.sample(ms-90);
            if (p.flash()>.5 && !old) attacks++;
            old=p.flash()>.5;
        }
        assertEquals(hits.size(),attacks);
        assertEquals(400,track.sample(4690).period(),23);
    }
    @Test void silenceAndSeekingDoNotReplayOldPulses() {
        BeatTrack track=new BeatTrack();
        for(int i=0;i<500;i+=10) feed(track,44100,i,70,i==310?.8:0);
        assertTrue(track.sample(350).squash()>.9);
        assertTrue(track.next(9000)>=8500);
        for(long i=track.next(9000);i<9300;i+=10) feed(track,44100,(int)i,90,0);
        assertEquals(0,track.sample(9050).squash());
        assertEquals(0,track.next(0));
        assertEquals(0,track.sample(0).flash());
    }
    @Test void hitHasFirmCompressionReboundAndSettling() {
        assertEquals(0,BeatTrack.pose(1,0,-100,1,0,500).squash());
        assertEquals(1,BeatTrack.pose(1,0,42,1,0,500).squash());
        assertTrue(BeatTrack.pose(1,0,218,1,0,500).squash()<-.17);
        assertEquals(0,BeatTrack.pose(1,0,465,1,0,500).squash());
        assertEquals(1,BeatTrack.pose(1,0,0,1,1,500).squash());
        assertEquals(1,BeatTrack.pose(1,0,0,1,1,500).flash());
        assertTrue(BeatTrack.pose(1,0,0,1,1,500).turn()>BeatTrack.pose(1,0,175,1,2,500).turn());
    }
    @Test void creaturesOnlyTurnForwardAcrossBeatsPausesAndQuietSections() {
        for (int tick:new int[]{6,16,33,50}) {
            var spin=new BeatTrack.Spin();
            float before=0;
            int wraps=0;
            for (int ms=0;ms<=7000;ms+=tick) {
                var pulse=ms<5000?BeatTrack.pose(1,0,ms%500,1,ms/500,500):BeatTrack.Pulse.STILL;
                float yaw=spin.advance(ms,pulse);
                assertEquals(yaw,spin.advance(ms,pulse));
                if (yaw<before) wraps++;
                double delta=(yaw-before+360)%360;
                assertTrue(delta<=tick*.4+.001,"reversed at "+ms+" ms");
                before=yaw;
            }
            assertTrue(wraps>=2 && wraps<=3);
            assertEquals(0,before,1e-6);
        }
    }
    @Test void offbeatAccentsDoNotSpendTheNextDownbeatOrInventPulsesInABreak() {
        BeatTrack track=new BeatTrack();
        var attacks=new ArrayList<Integer>();
        boolean low=false;
        for (int ms=0;ms<12500;ms+=10) {
            int age=ms%600;
            boolean drum=age<90 && (ms<4800 || ms>=7800);
            double amp=drum?(ms<4800?.83:.45)*Math.exp(-age*.024):
                age>=300 && age<390?.14*Math.exp((300-age)*.018):0;
            feed(track,44100,ms,drum?70:90,amp);
            if (ms<BeatTrack.LOOK_AHEAD) continue;
            int t=ms-BeatTrack.LOOK_AHEAD;
            boolean pulse=track.sample(t).squash()>.97;
            if (pulse && !low) attacks.add(t);
            low=pulse;
        }
        assertEquals(16,attacks.size(),attacks.toString());
        for(int n:attacks) assertTrue(Math.abs(n-Math.round(n/600f)*600)<=15,"misaligned "+n);
    }
    @Test void splitAcrossPagesYieldsIdenticalEnvelope() {
        var random=new java.util.Random(883);
        for (int rate:new int[]{8000,22050,24000,44100,48000,88200,96000,192000}) {
            var a=new BeatTrack();var b=new BeatTrack();
            for (int ms=0;ms<1280;ms+=10) {
                int n=(ms+10)*rate/1000-ms*rate/1000;
                int split=switch (ms) {
                    case 0->0;
                    case 10->1;
                    case 20->n-1;
                    case 30->n;
                    default->random.nextInt(n);
                };
                byte[] pcm=new byte[2*n],head=new byte[32+2*split],tail=new byte[2*(n-split)];
                random.nextBytes(pcm);
                System.arraycopy(pcm,0,head,32,2*split);
                System.arraycopy(pcm,2*split,tail,0,tail.length);
                a.push(ms,rate,pcm,0,n,null,0);
                b.push(ms,rate,head,16,split,tail,n-split);
                assertEquals(a.sample(ms),b.sample(ms));
            }
        }
    }
}
