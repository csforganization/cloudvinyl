package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.music.*;
import dev.limao.cloudvinyl.music.PlaybackPlan.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

/** Local, deterministic noise only. No service URL or real recording is needed. */
class QualityAudioTest {
    @TempDir Path dir;
    final Music.Source original=Music.source;
    @AfterEach void reset() { Music.source=original; }
    private byte[] encode(String ext,String... args) throws Exception {
        var target=dir.resolve("noise."+ext);
        var command=new ArrayList<>(List.of("ffmpeg","-loglevel","error","-nostdin","-f","lavfi","-i",
            "anoisesrc=duration=24:sample_rate=44100:amplitude=0.1:seed=778:color=pink","-ac","2","-threads","1"));
        command.addAll(List.of(args));
        command.add(target.toString());
        Process proc;
        try { proc=new ProcessBuilder(command).inheritIO().start(); }
        catch (IOException e) { Assumptions.abort("FFmpeg absent");return null; }
        assertEquals(0,proc.waitFor());
        return Files.readAllBytes(target);
    }
    private final List<Integer> opens=new CopyOnWriteArrayList<>();
    private Variant signal(Codec format,int br,byte[] bytes) {
        return new Variant(new Encoding(format,br,bytes.length,""),offset->{
            opens.add(offset);
            return new Music.Stream(new ByteArrayInputStream(bytes,offset,bytes.length-offset),24000,bytes.length);
        });
    }
    private static AudioPipe attach(AudioSession session,int ms) throws Exception {
        return new AudioPipe().prepare(session,ms,System.nanoTime()).get(10,TimeUnit.SECONDS);
    }
    private void verify(Variant v,boolean tail,int rate) throws Exception {
        try (var session=new AudioSession(original,42,v)) {
            for (int ms:new int[]{0,17600,5000}) try (var pipe=attach(session,ms)) {
                assertEquals(1,pipe.getFormat().getChannels());
                assertEquals(rate,(int)pipe.getFormat().getSampleRate());
                assertTrue(pipe.startMs()>=ms-1);
                var pcm=pipe.read(rate);
                assertTrue(pcm.remaining()>4000);
                int peak=0;
                while (pcm.remaining()>=2) peak=Math.max(peak,Math.abs((int)pcm.getShort()));
                assertTrue(peak>40,"decoded silence");
                assertNull(pipe.error());
            }
            assertTrue(session.bufferedBytes()<=EncodedAudio.CAPACITY);
        }
        assertEquals(tail?2:1,opens.size(),opens.toString());
        if (tail) assertTrue(opens.getLast()>128000);
    }
    @Test void fastStartAacUsesOneResponseForForwardAndBackwardSeeks() throws Exception {
        verify(signal(Codec.M4A,64039,encode("m4a","-c:a","aac","-b:a","64k","-movflags","+faststart")),false,44100);
    }
    @Test void tailIndexReadsOnlyTheMissingMetadataOnce() throws Exception {
        verify(signal(Codec.M4A,64039,encode("m4a","-c:a","aac","-b:a","64k")),true,44100);
    }
    @Test void losslessFlacUsesStreamInfoAndSharesTheRollingResponse() throws Exception {
        verify(signal(Codec.FLAC,799990,encode("flac","-sample_fmt","s16")),false,44100);
    }
    @Test void twentyFourBitFlacRetainsItsSourceSampleRate() throws Exception {
        verify(signal(Codec.FLAC,1700033,encode("flac","-ar","48000","-sample_fmt","s32")),false,48000);
    }
    @Test void taggedMp3AndFlacAgreeAtTheStartAndAfterSparseSeeks() throws Exception {
        var encoded=encode("mp3","-c:a","libmp3lame","-b:a","320k");
        var reference=encode("flac","-sample_fmt","s16");
        try (var mp3=new AudioSession(original,42,signal(Codec.MP3,320000,encoded));
             var flac=new AudioSession(original,42,signal(Codec.FLAC,999000,reference))) {
            for (int ms:new int[]{0,14300,3000,17750}) {
                try (var a=attach(mp3,ms);var b=attach(flac,ms)) {
                    // Decoder startup time is asynchronous. Compare the exact
                    // shared frame, as a mixer join does in the running game.
                    long frame=ms*44100L/1000;
                    assertTrue(a.window.align(a,frame));
                    assertTrue(b.window.align(b,frame));
                    var left=a.read(22050);
                    var right=b.read(22050);
                    double ab=0,aa=0,bb=0;
                    while (left.hasRemaining()) {
                        double x=left.getShort(),y=right.getShort();
                        ab+=x*y;aa+=x*x;bb+=y*y;
                    }
                    double similarity=ab/Math.sqrt(aa*bb);
                    assertTrue(similarity>.97,ms+" ms: "+similarity);
                }
            }
        }
        assertEquals(List.of(0,0),opens);
    }

