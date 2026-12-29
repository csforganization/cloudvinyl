package dev.limao.cloudvinyl;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EngraverReadoutTest {
    @Test void progressMatchesEveryRandomDuration() {
        for (int length=100;length<=300;length+=20) {
            var view=new EngraverReadout("Song","Artist",1_000L+length,length);
            for (int i=0;i<=length;i++) {
                assertEquals((length-i+19)/20,view.seconds(1_000L+i));
                assertEquals(i/(float)length,view.progress(1_000L+i),1e-6f);
            }
        }
    }
    @Test void clampedAtBothEndsAndFrozenAtTheSameTick() {
        var view=new EngraverReadout("Song","Artist",1_003,100);
        assertEquals(0f,view.progress(880));
        assertEquals(5,view.seconds(880));
        assertEquals(1,view.seconds(1_002));
        assertEquals(.99f,view.progress(1_002),1e-6f);
        assertEquals(0,view.seconds(1_004));
        assertEquals(1f,view.progress(1_004));
    }
    @Test void noFabricatedPercentForAnOldSaveOrAnIdleDeck() {
        for (int length:new int[]{-1,0,301,Integer.MAX_VALUE}) {
            var view=new EngraverReadout("Song","Artist",1_023,length);
            assertEquals(0,view.jobTicks());
            assertEquals(0f,view.progress(1_000));
            assertEquals(2,view.seconds(1_000));
        }
        assertEquals(0,EngraverReadout.EMPTY.seconds(400));
        assertEquals(0f,EngraverReadout.EMPTY.progress(400));
    }
}
