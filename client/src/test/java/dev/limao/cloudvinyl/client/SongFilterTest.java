package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.music.Music.*;
import dev.limao.cloudvinyl.music.Track;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SongFilterTest {
    private static Entry row(long id,Access rights) {
        return new Entry(new Track(id,"曲目"+id,"歌手",120000),"",rights);
    }
    private static final List<Entry> ROWS=List.of(row(1,Access.NONE),row(2,Access.PREVIEW),
        row(3,Access.UNKNOWN),row(4,Access.FULL));
    static class Cache implements Source {
        Entry hit;
        int reads;
        public Entry cachedDetail(long id) {reads++;assertEquals(3,id);return hit;}
        public Entry detail(long id) {throw new AssertionError("detail request");}
        public List<Entry> search(String q) {throw new AssertionError("search request");}
        public List<Entry> playlist(long id) {throw new AssertionError("chart request");}
        public List<Playlist> featured() {throw new AssertionError("playlist request");}
        public Stream open(long id,boolean preview) {throw new AssertionError("stream request");}
    }
    @Test void disabledDoesNotEvenInspectTheCache() {
        var cache=new Cache();
        assertSame(ROWS,SongFilter.OFF.apply(ROWS,false,cache));
        assertEquals(0,cache.reads);
    }
    @Test void trialsCanBePreviewedButCannotBeBurned() {
        var cache=new Cache();
        assertEquals(ROWS.subList(1,4),SongFilter.PREVIEW.apply(ROWS,true,cache));
        assertEquals(ROWS.subList(2,4),SongFilter.RECORD.apply(ROWS,true,cache));
        assertEquals(List.of(ROWS.get(1),ROWS.get(3)),SongFilter.PREVIEW.apply(ROWS,false,cache));
        assertEquals(List.of(ROWS.get(3)),SongFilter.RECORD.apply(ROWS,false,cache));
        assertEquals(4,cache.reads);
    }
    @Test void cachedRightsOnlyAffectTheMatchingRowAndNeverReplaceTheOriginalPage() {
        var cache=new Cache();
        cache.hit=new Entry(new Track(3,"旧歌名","旧歌手",210000),"picture",Access.FULL);
        var result=SongFilter.RECORD.apply(ROWS,false,cache);
        assertEquals(List.of(new Entry(ROWS.get(2).track(),"picture",Access.FULL),ROWS.get(3)),result);
        cache.hit=row(3,Access.NONE);
        assertEquals(List.of(ROWS.get(3)),SongFilter.RECORD.apply(ROWS,true,cache));
        cache.hit=row(1,Access.FULL);
        assertEquals(List.of(ROWS.get(3)),SongFilter.RECORD.apply(ROWS,false,cache));
        assertEquals(Access.UNKNOWN,ROWS.get(2).access());
        assertEquals(4,SongFilter.OFF.apply(ROWS,true,cache).size());
    }
}
