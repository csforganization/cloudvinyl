package dev.limao.cloudvinyl.music;

import org.junit.jupiter.api.Test;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** A scripted connection, never opens a socket. No recordings or external media. */
class TransportTest {
    private static final String SONG = """
        {"code":200,"songs":[{"id":42,"name":"Fixture","ar":[{"name":"Test"}],"dt":112000}],
        "privileges":[{"id":42,"st":0,"pl":128000}]}
        """;
    private static final String GRANT = """
        {"code":200,"data":[{"id":42,"code":200,"type":"mp3","url":"https://fixture.music.126.net/signal","freeTrialInfo":null}]}
        """;
    private static final class Response extends HttpURLConnection {
        private final byte[] payload;
        boolean closed;
        String range;
        int status=200;
        long size;
        Response(URI uri,String text) throws IOException {
            super(uri.toURL());
            payload=text.getBytes(StandardCharsets.UTF_8);
            size=payload.length;
        }
        @Override public void connect() {}
        @Override public int getResponseCode() { return status; }
        @Override public InputStream getInputStream() {return new ByteArrayInputStream(payload);}
        @Override public long getContentLengthLong() {return size;}
        @Override public String getHeaderField(String key) {return "Content-Range".equals(key)?range:null;}
        @Override public void disconnect() {closed=true;}
        @Override public boolean usingProxy() {return false;}
    }
    private static final class Network implements NetEase.Transport {
        String detail=SONG,grant=GRANT;
        final List<Integer> rates=new ArrayList<>();
        final Map<Integer,String> replies=new HashMap<>();
        int status=200;
        long size=6;
        String range;
        final List<Response> calls=new ArrayList<>();
        @Override public HttpURLConnection connect(URI uri,int timeout) throws IOException {
            assertEquals("https",uri.getScheme());
            assertTrue(timeout>0 && timeout<20000);
            Response c;
            if ("music.163.com".equals(uri.getHost())) {
                String path=uri.getPath();
                if (path.equals("/api/v3/song/detail")) {
                    assertTrue(uri.getQuery().contains("42"));
                    c=new Response(uri,detail);
                } else {
                    assertEquals("/api/song/enhance/player/url",path);
                    assertTrue(uri.getQuery().matches("ids=\\[42\\]&br=[0-9]+"));
                    int rate=Integer.parseInt(uri.getQuery().split("br=")[1]);
                    rates.add(rate);
                    c=new Response(uri,replies.getOrDefault(rate,grant));
                }
            } else {
                assertEquals("fixture.music.126.net",uri.getHost());
                assertEquals("/signal",uri.getPath());
                c=new Response(uri,"SIGNAL");
                c.status=status;
                c.size=size;
                c.range=range;
            }
            calls.add(c);
            return c;
        }
        void closed(int count) {
            assertEquals(count,calls.size());
            assertTrue(calls.stream().allMatch(r->r.closed));
        }
    }
    private static String quality(String type,String codec,int bitrate) {
        return GRANT.replace("\"mp3\"","\""+type+"\",\"encodeType\":\""+codec+"\",\"br\":"+bitrate);
    }
    private static Network multi() {
        var n=new Network();
        n.detail=SONG.replace("128000","320000,\"maxbr\":999000,\"maxBrLevel\":\"hires\"")
            .replace("112000","112000,\"l\":{\"br\":128002},\"h\":{\"br\":320001},\"sq\":{\"br\":800143}");
        n.replies.put(64000,quality("m4a","aac",64039));
        n.replies.put(320000,quality("mp3","mp3",320001));
        return n;
    }
    @Test void twoVersionsUseAvailableExtremesAndNeverAssumeVipRights() {
        var n=multi();
        var net=new NetEase(n);
        var plan=net.plan(42,false);
        assertEquals(List.of(64000,128000,320000),net.cachedDetail(42).rates());
        assertEquals(64039,plan.select(false).encoding().bitrate());
        assertEquals(PlaybackPlan.Codec.M4A,plan.select(false).encoding().codec());
        assertEquals(320001,plan.select(true).encoding().bitrate());
        assertEquals(List.of(64000,320000),n.rates);
        n.closed(3);
    }
    @Test void actualFileDeduplicatesBothVersionsAndPreviewStaysIndependent() {
        var n=multi();
        n.replies.replaceAll((k,v)->quality("mp3","mp3",128000));
        var provider=new NetEase(n);
        var plan=provider.plan(42,false);
        assertSame(plan.select(true),plan.select(false));
        assertNotSame(plan.select(false),provider.plan(42,true).select(false));
        assertEquals(List.of(320000,64000,128000),n.rates);
        n.closed(4);
    }
    @Test void incompatibleGrantSkipsMediaAndSharesNextCompatibleTier() throws Exception {
        var n=multi();
        n.replies.put(64000,quality("m4a","alac",63888));
        n.replies.put(320000,quality("unknown","opus",320000));
        var plan=new NetEase(n).plan(42,false);
        var low=plan.select(false);
        assertSame(low,plan.select(true));
        assertEquals(List.of(64000,128000,320000),n.rates);
        n.closed(4);
        try (var data=low.reader().at(0).data()) { assertEquals(6,data.readAllBytes().length); }
        n.closed(5);
    }
    @Test void noCompatibleFormatsTerminatesOnceAndDeniedGrantStopsImmediately() {
        var n=multi();
        n.replies.clear();
        n.grant=quality("ncm","unknown",128000);
        var plan=new NetEase(n).plan(42,false);
        assertThrows(PlaybackPlan.Incompatible.class,()->plan.select(false));
        assertThrows(PlaybackPlan.Incompatible.class,()->plan.select(true));
        assertEquals(List.of(64000,128000,320000),n.rates);
        n.closed(4);
        for (String bad:List.of(n.grant.replace("200,\"type","403,\"type"),n.grant.replace("null","{\"start\":0,\"end\":30}"))) {
            var refused=multi();
            refused.replies.put(320000,bad);
            var denied=new NetEase(refused).plan(42,false);
            var err=assertThrows(IllegalStateException.class,()->denied.select(true));
            assertFalse(err instanceof PlaybackPlan.Incompatible);
            assertEquals(List.of(320000),refused.rates);
            refused.closed(2);
        }
    }
    @Test void resumedRangePinsTheOriginalQualityAndRejectsChangedFiles() throws Exception {
        var n=multi();
        var grant=new NetEase(n).plan(42,false).select(true);
        try (var input=grant.reader().at(0).data()) { assertEquals(6,input.readAllBytes().length); }
        try (var input=grant.reader().at(3).data()) { assertEquals(3,input.readAllBytes().length); }
        assertEquals("bytes=3-",n.calls.getLast().getRequestProperty("Range"));
        n.replies.put(320000,quality("mp3","mp3",128000));
        assertThrows(Music.PlaybackError.class,()->grant.reader().at(2));
        assertEquals(List.of(320000,320000,320000),n.rates);
        n.closed(6);
    }
    @Test void allowedLosslessAndOneTierUseTheExactPermissionCeiling() {
        var n=multi();
        n.detail=n.detail.replace("320000","999000");
        n.replies.put(999000,quality("FLAC","flac",843288));
        assertEquals(PlaybackPlan.Codec.FLAC,new NetEase(n).plan(42,false).select(true).encoding().codec());
        assertEquals(List.of(999000),n.rates);
        var one=new Network();
        one.detail=SONG.replace("128000","64000");
        var plan=new NetEase(one).plan(42,false);
        assertSame(plan.select(true),plan.select(false));
        assertEquals(List.of(64000),one.rates);
    }
    @Test void metadataOnlyPathStopsBeforeAnyGrantOrAudio() {
        var net=new Network();
        var song=new NetEase(net).detail(42);
        assertEquals(42,song.track().id());
        assertEquals(Music.Access.FULL,song.access());
        net.closed(1);
    }
    @Test void grantFetchedPerPlaybackAndClosedInOrder() throws Exception {
        var net=new Network();
        var source=new NetEase(net);
        for (int i=1;i<=2;i++) {
            var stream=source.open(42,false);
            assertEquals(112000,stream.lengthMs());
            assertEquals(6,stream.bytes());
            assertFalse(net.calls.getLast().closed);
            try (var input=stream.data()) {
                assertEquals("SIGNAL",new String(input.readAllBytes(),StandardCharsets.UTF_8));
            }
            // Only the public detail may be reused. Independent plays each need a new grant.
            net.closed(1+i*2);
            assertEquals(i,net.calls.stream().filter(c->c.getURL().getPath().equals("/api/song/enhance/player/url")).count());
        }
    }
    @Test void deniedMetadataOrGrantNeverReachesMediaEndpoint() {
        var denied=new Network();
        denied.detail=SONG.replace("128000","0");
        assertThrows(IllegalStateException.class,()->new NetEase(denied).open(42,false));
        denied.closed(1);
        var invalid=new Network();
        invalid.grant=GRANT.replace("200,\"type\"","403,\"type\"");
        assertThrows(IllegalStateException.class,()->new NetEase(invalid).open(42,false));
        invalid.closed(2);
        var wrong=new Network();
        wrong.grant=GRANT.replace("fixture.music.126.net","other.example");
        assertThrows(IllegalArgumentException.class,()->new NetEase(wrong).open(42,false));
        wrong.closed(2);
    }
    @Test void noRedirectOrExcessiveSizeAndAlwaysCloses() {
        for (long size:List.of(0L,300000001L,-2L)) {
            var net=new Network();
            if (size==-2) net.status=302; else net.size=size;
            assertThrows(IOException.class,()->new NetEase(net).open(42,false));
            net.closed(3);
        }
    }
    @Test void reportsPermissionExpiryAndHttpFailuresWithoutEndpointDetails() {
        Map<Integer,String> statuses=Map.of(
            401,"音源授权失效，请重试",403,"音源授权失效，请重试",
            404,"音源已失效，请换一首歌",410,"音源已失效，请换一首歌",
            503,"音源暂不可用，请重试 (503)");
        statuses.forEach((status, expected)->{
            var net=new Network();
            net.status=status;
            var error=assertThrows(Music.PlaybackError.class,()->new NetEase(net).open(42,true));
            assertEquals(expected,Music.error(new java.util.concurrent.CompletionException(error)));
            net.closed(3);
        });
    }
    @Test void emptyAndOversizedAudioHaveDistinctFeedback() {
        for (long size:List.of(0L,300000001L)) {
            var net=new Network();
            net.size=size;
            var error=assertThrows(IOException.class,()->new NetEase(net).open(42,true));
            assertEquals(size==0?"音源内容为空，请重试":"音源过大，请换一首歌",Music.error(error));
            net.closed(3);
        }
    }
    @Test void nestedTimeoutOrConnectionFailureNeverPrintsPrivateUrl() {
        String url="https://fixture.music.126.net/signal?signature=hidden";
        var timeout=new IllegalStateException("unavailable",new SocketTimeoutException(url));
        assertEquals("连接超时，请重试",Music.error(new java.util.concurrent.ExecutionException(timeout)));
        assertEquals("连接超时，请重试",Music.error(new java.util.concurrent.TimeoutException(url)));
        assertEquals("无法连接音源，请检查网络",Music.error(new IOException(new UnknownHostException(url))));
        for (Exception cause:List.of(new IllegalStateException(url),new IllegalArgumentException(url),
                new IOException(url),new IllegalStateException("signature=hidden"))) {
            String label=Music.error(cause);
            assertFalse(label.isBlank() || label.contains("hidden") || label.contains("://"));
        }
    }
    @Test void trialGrantIsScopedToPreview() throws Exception {
        var net=new Network();
        net.detail=SONG.replace("128000","0,\"freeTrialPrivilege\":{\"userConsumable\":true}");
        net.grant=GRANT.replace("null","{\"start\":35,\"end\":50}");
        var source=new NetEase(net);
        assertThrows(IllegalStateException.class,()->source.open(42,false));
        net.closed(1);
        var stream=source.open(42,true);
        assertEquals(15000,stream.lengthMs());
        stream.data().close();
        net.closed(3);
    }
    @Test void rangeRequestsOnlyTheMissingTailAndHandlesFullResponsesWithOneGet() throws Exception {
        var network=new Network();
        network.status=206;
        network.range="bytes 4096-4101/4102";
        var song=new NetEase(network).openFrom(42,false,4096);
        assertEquals(4102,song.bytes());
        assertEquals("bytes=4096-",network.calls.getLast().getRequestProperty("Range"));
        try (var input=song.data()) {
            assertEquals("SIGNAL",new String(input.readAllBytes(),StandardCharsets.UTF_8));
        }
        network.closed(3);
        var fallback=new Network();
        try (var input=new NetEase(fallback).openFrom(42,false,3).data()) {
            assertEquals("NAL",new String(input.readAllBytes(),StandardCharsets.UTF_8));
        }
        fallback.closed(3);
    }
    @Test void malformedOrUnsolicitedPartialResponsesFailClosed() {
        for (var header:List.of("","bytes 0-5/6","bytes 4-9/11","bytes 4-11/12","bytes 4-9/*","bytes 4-9/123456789123456789")) {
            var network=new Network();
            network.status=206;
            network.range=header;
            assertThrows(Music.PlaybackError.class,()->new NetEase(network).openFrom(42,false,4));
            network.closed(3);
        }
        var network=new Network();
        network.status=206;
        network.range="bytes 0-5/6";
        assertThrows(Music.PlaybackError.class,()->new NetEase(network).open(42,false));
        network.closed(3);
    }
}
