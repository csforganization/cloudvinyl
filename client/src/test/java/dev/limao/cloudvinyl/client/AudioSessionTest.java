package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.music.Music;
import dev.limao.cloudvinyl.music.Music.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import java.io.*;
import static org.junit.jupiter.api.Assertions.*;

/** Count opens, live streams, decoded timelines and reads using deterministic non-musical noise. */
class AudioSessionTest {
    private static byte[] noise;
    private final Source original=Music.source;
    private final Map<String,Integer> opens=new ConcurrentHashMap<>();
    private final AtomicInteger closes=new AtomicInteger(), read=new AtomicInteger();
    private final List<Integer> resumed=new CopyOnWriteArrayList<>();
    private byte[] input;
    private int duration;
    private volatile CountDownLatch gate;
    private volatile boolean fail;
    @BeforeAll static void signal() throws Exception {
        Process p;
        try {
            p=new ProcessBuilder("ffmpeg","-loglevel","error","-f","lavfi","-i",
                "anoisesrc=duration=50:sample_rate=44100:amplitude=0.05:seed=123","-ac","2","-b:a","128k","-f","mp3","pipe:1").start();
        } catch (IOException e) { Assumptions.abort("FFmpeg absent"); return; }
        noise=p.getInputStream().readAllBytes();
        assertEquals(0,p.waitFor());
    }
    @BeforeEach void mock() {
        input=noise;
        duration=50000;
        Music.source=new Source() {
            public Entry detail(long id){ throw new AssertionError(); }
            public List<Entry> search(String query){ throw new AssertionError(); }
            public List<Entry> playlist(long id){ throw new AssertionError(); }
            public List<Playlist> featured(){ throw new AssertionError(); }
            public Stream open(long id,boolean preview) throws IOException {
                opens.merge(id+"/"+preview,1,Integer::sum);
                if (gate!=null) try { gate.await(); } catch (InterruptedException e) { throw new InterruptedIOException(); }
                if (fail) throw new PlaybackError("授权不可用");
                return new Stream(new ByteArrayInputStream(input) {
                    @Override public int read(byte[] b,int off,int len) {
                        int n=super.read(b,off,len); if(n>0) read.addAndGet(n);return n;
                    }
                    @Override public void close() { closes.incrementAndGet(); }
                },preview && id==2 ? 15000 : duration,input.length);
            }
            public Stream openFrom(long id,boolean preview,int offset) throws IOException {
                resumed.add(offset);
                return Source.super.openFrom(id,preview,offset);
            }
        };
    }
    @AfterEach void restore() { Music.source=original; }
    private static void until(BooleanSupplier check) throws Exception {
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while (!check.getAsBoolean() && System.nanoTime()<end) Thread.sleep(4);
        assertTrue(check.getAsBoolean());
    }
    private static AudioPipe attach(AudioSession session,long offset) throws Exception {
        return new AudioPipe().prepare(session,offset,System.nanoTime()).get(6,TimeUnit.SECONDS);
    }
    @Test void delayedFirstUploadUsesBufferedSamplesAndExcludesPausedTime() throws Exception {
        var clock=new PlaybackClock();
        long request=System.nanoTime();
        try (var box=new AudioSession(42,false);var pipe=new AudioPipe(clock)) {
            pipe.prepare(box,0,request).get(6,TimeUnit.SECONDS);
            long target=(pipe.startMs()/10+35)*10;
            long ready=request+target*1_000_000L;
            clock.change(true,ready);
            clock.change(false,ready+8_000_000_000L);
            long submit=ready+8_000_000_000L;
            until(()->pipe.startAt(submit)==target);
            assertEquals(target*44100/1000,pipe.cursor);
            assertEquals(target,pipe.startAt(submit-100_000_000L));
            assertEquals(target,pipe.startAt(submit+30_000_000_000L)); // beyond decoded data
            assertNotNull(pipe.read(88200));
            long playing=pipe.cursor;
            assertEquals(target,pipe.startAt(submit+1_000_000_000L));
            assertEquals(playing,pipe.cursor);
            assertEquals(Map.of("42/false",1),opens);
        }
    }
    @Test void delayedPreviewStartsAtTheChosenOffset() throws Exception {
        try (var trial=new AudioSession(2,true);var pipe=attach(trial,1250)) {
            assertEquals(1250,pipe.startAt(System.nanoTime()+900_000_000L));
            assertEquals(1250*44100/1000,pipe.cursor);
        }
    }
    @Test void outputOnlyRetryRetainsSamplesAndTheOriginalTrialLimit() throws Exception {
        try (var trial=new AudioSession(2,true)) {
            assertFalse(trial.canReplay());
            byte[] old=new byte[44100], again=new byte[44100];
            try (var first=attach(trial,4250)) { first.read(44100).get(old); }
            assertTrue(trial.canReplay());
            try (var retry=attach(trial,4250)) {
                assertEquals(4250,retry.startMs());
                assertEquals(15000,retry.lengthMs());
                retry.read(44100).get(again);
            }
            assertArrayEquals(old,again);
            assertEquals(1,trial.decoders());
            assertEquals(Map.of("2/true",1),opens);
            Music.source=original;
            assertFalse(trial.canReplay());
        }
    }
    @Test void noPreviewReuseOnDeniedGrantOrJukeboxPlayback() throws Exception {
        try (var box=new AudioSession(42,false);var active=attach(box,0)) {
            assertNotNull(active.read(44100));
            assertFalse(box.canReplay());
        }
        fail=true;
        try (var denied=new AudioSession(2,true)) {
            assertThrows(ExecutionException.class,()->attach(denied,0));
            assertFalse(denied.canReplay());
            assertEquals(Map.of("2/true",1,"42/false",1),opens);
        }
    }

