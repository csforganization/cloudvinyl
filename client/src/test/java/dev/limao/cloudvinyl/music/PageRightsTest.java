package dev.limao.cloudvinyl.music;

import org.junit.jupiter.api.Test;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static dev.limao.cloudvinyl.music.Music.Access.*;
import static org.junit.jupiter.api.Assertions.*;

class PageRightsTest {
    private final AtomicInteger requests=new AtomicInteger();
    private NetEase page(String expected,String json) {
        return new NetEase((uri,seconds)->{
            requests.incrementAndGet();
            assertEquals(expected,uri.getPath());
            return new HttpURLConnection(uri.toURL()) {
                @Override public void connect() {}
                @Override public void disconnect() {}
                @Override public boolean usingProxy() {return false;}
                @Override public InputStream getInputStream() {
                    return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
                }
            };
        });
    }
    @Test void sparseOutOfOrderAndNestedRightsPreserveTitles() {
        var net=page("/api/search/get/web","""
          {"code":200,"result":{"songs":[
            {"id":1,"name":"a","dt":90000,"fee":1},
            {"id":2,"name":"b","dt":90000},
            {"id":3,"name":"c","dt":90000,"privilege":{"id":3,"st":0,"pl":0,"freeTrialPrivilege":{"userConsumable":true}}},
            {"id":4,"name":"d","dt":90000,"privilege":{"id":5,"st":0,"pl":1}},
            {"id":5,"name":"e","dt":90000},
            {"id":6,"name":"f","dt":90000}],
            "privileges":[{"id":5,"st":0,"pl":"bad"},{"id":2,"st":-1,"pl":1},null,{"id":"bad"}]},
            "privileges":[{"id":6,"st":0,"pl":128000}]}
          """);
        var rows=net.search("test");
        assertEquals(List.of(UNKNOWN,NONE,PREVIEW,UNKNOWN,UNKNOWN,FULL),rows.stream().map(Music.Entry::access).toList());
        assertEquals(1,requests.get());
    }
    @Test void playlistMergesGroupsByIdAndSeedsOnlyKnownRightsWithoutFetchingDetails() {
        var net=page("/api/v6/playlist/detail","""
          {"code":200,"playlist":{"tracks":[
            {"id":2,"name":"a","dt":90000,"al":{"picUrl":"pic"}},
            {"id":1,"name":"b","dt":90000},
            {"id":3,"name":"c","dt":90000}],
            "privileges":[{"id":2,"st":0,"pl":128000}]},
            "privileges":[{"id":1,"st":-1,"pl":0}]}
          """);
        var rows=net.playlist(123);
        assertEquals(List.of(FULL,NONE,UNKNOWN),rows.stream().map(Music.Entry::access).toList());
        assertEquals(rows.getFirst(),net.detail(2));
        assertNull(net.cachedDetail(3));
        assertEquals(1,requests.get());
    }
}