    @Test void mp3LeadRequiresAnActualFirstFrameAndAKnownEncoder() {
        var bytes=new byte[192];
        var data=java.nio.ByteBuffer.wrap(bytes);
        assertEquals(0,AudioIndex.mp3Lead(bytes));
        data.putInt(0,0xfffbe0c4).putInt(21,0x496e666f).putInt(25,15);
        assertEquals(1152,AudioIndex.mp3Lead(bytes));
        int encoder=21+8+112;
        data.putInt(encoder,0x4c616d65).putInt(encoder+21,0x24048000);
        assertEquals(1152,AudioIndex.mp3Lead(bytes));
        data.putInt(encoder,0x4c414d45);
        assertEquals(1152+576+529,AudioIndex.mp3Lead(bytes));
        for (int n=0;n<encoder+24;n++) assertTrue(AudioIndex.mp3Lead(Arrays.copyOf(bytes,n))<=1152);
        data.putInt(25,Integer.MAX_VALUE);
        assertEquals(0,AudioIndex.mp3Lead(bytes));
        data.putInt(0,0xfffbe004).putInt(25,15);
        assertEquals(0,AudioIndex.mp3Lead(bytes));
    }
    private void source(PlaybackPlan plan) {
        Music.source=new Music.Source() {
            public PlaybackPlan plan(long id,boolean preview) {return plan;}
            public Music.Entry detail(long id){throw new AssertionError();}
            public List<Music.Entry> search(String q){throw new AssertionError();}
            public List<Music.Entry> playlist(long id){throw new AssertionError();}
            public List<Music.Playlist> featured(){throw new AssertionError();}
            public Music.Stream open(long id,boolean preview){throw new AssertionError();}
        };
    }
    @Test void twoEditionsShareOneReturnedRenditionAndReleaseTheLastReader() throws Exception {
        var data=encode("mp3","-b:a","128k");
        var calls=new AtomicInteger();
        source(new PlaybackPlan(List.of(64000,320000),rate->{
            calls.incrementAndGet();
            return signal(Codec.MP3,128000,data);
        }));
        var pool=new RecordPool(7);
        try {
            var standard=pool.acquire(42,1,false,0);
            var collector=pool.acquire(42,2,true,0);
            assertSame(standard.join(),collector.join());
            assertSame(standard.join(),pool.acquire(42,3,false,10).join());
            try (var low=attach(standard.join(),1000);var high=attach(collector.join(),1150)) {
                assertSame(low.window,high.window);
                assertEquals(1,opens.size());
                assertEquals(2,calls.get());
                pool.release(42,1,false,200);
                pool.release(42,3,false,200);
                assertNotNull(high.read(44100));
            }
            pool.release(42,2,false,400);
        } finally { pool.clear(); }
    }
    @Test void unsupportedProfileDoesNotPoisonAnotherEditionOrRetryItsBytes() throws Exception {
        var data=encode("mp3","-b:a","320k");
        var calls=new CopyOnWriteArrayList<Integer>();
        source(new PlaybackPlan(List.of(64000,320000),rate->{
            calls.add(rate);
            return rate==64000?signal(Codec.M4A,64000,new byte[32]):signal(Codec.MP3,320000,data);
        }));
        var pool=new RecordPool(7);
        try {
            var standard=pool.acquire(42,1,false,0).join();
            var collector=pool.acquire(42,2,true,0).join();
            assertNotSame(standard,collector);
            try (var high=attach(collector,0)) {
                var e=assertThrows(ExecutionException.class,()->attach(standard,0));
                assertInstanceOf(Incompatible.class,e.getCause());
                pool.reject(standard);
                assertSame(collector,pool.acquire(42,1,false,500).join());
                assertNotNull(high.read(44100));
                assertEquals(List.of(64000,320000),calls);
                assertEquals(List.of(0,0),opens);
            }
        } finally { pool.clear(); }
    }
}