    @Test void tunedJoinUsesAlreadyDecodedAudioAndCannotSeekOutsideTheRing() throws Exception {
        try (var box=new AudioSession(42,false);var first=attach(box,1500);var second=attach(box,1210)) {
            assertSame(first.window,second.window);
            assertFalse(second.window.align(second,Long.MAX_VALUE));
            assertFalse(second.window.align(second,-1));
            assertTrue(second.window.align(second,first.cursor));
            assertEquals(first.read(11000),second.read(11000));
            assertEquals(1,box.decoders());
            assertEquals(Map.of("42/false",1),opens);
            assertTrue(resumed.isEmpty());
        }
    }
    @Test void sevenNearbyPlayheadsUseOneGrantOneResponseOneDecoder() throws Exception {
        try (var shared=new AudioSession(42,false)) {
            gate=new CountDownLatch(1);
            var pipes=new ArrayList<AudioPipe>();
            for (int i=0;i<7;i++) {
                var pipe=new AudioPipe();
                pipe.prepare(shared,i*80L,System.nanoTime());pipes.add(pipe);
            }
            until(()->!opens.isEmpty());
            assertEquals(1,shared.decoders());
            pipes.get(0).close();
            gate.countDown();
            for (int i=1;i<7;i++) {
                var pipe=pipes.get(i).ready.get(6,TimeUnit.SECONDS);
                assertTrue(pipe.startMs()>=i*80L-1);
                assertEquals(1,pipe.getFormat().getChannels());
                assertEquals(22050,pipe.read(88200).remaining());
                pipe.close();
            }
            assertEquals(Map.of("42/false",1),opens);
            assertEquals(0,closes.get());
            assertTrue(shared.bufferedBytes()<noise.length/2);
        }
        until(()->closes.get()==1);
    }
    @Test void mixedStaggeredPlaybackAndPreviewKeepIndependentPositionsAndPermissions() throws Exception {
        try (var song=new AudioSession(1,false);var other=new AudioSession(2,false);
             var preview=new AudioSession(2,true);
             var near=attach(song,0);var far=attach(song,31000);var third=attach(other,0);var local=attach(preview,1000)) {
            assertEquals(2,song.decoders());
            assertEquals(Map.of("1/false",1,"2/false",1,"2/true",1),opens);
            assertEquals(15000,local.lengthMs());
            assertEquals(50000,third.lengthMs());
            assertEquals(2,local.getFormat().getChannels());
            assertTrue(far.startMs()-near.startMs()>30000);
            near.close();third.close();
            assertNotNull(far.read(65536));assertNotNull(local.read(65536));
        }
        until(()->closes.get()==3);
    }
    @Test void joiningEightSecondsAheadCannotSkipPcmOnTheSlowerChannel() throws Exception {
        try (var session=new AudioSession(42,false);var slow=attach(session,500)) {
            for (int i=0;i<4;i++) assertNotNull(slow.read(88200));
            until(()->read.get()>=100000);
            try (var fast=attach(session,slow.startMs()+8000)) {
                assertEquals(2,session.decoders());
                for (int i=0;i<4;i++) assertNotNull(fast.read(88200));
                until(()->read.get()>=225000);
                long before=slow.cursor;
                int n=slow.read(88200).remaining();
                assertEquals(before+n/2,slow.cursor);
                assertFalse(slow.stalled());
                assertEquals(Map.of("42/false",1),opens);
            }
        }
    }
    @Test void simultaneousCopiesAttachToTheSameStartingSample() throws Exception {
        gate=new CountDownLatch(1);
        try (var session=new AudioSession(42,false)) {
            var pipes=new ArrayList<AudioPipe>();
            long instant=System.nanoTime();
            for (int i=0;i<7;i++) {
                var pipe=new AudioPipe();
                pipe.prepare(session,1000,instant);
                pipes.add(pipe);
            }
            gate.countDown();
            var offsets=new HashSet<Long>();
            for (var pipe:pipes) {
                pipe.ready.get(6,TimeUnit.SECONDS);
                offsets.add(pipe.cursor);
                pipe.close();
            }
            assertEquals(1,offsets.size());
            assertEquals(1,session.decoders());
            assertEquals(Map.of("42/false",1),opens);
        }
    }
    private void longSignal() {
        // Repeat only the generated noise frames, omitting subsequent ID3 headers.
        int first=0;
        while ((noise[first]&255)!=255 || (noise[first+1]&224)!=224) first++;
        int frames=noise.length-first;
        input=Arrays.copyOf(noise,noise.length+12*frames);
        for (int i=0;i<12;i++) System.arraycopy(noise,first,input,noise.length+i*frames,frames);
        duration=650000;
    }
    @Test void liveReaderSurvivesAnEightMiBOverrunWithoutReplayingThePrefix() throws Exception {
        longSignal();
        try (var session=new AudioSession(42,false);var slow=attach(session,60000)) {
            until(()->read.get()>=1040000);
            try (var fast=attach(session,620000)) {
                assertEquals(1,opens.get("42/false"));
                assertTrue(session.bufferedBytes()<=EncodedAudio.CAPACITY);
                long start=slow.cursor;
                long time=System.nanoTime();
                while (slow.bytesRead()<44100*2*8 && System.nanoTime()-time<5_000_000_000L) {
                    assertNotNull(slow.read((int)Math.min(88200,44100*2*8-slow.bytesRead())));
                    if (slow.stalled()) Thread.sleep(5);
                }
                assertEquals(44100*2*8,slow.bytesRead());
                assertEquals(start+44100*8,slow.cursor);
                assertEquals(1,resumed.size());
                assertTrue(resumed.getFirst()>=900000);
                assertNotNull(fast.read(88200));
                assertFalse(fast.stalled());
                assertNull(slow.error());
                assertNull(fast.error());
                assertTrue(session.bufferedBytes()<=2*EncodedAudio.CAPACITY);
                assertEquals(2,opens.get("42/false"));
            }
        }
        until(()->closes.get()==2);
    }
    @Test void longRewindUsesSparseIndexAndRestoresTheIdenticalSample() throws Exception {
        longSignal();
        try (var session=new AudioSession(42,true)) {
            var expected=new byte[44100];
            try (var first=attach(session,60400)) { first.read(44100).get(expected); }
            try (var later=attach(session,620000)) { assertEquals(620000,later.startMs()); }
            var again=new byte[44100];
            try (var earlier=attach(session,60400)) { earlier.read(44100).get(again); }
            assertArrayEquals(expected,again);
            assertEquals(2,opens.get("42/true"));
            assertEquals(1,resumed.size());
            assertTrue(resumed.getFirst()>500000);
            assertTrue(session.bufferedBytes()<=EncodedAudio.CAPACITY);
        }
    }
    @Test void silentLateJoinStopsPrefixReadsUntilSelectionReturns() throws Exception {
        longSignal();
        gate=new CountDownLatch(1);
        try (var session=new AudioSession(42,false)) {
            try (var late=new AudioPipe()) {
                late.prepare(session,620000,System.nanoTime());
                until(()->!opens.isEmpty());
            }
            gate.countDown();
            until(()->read.get()>0);
            Thread.sleep(120);
            assertTrue(read.get()<=4*EncodedAudio.PAGE,"kept reading a muted prefix: "+read.get());
            try (var restored=attach(session,620100)) {
                assertTrue(restored.startMs()>=620100);
                assertNotNull(restored.read(4096));
                assertEquals(1,session.decoders());
                assertEquals(Map.of("42/false",1),opens);
            }
        } finally { gate.countDown(); }
    }
    @Test void forwardBackwardAndRepeatedSeeksReuseBytesAndExactPcm() throws Exception {
        try (var s=new AudioSession(42,true)) {
            byte[] baseline;
            try (var pipe=attach(s,12340)) {
                baseline=new byte[44100];pipe.read(44100).get(baseline);
            }
            try (var pipe=attach(s,40650)) { assertEquals(40650,pipe.startMs()); }
            try (var pipe=attach(s,2000)) { assertEquals(2000,pipe.startMs()); }
            int fetched=read.get();
            try (var pipe=attach(s,12340)) {
                byte[] replay=new byte[44100];pipe.read(44100).get(replay);
                assertArrayEquals(baseline,replay);
                assertEquals(fetched,read.get());
                assertEquals(12340,pipe.startMs());
            }
            assertEquals(1,opens.get("42/true"));
        }
        until(()->closes.get()==1);
    }
    @Test void pauseAndRepeatedDeviceRebuildsDoNotReadAheadOrReconnect() throws Exception {
        try (var s=new AudioSession(42,true)) {
            try(var pipe=attach(s,0)) { assertNotNull(pipe.read(4096)); }
            Thread.sleep(100);
            int before=read.get();
            Thread.sleep(120);
            assertEquals(before,read.get());
            for (int i=1;i<=6;i++) try(var cursor=attach(s,i*200)) {
                assertEquals(200L*i,cursor.startMs());
                assertNotNull(cursor.read(2048));
            }
            assertEquals(1,s.decoders());
            assertEquals(Map.of("42/true",1),opens);
        }
        until(()->closes.get()==1);
    }
    @Test void failureFanOutAndDeliberateRetryCreateExactlyTwoRequests() throws Exception {
        gate=new CountDownLatch(1);fail=true;
        try(var s=new AudioSession(42,false);var a=new AudioPipe();var b=new AudioPipe()) {
            a.prepare(s,0,System.nanoTime()); b.prepare(s,0,System.nanoTime());
            gate.countDown();
            for (var pipe:List.of(a,b)) {
                var error=assertThrows(ExecutionException.class,()->pipe.ready.get(5,TimeUnit.SECONDS));
                assertEquals("授权不可用",Music.error(error));
            }
            assertEquals(Map.of("42/false",1),opens);
        }
        fail=false;
        try(var s=new AudioSession(42,false);var retry=attach(s,0)) {
            assertNotNull(retry.getFormat());
            assertEquals(Map.of("42/false",2),opens);
        }
    }
    @Test void radiusGraceIsLimitedToSameSerialAndExpiresWithoutTraffic() throws Exception {
        var pool=new RecordPool(7);
        try {
            var s=pool.acquire(12,1,false,0).join();
            try (var p=attach(s,0)) { assertNotNull(p.read(4400)); }
            pool.release(12,1,true,100);
            assertSame(s,pool.acquire(12,1,false,3100).join());
            assertSame(s,pool.acquire(12,2,false,3200).join());
            pool.release(12,1,false,3201);
            pool.release(12,2,true,3202);
            var replacement=pool.acquire(12,3,false,3250).join();
            assertNotSame(s,replacement);
            until(()->closes.get()==1);
            try (var p=attach(replacement,100)) { assertNotNull(p.read(4400)); }
            pool.release(12,3,true,3300);
            pool.expire(3300+RecordPool.GRACE_MS);
            until(()->closes.get()==2);
            assertNotSame(replacement,pool.acquire(12,3,false,12000).join());
            assertEquals(Map.of("12/false",2),opens);
        } finally { pool.clear(); }
    }
    @Test void rollingBufferStaysBoundedAndReleasesOnClose() throws Exception {
        var feed=new EncodedAudio(Music.source,42,false,EncodedAudio.PAGE*3);
        try(feed) {
            assertEquals(50000,feed.awaitLength());
            assertEquals(0,read.get());
            var cur=feed.cursor(feed.before(0));
            assertArrayEquals(noise,cur.readAllBytes());
            assertTrue(feed.retained()<=EncodedAudio.PAGE*3);
            assertNull(feed.before(0));
            assertEquals(1,opens.get("42/false"));
        }
        assertEquals(0,feed.retained());
        until(()->closes.get()==1);
    }
    @Test void removingAllAudibleCopiesTransfersToPreviouslyUnselectedOnes() throws Exception {
        var pool=new RecordPool(10);
        try {
            var live=pool.acquire(42,1,false,0).join();
            for (int i=2;i<=7;i++) assertSame(live,pool.acquire(42,i,false,0).join());
            for (int i=8;i<=14;i++) pool.observe(42,i,false,200);
            pool.observe(43,15,false,200);
            try(var a=attach(live,0)) { assertNotNull(a.read(4400)); }
            for (int i=1;i<=7;i++) pool.release(42,i,false,400);
            var next=pool.acquire(42,13,false,600).join();
            assertSame(live,next);
            try(var b=attach(next,600)) { assertNotNull(b.read(4400)); }
            assertEquals(Map.of("42/false",1),opens);
            for (int i=8;i<=14;i++) pool.release(42,i,false,800);
            until(()->closes.get()==1);
            assertNotSame(live,pool.acquire(42,16,false,850).join());
        } finally { pool.clear(); }
    }
    @Test void inactivePositionsDoNotExtendAnIdleGrantsLifetime() throws Exception {
        var pool=new RecordPool(10);
        try {
            var a=pool.acquire(42,1,false,0).join();
            try (var first=attach(a,0)) { assertNotNull(first.read(4096)); }
            pool.observe(42,2,false,10);
            pool.release(42,1,true,20);
            pool.observe(42,2,false,5000);
            pool.expire(RecordPool.GRACE_MS+21);
            until(()->closes.get()==1);
            assertNotSame(a,pool.acquire(42,2,false,9000).join());
        } finally { pool.clear(); }
    }
}
