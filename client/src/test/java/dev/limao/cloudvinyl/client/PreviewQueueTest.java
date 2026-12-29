package dev.limao.cloudvinyl.client;
import dev.limao.cloudvinyl.music.Music.*;
import dev.limao.cloudvinyl.music.Track;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class PreviewQueueTest {
    private Entry song(long id) {return new Entry(new Track(id,"曲"+id,"作者",125000),"",Access.UNKNOWN);}
    @Test void snapshotIsIndependentOfBrowserAndDeduplicatesSongIds() {
        var q=new PreviewQueue();
        var source=new ArrayList<>(List.of(song(1),song(2),song(1),song(3)));
        q.begin(source,song(2),"播放历史");source.clear();
        assertEquals(List.of(song(1),song(2),song(3)),q.entries());
        assertEquals("播放历史",q.origin());assertEquals(song(2),q.current());
        assertEquals(song(3),q.advance(1));assertNull(q.advance(1));assertEquals(song(3),q.current());
        assertEquals(song(2),q.advance(-1));
    }
    @Test void insertingANextSongMaintainsPositionAndDoesNotDuplicate() {
        var q=new PreviewQueue();
        assertFalse(q.next(song(2)));
        q.begin(List.of(song(1),song(2),song(3)),song(2),"收藏");
        assertTrue(q.next(song(1)));assertEquals(song(2),q.current());
        assertEquals(List.of(song(2),song(1),song(3)),q.entries());
        assertTrue(q.next(song(4)));assertFalse(q.next(song(2)));
        assertEquals(song(4),q.advance(1));assertEquals(song(1),q.advance(1));
        assertTrue(q.remove(2));assertEquals(song(1),q.current());assertFalse(q.remove(1));
        assertEquals(song(4),q.advance(-1));
    }
    @Test void refreshedMetadataAndClearOthersKeepActiveSong() {
        var q=new PreviewQueue();
        q.begin(List.of(song(1),song(2)),song(2),"热歌榜");
        var fresh=new Entry(song(2).track(),"cover",Access.FULL);
        q.update(fresh);q.keepCurrent();
        assertEquals(fresh,q.current());assertEquals(1,q.size());assertEquals(0,q.index());
        assertFalse(q.has(-1));assertFalse(q.has(1));
    }
}
