package dev.limao.cloudvinyl.music;

import org.junit.jupiter.api.Test;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class RequestCacheTest {
    @Test void concurrentPlayersConsumeOneWorkerSlotAndCanCancelIndependently() throws Exception {
        var original=Music.source;
        var release=new CountDownLatch(1);
        var started=new CountDownLatch(1);
        var attempts=new AtomicInteger();
        try {
            Music.source=new NetEase((uri,timeout)->{
                attempts.incrementAndGet(); started.countDown();
                try { assertTrue(release.await(5,TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return new TestServer().connect(uri,timeout);
            });
            var players=new ArrayList<CompletableFuture<Music.Entry>>();
            for (int i=0;i<32;i++) players.add(Music.lookup(42));
            assertTrue(started.await(3,TimeUnit.SECONDS));
            players.removeFirst().cancel(true);
            assertTrue(Music.async(()->true).get(3,TimeUnit.SECONDS));
            release.countDown();
            for (var response:players) assertEquals(42,response.get(5,TimeUnit.SECONDS).track().id());
            assertEquals(1,attempts.get());
        } finally {
            release.countDown();
            Music.clear();
            Music.source=original;
        }
    }
    @Test void thirtyTwoRequestsShareOneLookupWithoutBlockingOtherKeys() throws Exception {
        var cache=new RequestCache<Integer,Integer>(32,60,System::nanoTime);
        var count=new AtomicInteger();
        var started=new CountDownLatch(1);
        var resume=new CountDownLatch(1);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var jobs=new ArrayList<Future<Integer>>();
            for (int i=0;i<32;i++) jobs.add(pool.submit(()->cache.get(1,()->{
                count.incrementAndGet();started.countDown();
                try { assertTrue(resume.await(3,TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return 42;
            })));
            assertTrue(started.await(2,TimeUnit.SECONDS));
            assertEquals(57,cache.get(2,()->57));
            resume.countDown();
            for (var f:jobs) assertEquals(42,f.get(3,TimeUnit.SECONDS));
            assertEquals(1,count.get());
        }
    }
    @Test void expiredEvictedOrFailedQueriesCanBeFetchedAgain() {
        var clock=new AtomicLong();
        var cache=new RequestCache<Integer,Integer>(2,1,clock::get);
        var count=new AtomicInteger();
        assertEquals(1,cache.get(1,count::incrementAndGet));
        assertEquals(2,cache.get(2,count::incrementAndGet));
        assertEquals(1,cache.get(1,count::incrementAndGet));
        assertEquals(3,cache.get(3,count::incrementAndGet));
        assertEquals(4,cache.get(2,count::incrementAndGet));
        clock.addAndGet(1_000_000_000L);
        assertEquals(5,cache.get(2,count::incrementAndGet));
        assertThrows(IllegalStateException.class,()->cache.get(4,()->{throw new IllegalStateException("offline");}));
        assertEquals(6,cache.get(4,count::incrementAndGet));
    }
    @Test void leavingWorldIgnoresLateResponse() throws Exception {
        var cache=new RequestCache<Integer,String>(2,60,System::nanoTime);
        var started=new CountDownLatch(1);
        var resume=new CountDownLatch(1);
        try (var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var previous=pool.submit(()->cache.get(1,()->{
                started.countDown();
                try { assertTrue(resume.await(3,TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return "old";
            }));
            assertTrue(started.await(2,TimeUnit.SECONDS));
            cache.clear();
            assertEquals("new",cache.get(1,()->"new"));
            resume.countDown();
            assertEquals("old",previous.get());
            assertEquals("new",cache.get(1,()->"unexpected"));
        }
    }
    private static final String SONG="""
        {"id":42,"name":"Test","ar":[{"name":"Fixture"}],"al":{"picUrl":"test"},"dt":42000}
        """;
    private static final String RIGHTS="""
        "privileges":[{"id":42,"st":0,"pl":128000}]
        """;
    private static class TestServer implements NetEase.Transport {
        final AtomicLong nanos=new AtomicLong();
        final NetEase service=new NetEase(this,nanos::get);
        final List<String> paths=new CopyOnWriteArrayList<>();
        @Override public HttpURLConnection connect(URI uri, int timeout) throws IOException {
            paths.add(uri.getPath());
            String json=switch(uri.getPath()) {
                case "/api/v3/song/detail" -> "{\"code\":200,\"songs\":["+SONG+"],"+RIGHTS+"}";
                case "/api/v6/playlist/detail" -> "{\"code\":200,\"playlist\":{\"tracks\":["+SONG+"]},"+RIGHTS+"}";
                case "/api/search/get/web" -> "{\"code\":200,\"result\":{\"songs\":["+SONG+"]}}";
                case "/api/personalized/playlist" -> "{\"code\":200,\"result\":[{\"id\":6,\"name\":\"List\"}]}";
                case "/example" -> "";
                default -> throw new AssertionError(uri.getPath());
            };
            return new HttpURLConnection(uri.toURL()) {
                public void connect() {}
                public boolean usingProxy() { return false; }
                public void disconnect() {}
                public String getHeaderField(String name) { return "https://music.163.com/song?id=42"; }
                public InputStream getInputStream() { return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)); }
            };
        }
    }
    @Test void offlineShelfCanReuseArtworkWithoutLookingUpAnEntireList() {
        var http=new TestServer();
        var service=http.service;
        assertNull(service.cachedDetail(42));
        assertTrue(http.paths.isEmpty());
        var song=service.playlist(42).getFirst();
        assertEquals(song,service.cachedDetail(42));
        for (int i=100;i<300;i++) assertNull(service.cachedDetail(i));
        http.nanos.addAndGet(TimeUnit.SECONDS.toNanos(31));
        assertNull(service.cachedDetail(42));
        assertEquals(List.of("/api/v6/playlist/detail"),http.paths);
    }
    @Test void identicalSongIdSharesAndShortLinksResolveOnce() {
        var http=new TestServer();
        var source=http.service;
        for (int i=0;i<4;i++) {
            assertEquals(source.detail(42),source.search(" https://music.163.com/#/song?id=42 ").getFirst());
            assertEquals(source.search("42"),source.search("分享 https://163cn.tv/example 完毕"));
        }
        assertEquals(List.of("/api/v3/song/detail","/example"),http.paths);
        http.nanos.set(TimeUnit.SECONDS.toNanos(30));
        source.detail(42);
        assertEquals(3,http.paths.size());
        source.invalidate(42);
        source.detail(42);
        assertEquals(4,http.paths.size());
    }
    @Test void playlistSeedAndSearchNeverConfuseKeysOrInventAccess() {
        var http=new TestServer();
        var source=http.service;
        for (int i=0;i<3;i++) {
            assertEquals(6,source.featured().getFirst().id());
            assertEquals(source.playlist(42),source.search("https://music.163.com/playlist?id=42"));
            assertEquals(Music.Access.FULL,source.detail(42).access());
            assertEquals(Music.Access.UNKNOWN,source.search("  test ").getFirst().access());
            source.search("test");
        }
        assertEquals(List.of("/api/personalized/playlist","/api/v6/playlist/detail","/api/search/get/web"),http.paths);
        source.invalidatePage("test",0);source.search("test");
        source.featured();source.playlist(42);
        assertEquals(4,http.paths.size());
        source.clear();source.detail(42);
        assertEquals("/api/v3/song/detail",http.paths.getLast());
    }
}
