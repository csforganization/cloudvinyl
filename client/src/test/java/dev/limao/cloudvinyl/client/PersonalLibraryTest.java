package dev.limao.cloudvinyl.client;

import com.google.gson.JsonParser;
import dev.limao.cloudvinyl.music.Track;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static dev.limao.cloudvinyl.client.PersonalLibrary.Source.*;
import static org.junit.jupiter.api.Assertions.*;

class PersonalLibraryTest {
    @TempDir Path root;
    private final UUID account=UUID.randomUUID();
    private PersonalLibrary open() {return new PersonalLibrary(root,account);}
    private Track song(long id) {return new Track(id,"青色电台 "+id,"甲 / 乙",125000);}
    private Path file() {return root.resolve(account+".json");}

    @Test void favoritesPersistInNewestFirstOrderAndStayOnThisProfile() throws Exception {
        var lib=open();
        assertFalse(Files.exists(file()));
        assertTrue(lib.toggle(song(1)));assertTrue(lib.toggle(song(2)));
        assertTrue(lib.toggle(song(3)));assertFalse(lib.toggle(song(2)));
        lib.flush();
        assertEquals(List.of(song(3),song(1)),open().favorites());
        assertEquals(0,new PersonalLibrary(root,UUID.randomUUID()).favoriteCount());
        try (var files=Files.list(root)) {assertEquals(List.of(file()),files.toList());}
    }
    @Test void historyIsDistinctAndBoundedAndReloadable() {
        var lib=open();
        for (int i=1;i<=210;i++) lib.heard(song(i),JUKEBOX,100000+i);
        assertEquals(200,lib.historyCount());assertNull(lib.visit(10));
        lib.heard(song(15),PREVIEW,120000);
        assertEquals(200,lib.historyCount());assertEquals(song(15),lib.recent().getFirst());
        lib.flush();assertEquals(lib.recent(),open().recent());
        assertEquals(PREVIEW,open().visit(15).source());
    }
    @Test void duplicateWorldSourcesDoNotTouchDiskOrReorderTheList() {
        var lib=open();
        lib.heard(song(1),JUKEBOX,1000);
        lib.heard(song(2),JUKEBOX,1200);
        long revision=lib.revision();
        for (int i=0;i<40;i++) lib.heard(song(1),JUKEBOX,1350+i*25);
        assertEquals(revision,lib.revision());assertEquals(1000,lib.visit(1).playedAt());
        assertEquals(List.of(song(2),song(1)),lib.recent());
        lib.heard(song(1),JUKEBOX,20000);
        assertEquals(List.of(song(1),song(2)),lib.recent());
    }
    @Test void removingAndClearingHistoryNeverChangesFavorites() {
        var lib=open();
        lib.toggle(song(4));lib.heard(song(4),PREVIEW,90);lib.heard(song(5),JUKEBOX,100);
        lib.forget(5);lib.flush();assertEquals(List.of(song(4)),open().recent());
        lib.clearHistory();lib.flush();
        var again=open();assertTrue(again.liked(4));assertEquals(0,again.historyCount());
    }
    @Test void storesOnlyNecessaryMetadata() throws Exception {
        var lib=open();lib.toggle(song(1));lib.heard(song(2),JUKEBOX,9876);lib.flush();
        var json=JsonParser.parseString(Files.readString(file())).getAsJsonObject();
        assertEquals(Set.of("version","favorites","history"),json.keySet());
        var visit=json.getAsJsonArray("history").get(0).getAsJsonObject();
        assertEquals(Set.of("track","source","playedAt"),visit.keySet());
        var fields=Set.of("id","title","artist","durationMs");
        assertEquals(fields,visit.getAsJsonObject("track").keySet());
        assertEquals(fields,json.getAsJsonArray("favorites").get(0).getAsJsonObject().keySet());
    }
    @Test void corruptedFileIsBackedUpBeforeAutosaving() throws Exception {
        String bad="{\"version\":1,\"history\":[";
        Files.writeString(file(),bad);
        var lib=open();assertTrue(lib.warning().contains("备份"));
        lib.toggle(song(2));lib.flush();
        try (var files=Files.list(root)) {
            assertEquals(bad,Files.readString(files.filter(p->p.getFileName().toString().contains(".broken-")).findFirst().orElseThrow()));
        }
        assertTrue(open().liked(2));
    }
    @Test void futureSchemaIsNeverOverwritten() throws Exception {
        String future="{\"version\":2,\"extra\":123}";
        Files.writeString(file(),future);
        var lib=open();assertTrue(lib.warning().contains("内存"));
        lib.toggle(song(2));lib.flush();
        assertEquals(future,Files.readString(file()));
    }
}
