package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.music.*;
import java.io.*;
import java.net.SocketTimeoutException;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PlaybackRetryTest {
    @Test void deadlinesAreSharedBoundedAndUsePlaybackTime() {
        PlaybackRetry retry=null;
        long now=1000;
        for (int delay:new int[]{1000,2000,4000,8000,16000,30000,30000}) {
            retry=PlaybackRetry.next(retry,new CompletionException(new SocketTimeoutException()),now);
            assertTrue(retry.automatic());
            assertEquals(delay/1000,retry.seconds(now));
            assertEquals("连接超时",retry.summary());
            assertFalse(retry.ready(now+delay-1));
            assertTrue(retry.ready(now+delay));
            now+=delay;
        }
        var clock=new PlaybackClock();
        var first=PlaybackRetry.next(null,new IOException(),0);
        clock.change(true,200_000_000);
        assertFalse(first.ready(clock.at(12_000_000_000L)/1_000_000));
        clock.change(false,12_000_000_000L);
        assertTrue(first.ready(clock.at(12_800_000_000L)/1_000_000));
    }

    @Test void noRetriesForRejectedFormatsOrInvalidInputs() {
        for (var error:List.of(new PlaybackPlan.Incompatible(),new IllegalArgumentException("bad track"))) {
            var retry=PlaybackRetry.next(null,new CompletionException(new ExecutionException(error)),4);
            assertFalse(retry.automatic());
            assertFalse(retry.ready(Long.MAX_VALUE));
        }
        var transientError=PlaybackRetry.next(null,new IOException("https://invalid.example/?secret=value"),0);
        assertTrue(transientError.automatic());
        assertFalse(transientError.reason().contains("secret"));
    }

    @Test void failedGrantIsNotPinnedByOtherEditionOrSuspendedListeners() throws Exception {
        var original=Music.source;
        var calls=new CopyOnWriteArrayList<Integer>();
        var pool=new RecordPool(7);
        try {
            Music.source=new Music.Source() {
                public Music.Entry detail(long id) {throw new AssertionError();}
                public List<Music.Entry> search(String query) {throw new AssertionError();}
                public List<Music.Entry> playlist(long id) {throw new AssertionError();}
                public List<Music.Playlist> featured() {throw new AssertionError();}
                public Music.Stream open(long id,boolean preview) {throw new AssertionError();}
                public PlaybackPlan plan(long id,boolean preview) {
                    return new PlaybackPlan(List.of(64,320),rate->{
                        calls.add(rate);
                        if (rate==320 && Collections.frequency(calls,320)==1)
                            throw new CompletionException(new SocketTimeoutException());
                        return new PlaybackPlan.Variant(new PlaybackPlan.Encoding(PlaybackPlan.Codec.MP3,rate,100,""),
                            x->{throw new AssertionError();});
                    });
                }
            };
            var live=pool.acquire(42,1,false,0).get(5,TimeUnit.SECONDS);
            var high=pool.acquire(42,2,true,0);
            for (int i=3;i<=32;i++) assertSame(high,pool.acquire(42,i,true,0));
            var error=assertThrows(ExecutionException.class,()->high.get(5,TimeUnit.SECONDS));
            assertFalse(pool.failed(42,true,null,error));
            for (int i=2;i<=32;i++) pool.release(42,i,true,10);
            var fresh=pool.acquire(42,2,true,1010).get(5,TimeUnit.SECONDS);
            for (int i=3;i<=32;i++) assertSame(fresh,pool.acquire(42,i,true,1010).join());
            assertSame(live,pool.acquire(42,1,false,1010).join());
            assertNotSame(live,fresh);
            assertEquals(List.of(64,320,320),calls);
        } finally {pool.clear();Music.source=original;}
    }

    private static final int CUT=20_001;
    private final List<Integer> starts=new CopyOnWriteArrayList<>();
    private final byte[] data=new byte[50_000];
    private EncodedAudio feed(String hash,int change) {
        new Random(144).nextBytes(data);
        var code=new PlaybackPlan.Encoding(PlaybackPlan.Codec.MP3,128000,data.length,hash);
        var variant=new PlaybackPlan.Variant(code,offset->{
            starts.add(offset);
            int limit=offset==0?CUT:data.length;
            return new Music.Stream(new ByteArrayInputStream(data,offset,limit-offset),
                60000,data.length+(offset==0?0:change));
        });
        return new EncodedAudio(Music.source,1234,false,null,variant);
    }

    private static void drive(EncodedAudio media,Future<?> read) throws Exception {
        long end=System.nanoTime()+5_000_000_000L;
        for (long ms=0;!read.isDone() && System.nanoTime()<end;ms+=250) {
            for (int i=0;i<7;i++) media.demand(ms,true);
            Thread.sleep(3);
        }
    }

    @Test void verifiedReaderContinuesExactlyOnNonAlignedBoundary() throws Exception {
        try (var executor=Executors.newVirtualThreadPerTaskExecutor();var media=feed("stable",0)) {
            media.awaitLength();
            media.demand(0,true);
            var read=executor.submit(()->media.cursor(media.before(0)).readAllBytes());
            drive(media,read);
            assertArrayEquals(data,read.get(1,TimeUnit.SECONDS));
            assertEquals(List.of(0,CUT),starts);
            assertTrue(media.completeResponse());
        }
    }

    @Test void unverifiedPartialResponseCannotBeSpliced() throws Exception {
        try (var media=feed("",0)) {
            media.awaitLength();
            media.demand(0,true);
            assertThrows(IOException.class,()->media.cursor(media.before(0)).readAllBytes());
            assertInstanceOf(EOFException.class,media.error());
            assertEquals(List.of(0),starts);
        }
    }

    @Test void mismatchedRangeNeverEntersTheBuffer() throws Exception {
        try (var executor=Executors.newVirtualThreadPerTaskExecutor();var media=feed("stable",1)) {
            media.awaitLength();
            media.demand(0,true);
            var read=executor.submit(()->media.cursor(media.before(0)).readAllBytes());
            drive(media,read);
            assertThrows(ExecutionException.class,()->read.get(1,TimeUnit.SECONDS));
            assertEquals(CUT,media.retained());
            assertEquals(List.of(0,CUT),starts);
            assertEquals("音源发生变化，请重新播放",Music.error(media.error()));
        }
    }

    @Test void ejectWhileAwaitingContinuationCancelsTheOnlyReader() throws Exception {
        try (var executor=Executors.newVirtualThreadPerTaskExecutor();var media=feed("stable",0)) {
            media.awaitLength();
            media.demand(0,true);
            var read=executor.submit(()->media.cursor(media.before(0)).readAllBytes());
            long end=System.nanoTime()+2_000_000_000L;
            while (media.retained()<CUT && System.nanoTime()<end) Thread.sleep(3);
            assertEquals(CUT,media.retained());
            for (int i=0;i<10;i++) media.demand(25,true);
            assertFalse(read.isDone());
            media.close();
            media.demand(60_000,true);
            assertThrows(ExecutionException.class,()->read.get(1,TimeUnit.SECONDS));
            assertEquals(List.of(0),starts);
            assertEquals(0,media.retained());
        }
    }
}
