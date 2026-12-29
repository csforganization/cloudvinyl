package dev.limao.cloudvinyl.client;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TunedAudioTest {
    @Test void queueUsesActualVariablePagesAndOnlyThoseStillOnTheDevice() {
        var pages=new TunedAudio.Pages();
        assertEquals(-1,pages.sample(1,0));
        long first=151_000_000L;
        for (int length:new int[]{12000,8000,3428,6000,3428,445}) {
            pages.add(first,length);
            first+=length;
        }
        int frames=3428+6000+3428+445;
        for (int i=0;i<frames;i++) {
            long sample=first-frames+i;
            assertEquals(sample,pages.sample(4,i));
            assertEquals(i,pages.offset(4,sample));
        }
        assertEquals(first-445,pages.sample(1,0));
        assertEquals(-1,pages.offset(1,first-446));
        assertEquals(-1,pages.offset(5,first-2));
        assertEquals(-1,pages.sample(4,frames));
        assertEquals(-1,pages.sample(0,0));
    }
    @Test void anUnderrunIsNotPartOfTheSongAndTheNextPageResumesTheSameSample() {
        var pages=new TunedAudio.Pages();
        pages.add(100,30);
        pages.add(-1,6000);
        pages.add(130,12000);
        assertEquals(129,pages.sample(3,29));
        assertEquals(-1,pages.sample(3,30));
        assertEquals(-1,pages.sample(3,6029));
        assertEquals(130,pages.sample(3,6030));
        assertEquals(6030,pages.offset(3,130));
        assertEquals(6000,pages.offset(2,130));
        assertEquals(14000,pages.remaining(2,4000));
        assertEquals(12000,pages.remaining(3,6030));
        assertEquals(-1,pages.remaining(4,0));
        assertEquals(-1,pages.offset(3,-1));
    }
    @Test void rateConversionsPreserveTheNearestFrameEvenForLongSongs() {
        for (int rate:new int[]{8000,44100,48000,96000,192000}) {
            long frames=3_600L*rate+rate/3;
            long converted=TunedAudio.convert(frames,rate,192000);
            assertEquals(frames,TunedAudio.convert(converted,192000,rate));
            assertEquals(-1,TunedAudio.convert(-1,rate,44100));
        }
        assertEquals(44100,TunedAudio.convert(48000,48000,44100));
    }
    @Test void groupsNeverMergeDifferentSongsRunsOrUnmarkedLegacyDiscs() {
        var id=new UUID(1,2);
        var group=new TunedAudio.Group(881,4,null);
        assertTrue(group.matches(881,4,null));
        assertFalse(group.matches(881,5,null));
        assertFalse(group.matches(882,4,null));
        assertFalse(group.matches(881,0,null));
        var legacy=new TunedAudio.Group(881,0,id);
        assertTrue(legacy.matches(881,0,new UUID(1,2)));
        assertFalse(legacy.matches(881,0,new UUID(1,3)));
        assertFalse(legacy.matches(881,0,null));
        assertFalse(legacy.matches(881,4,id));
        assertFalse(new TunedAudio.Group(881,0,null).matches(881,0,null));
    }
}
