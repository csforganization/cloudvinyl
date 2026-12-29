package dev.limao.cloudvinyl.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PlaybackClockTest {
    private static long ms(long n) { return n*1_000_000L; }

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
