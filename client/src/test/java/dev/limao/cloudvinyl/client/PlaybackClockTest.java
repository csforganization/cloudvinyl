package dev.limao.cloudvinyl.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PlaybackClockTest {
    private static long ms(long n) { return n*1_000_000L; }

    @Test void aSlowPulseOrLostChannelNeverReplaysTheLastFewSeconds() {
        // A 100-tick pulse took ten seconds while the mixer continued at 1x.
        assertEquals(19_000,PlaybackClock.catchUp(19_000,14_000));
        assertEquals(19_000,PlaybackClock.catchUp(19_000,20_500));
        assertEquals(20_501,PlaybackClock.catchUp(19_000,20_501));
    }

    @Test void fullLegacyPulsesCompareReportedTicksInsteadOfTheLocalPlayhead() {
        assertFalse(PlaybackClock.newRound(9_000,0,14_000,0));
        assertFalse(PlaybackClock.newRound(14_000,0,14_000,0));
        assertTrue(PlaybackClock.newRound(14_000,0,50,0));
        assertTrue(PlaybackClock.newRound(0,0,0,0));
        assertTrue(PlaybackClock.newRound(0,18,50,19));
    }

    @Test void quickReentryKeepsHeardSamplesOnlyForTheSameSlowRound() {
        var exit=new PlaybackClock.Departure(123,18,5800,10_000,17_000,13_500);
        assertEquals(15_500,exit.resume(123,18,165_000,19_000,9100));
        long held=exit.resume(123,18,165_000,16_900,8500);
        assertEquals(13_500,held+(17_000-16_900)); // exit and reentry handled at 17 s
        assertEquals(15_500,exit.resume(123,18,165_000,19_000,14_000)); // only passed the exit mark
        assertEquals(15_700,exit.resume(123,18,165_000,19_000,15_700)); // server caught up
        assertEquals(9100,exit.resume(124,18,165_000,19_000,9100));
        assertEquals(9100,exit.resume(123,19,165_000,19_000,9100));
        assertEquals(9100,exit.resume(123,18,165_000,17_000+RecordPool.GRACE_MS,9100));
    }

    @Test void localMutePrecedesRangeRemovalAndTheDelayMustNotAccumulate() {
        long now=30_000,local=20_000,server=15_000;
        for (int i=0;i<20;i++) {
            var exit=new PlaybackClock.Departure(123,0,server,now,now,local);
            long notice=now+250;
            long back=notice+1250;
            server+=1500;
            local=exit.resume(123,0,165_000,back,server);
            now=back;
            assertEquals(5000,local-server);
        }
        var exit=new PlaybackClock.Departure(123,0,server,now,now,local);
        assertEquals(local+6500,exit.resume(123,0,165_000,now+6500,server+6500));
        assertEquals(server+8000,exit.resume(123,0,165_000,now+8000,server+8000));
    }

    @Test void aShortSoloDiscCanLoopWhileOutsideTheRadius() {
        var exit=new PlaybackClock.Departure(123,0,1200,10_000,11_000,2200);
        assertEquals(0,exit.resume(123,0,3000,11_800,0));
        assertEquals(400,exit.resume(123,0,3000,12_200,400));
        assertEquals(1600,exit.resume(123,0,3000,13_400,1600));
        assertEquals(2600,exit.resume(123,0,3000,11_400,1600));
    }

    @Test void delayedPulsePreservesTimeAlreadyRenderedByTheMixer() {
        var clock=new PlaybackClock();
        long arrival=clock.arrival(ms(1000),ms(3250));
        assertEquals(ms(1000),arrival);
        assertEquals(ms(12250),ms(10000)+clock.at(ms(3250))-arrival);
        assertEquals(ms(3250),clock.arrival(ms(3300),ms(3250)));
    }

    @Test void queuedPulseNeverAddsPausedWallTime() {
        var clock=new PlaybackClock();
        clock.change(true,ms(3000));
        assertEquals(ms(3000),clock.arrival(ms(9000),ms(10000)));
        clock.change(false,ms(11000));
        assertEquals(ms(3000),clock.arrival(ms(9000),ms(11250)));
        assertEquals(ms(3200),clock.arrival(ms(11200),ms(13500)));
        assertEquals(ms(2300),clock.at(ms(13500))-clock.arrival(ms(11200),ms(13500)));
    }

    @Test void integratedServerTimeStopsAcrossLongPausesAndRepeatedEdges() {
        var time=new PlaybackClock();
        assertFalse(time.change(false,ms(100)));
        assertTrue(time.change(true,ms(3000)));
        assertEquals(ms(3000),time.at(ms(23_000)));
        assertFalse(time.change(true,ms(24_000)));
        assertTrue(time.change(false,ms(25_000)));
        assertEquals(ms(3000),time.at(ms(25_000)));
        assertEquals(ms(3550),time.at(ms(25_550)));
        assertTrue(time.change(true,ms(27_000)));
        assertEquals(ms(5000),time.at(ms(28_000)));
        assertTrue(time.change(false,ms(30_000)));
        assertEquals(ms(6200),time.at(ms(31_200)));
    }

    @Test void asyncPreparationDoesNotSeekThroughThePauseMenu() {
        var time=new PlaybackClock();
        var pipe=new AudioPipe(time);
        time.change(true,ms(215));
        assertEquals(215,pipe.requestedMs(false,ms(2600)));
        assertEquals(0,pipe.requestedMs(true,ms(2600)));
        time.change(false,ms(2715));
        assertEquals(300,pipe.requestedMs(false,ms(2800)));
    }

    @Test void multiplayerTimeNeverStopsWhenTheWorldIsStillRunning() {
        var time=new PlaybackClock();
        for (int i=0;i<=150_000;i+=50) {
            assertFalse(time.change(false,ms(i)));
            assertEquals(ms(i),time.at(ms(i)));
        }
    }

    @Test void focusTransitionsCannotResumeAClosedOrPausedNativeStream() {
        var time=new PlaybackClock();
        var pipe=new AudioPipe(time);
        assertFalse(pipe.blocksResume());
        time.change(true,ms(10));
        for (int i=11;i<=9000;i++) assertTrue(pipe.blocksResume());
        time.change(false,ms(9001));
        assertFalse(pipe.blocksResume());
        pipe.close();
        assertTrue(pipe.blocksResume());
        time.change(true,ms(9002));
        time.change(false,ms(9003));
        assertTrue(pipe.blocksResume());
        assertFalse(new AudioPipe().blocksResume());
    }
}
