package dev.limao.cloudvinyl.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PlaybackQueueTest {
    private static final long MS=1_000_000;
    @Test void disablingTheEffectProtectsPreviouslyQueuedShortPages() {
        var q=new PlaybackQueue();
        q.written(14,0);
        assertTrue(q.fast(false,100*MS));
        assertTrue(q.due(true,100*MS,0));
        q.written(4,100*MS);
        assertTrue(q.fast(false,400*MS));
        assertFalse(q.fast(false,800*MS));
        assertEquals(4,q.pages(false,false,900*MS));
        assertEquals(6,q.pages(false,true,900*MS));
    }
    @Test void lagAddsHeadroomAndRecoveryReturnsToLowLatency() {
        var q=new PlaybackQueue();
        assertEquals(14,q.pages(true,true,0));
        q.written(14,0);
        assertFalse(q.due(true,25*MS,0));
        assertTrue(q.due(true,166*MS,0));
        assertEquals(8,q.pages(true,true,166*MS));
        q.written(8,166*MS);
        assertFalse(q.due(true,185*MS,166*MS));
        assertEquals(14,q.pages(true,true,2000*MS));
    }
    @Test void freshGameTickDoesNotHideAnOverdueAudioWrite() {
        var q=new PlaybackQueue();
        q.written(14,0);
        assertTrue(q.due(true,135*MS,134*MS));
        assertFalse(q.due(false,135*MS,134*MS));
        assertTrue(q.due(false,220*MS,0));
    }
}
