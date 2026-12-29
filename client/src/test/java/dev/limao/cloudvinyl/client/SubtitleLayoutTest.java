package dev.limao.cloudvinyl.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SubtitleLayoutTest {
    @Test void compactHudClearsBothTitlesAndStatusBars() {
        // Full width 320, the caption covers x=145..319. Its third row
        // used to land at y=185, exactly on top of the held item name.
        int lift=RecordText.lift(232,320,240,3,9);
        assertEquals(47,lift);
        assertTrue(240-35-lift+5<240-68-5);
    }
    @Test void shortWideScreenCaptionsRemainAtTheirOriginalPosition() {
        assertEquals(0,RecordText.lift(563,640,400,4,9));
        assertEquals(0,RecordText.lift(220,320,240,0,9));
        assertEquals(47,RecordText.lift(500,640,400,2,9));
    }
    @Test void denseRowsUseOnlyTheAvailableSpace() {
        assertEquals(6,RecordText.lift(230,320,240,20,9));
        assertEquals(0,RecordText.lift(230,320,240,21,9));
        assertEquals(0,RecordText.lift(200,320,240,20,12));
    }
}
