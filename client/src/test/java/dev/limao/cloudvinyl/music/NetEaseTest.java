package dev.limao.cloudvinyl.music;

import com.google.gson.*;
import com.mojang.serialization.JsonOps;
import dev.limao.cloudvinyl.music.Music.*;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class NetEaseTest {
    private static JsonObject json(String data) { return JsonParser.parseString(data).getAsJsonObject(); }
    private static final Track SONG = new Track(345, "样本", "测试者", 165000);
    private static final Entry FULL = new Entry(SONG, "", Access.FULL);
    private static final Entry SAMPLE = new Entry(SONG, "", Access.PREVIEW);
    private static final String GRANT = """
        {"id":345,"code":200,"type":"mp3","url":"http://test.music.126.net/demo","freeTrialInfo":null}
        """;

    @Test void songIdsAndShares() {
        for (String request : List.of(" 345 ", "https://music.163.com/#/song?id=345&userid=2",
            "分享链接 https://y.music.163.com/m/song?app_version=1&id=345&uct2=0 来自网易云音乐",
            "music.163.com/song/345/")) {
            var parsed=NetEase.parse(request);
            assertEquals(345,parsed.id(),request);
            assertFalse(parsed.playlist());
        }
        assertEquals("茶馆",NetEase.parse(" 茶馆 ").text());
        assertThrows(IllegalArgumentException.class,()->NetEase.parse("0"));
        assertThrows(IllegalArgumentException.class,()->NetEase.parse("88888888888888888888"));
        assertEquals(0,NetEase.parse("https://notmusic.163.com/song?id=55").id());
    }
    @Test void playlistAndRankingShares() {
        assertEquals(new NetEase.Query(true,28,""), NetEase.parse("https://music.163.com/playlist?id=28"));
        assertEquals(new NetEase.Query(true,29,""), NetEase.parse("https://music.163.com/#/discover/toplist?id=29"));
        assertEquals(new NetEase.Query(true,30,""), NetEase.parse("http://y.music.163.com/m/playlist/30/"));
    }
    @Test void onlyProviderMediaHosts() {
        assertEquals("https://p1.music.126.net/a",NetEase.cdn("http://p1.music.126.net/a").toString());
        for (String invalid:List.of("file:///tmp/example", "https://media.example/a","https://p1.music.126.net:90/abc",
            "https://foo@p1.music.126.net/abc","https://p1.music.126.net.example.org/abc","//p1.music.126.net/abc"))
            assertThrows(IllegalArgumentException.class,()->NetEase.cdn(invalid));
    }
    @Test void oldAndNewMetadata() {
        var legacy=NetEase.read(json("{id:345,name:'样本',artists:[{name:'测试者'}],duration:165000,album:null}"),null);
        assertEquals(SONG,legacy.track());
        assertEquals(Access.UNKNOWN,legacy.access());
        var row=json("{id:345,name:'样本',ar:[{name:'测试者'}],dt:165000,al:{picUrl:'cover'}}");
        var modern=NetEase.read(row,json("{id:345,st:0,pl:128000}"));
        assertEquals(SONG,modern.track());
        assertEquals("cover",modern.cover());
        assertEquals(Access.FULL,modern.access());
        assertEquals(Access.UNKNOWN,NetEase.read(row,json("{id:346,st:0,pl:128000}")).access());
        assertEquals(Access.PREVIEW,NetEase.read(row,json("{id:345,st:0,pl:0,freeTrialPrivilege:{userConsumable:true}}")).access());
        assertEquals(Access.NONE,NetEase.read(row,json("{id:345,st:-200,pl:128000,freeTrialPrivilege:{userConsumable:true}}")).access());
        assertEquals(Access.NONE,NetEase.read(row,json("{id:345,st:0}")).access());
    }
    @Test void completeGrantRequiredForWorldPlayback() {
        var payload=json(GRANT);
        assertEquals(SONG.durationMs(),NetEase.validateGrant(FULL,false,payload).lengthMs());
        for (var field:List.of("id","url","type","code")) {
            var missing=payload.deepCopy(); missing.remove(field);
            assertThrows(IllegalStateException.class,()->NetEase.validateGrant(FULL,false,missing));
        }
        for(var access:List.of(Access.PREVIEW,Access.NONE,Access.UNKNOWN)) {
            var denied=new Entry(SONG,"",access);
            assertThrows(IllegalStateException.class,()->NetEase.validateGrant(denied,false,payload));
            assertThrows(IllegalStateException.class,()->NetEase.validateGrant(denied,true,payload));
        }
        payload.addProperty("id",346);
        assertThrows(IllegalStateException.class,()->NetEase.validateGrant(FULL,true,payload));
    }
    @Test void transientProviderCodesAreDifferentFromAnExplicitRefusal() {
        var entry=json(GRANT);
        entry.remove("url");
        for (int code:List.of(408,429,502,503)) {
            entry.addProperty("code",code);
            var retry=assertThrows(IllegalStateException.class,()->NetEase.validateGrant(FULL,false,entry));
            assertFalse(retry instanceof NetEase.Denied);
            assertTrue(Music.error(retry).contains(Integer.toString(code)));
        }
        entry.addProperty("code",403);
        assertThrows(NetEase.Denied.class,()->NetEase.validateGrant(FULL,false,entry));
        assertThrows(NetEase.Denied.class,()->NetEase.validateGrant(SAMPLE,false,json(GRANT)));
    }
    @Test void clipCanOnlyBePreviewedAndIsBounded() {
        var payload=json(GRANT);
        payload.add("freeTrialInfo",json("{start:10,end:40}"));
        assertEquals(30000,NetEase.validateGrant(SAMPLE,true,payload).lengthMs());
        assertThrows(IllegalStateException.class,()->NetEase.validateGrant(FULL,false,payload));
        for (var trial:List.of("false","{start:10,end:4}","{start:0,end:300}","{start:-1,end:2}","{}")) {
            payload.add("freeTrialInfo",JsonParser.parseString(trial));
            assertThrows(IllegalStateException.class,()->NetEase.validateGrant(SAMPLE,true,payload));
        }
    }
    @Test void durableMetadataBoundaries() {
        var t=new Track(8," \n§山\t ",null,5001);
        assertEquals("山",t.title()); assertEquals("—",t.artist()); assertEquals(101,t.ticks());
        assertEquals("02:45",Track.time(165000));
        assertEquals(158+1, Track.clean("a".repeat(158)+"🎧x").length());
        assertThrows(IllegalArgumentException.class,()->new Track(0,"a","b",50));
        assertThrows(IllegalArgumentException.class,()->new Track(1,"a","b",Track.MAX_MS+1));
        var encoded=Track.CODEC.encodeStart(JsonOps.INSTANCE,t).getOrThrow();
        assertEquals(t,Track.CODEC.parse(JsonOps.INSTANCE,encoded).getOrThrow());
        encoded.getAsJsonObject().addProperty("id",-3);
        assertTrue(Track.CODEC.parse(JsonOps.INSTANCE,encoded).isError());
        assertNotEquals(t.color(),new Track(9,"山",null,5001).color());
    }
    @Test void workerFailuresAreReadable() {
        var task=Music.async(()->{throw new IllegalStateException("曲目不存在");});
        assertEquals("曲目不存在",Music.error(assertThrows(CompletionException.class,task::join)));
        assertTrue(Music.error(new TimeoutException()).contains("超时"));
    }
}
