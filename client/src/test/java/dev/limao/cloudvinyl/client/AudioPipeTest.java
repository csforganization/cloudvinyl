package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.music.Music;
import dev.limao.cloudvinyl.music.Music.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.*;
import java.io.*;
import static org.junit.jupiter.api.Assertions.*;

/** No HTTP. The only encoded input is computer-generated noise in memory. */
class AudioPipeTest {
    private final Source original=Music.source;
    private byte[] bytes=new byte[0];
    private int duration=2000;
    private boolean fail;
    private InputStream paced;
    @BeforeEach void local() {
        Music.source=new Source(){
            public Entry detail(long id){throw new AssertionError();}
            public List<Entry> search(String q){throw new AssertionError();}
            public List<Entry> playlist(long id){throw new AssertionError();}
            public List<Playlist> featured(){throw new AssertionError();}
            public Stream open(long id,boolean preview) throws IOException {
                if (fail) throw new IOException("test");
                return new Stream(paced==null?new ByteArrayInputStream(bytes):paced,duration,bytes.length);
            }
        };
    }
    @AfterEach void restore() { Music.source=original; }
    @Test void handlesInvalidStreamAndConnectionFailure() {
        for(boolean unavailable:List.of(true,false)) {
            fail=unavailable;
            try (var pipe=new AudioPipe()){
                var result=pipe.prepare(1,true,0,System.nanoTime());
                assertThrows(ExecutionException.class,()->result.get(5, TimeUnit.SECONDS));
                assertNotNull(pipe.error());
                assertEquals(0,pipe.bytesRead());
            }
        }
    }
    @Test void emptyMp3AndMalformedDurationReportDifferentReasons() {
        for(int ms:List.of(0,-1,dev.limao.cloudvinyl.music.Track.MAX_MS+1,2000)) {
            duration=ms;
            try(var pipe=new AudioPipe()) {
                var result=pipe.prepare(1,true,0,System.nanoTime());
                var error=assertThrows(ExecutionException.class,()->result.get(5,TimeUnit.SECONDS));
                assertEquals(ms==2000?"未读到可播放的 MP3 音频":"音源时长无效，请换一首歌",Music.error(error));
                assertEquals(error.getCause(),pipe.error());
            }
        }
    }
    @Test void partialAudioAfterSuccessfulStartKeepsAnActionableFailure() throws Exception {
        noise();duration=12000;
        try(var pipe=new AudioPipe()) {
            pipe.prepare(1,true,0,System.nanoTime()).get(5,TimeUnit.SECONDS);
            long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while(pipe.error()==null && System.nanoTime()<end) Thread.sleep(5);
            assertEquals("音源提前中断，请重试",Music.error(pipe.error()));
        }
    }
    private void noise() throws Exception {
        Process p;
        try {
            p=new ProcessBuilder("ffmpeg","-loglevel","error","-f","lavfi","-i",
                "anoisesrc=duration=4:sample_rate=44100:amplitude=0.01:seed=973","-ac","2","-f","mp3","pipe:1").start();
        } catch(IOException e){ Assumptions.abort("FFmpeg absent");return; }
        bytes=p.getInputStream().readAllBytes();
        assertEquals(0,p.waitFor());
    }
    @Test void lateJoinUsesMonophonicPositionedPcm() throws Exception {
        noise();
        try(var pipe=new AudioPipe()) {
            pipe.prepare(1,false,300,System.nanoTime()-100_000_000L).get(5, TimeUnit.SECONDS);
            assertTrue(pipe.startMs()>=399);
            assertEquals(1,pipe.getFormat().getChannels());
            assertEquals(44100,pipe.getFormat().getSampleRate());
            assertEquals(16,pipe.getFormat().getSampleSizeInBits());
            assertNotNull(pipe.read(65536));
            assertTrue(pipe.bytesRead()>0);
        }
    }
    @Test void slowNetworkKeepsAllFourVanillaBuffersAliveAndResumesRealPcm() throws Exception {
        noise(); duration=4000;
        var stream=new PipedInputStream(bytes.length);
        paced=stream;
        try(var feed=new PipedOutputStream(stream); var pipe=new AudioPipe()) {
            int split=bytes.length/2;
            feed.write(bytes,0,split);
            feed.flush();
            pipe.prepare(1,true,0,System.nanoTime()).get(5,TimeUnit.SECONDS);
            // Ready means one second ahead. The remaining part of the first
            // half may still be decoding. Wait until it actually needs the
            // withheld input instead of racing a second published PCM page.
            long drained=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while ((stream.available()!=0 || pipe.window.worker.getState()!=Thread.State.WAITING)
                    && System.nanoTime()<drained) Thread.sleep(2);
            assertEquals(0,stream.available());
            assertEquals(Thread.State.WAITING,pipe.window.worker.getState());
            int block=44100*4/4;
            for (int i=0;i<12 && !pipe.stalled();i++)
                assertEquals(block,pipe.read(block*4).remaining());
            assertTrue(pipe.stalled());
            long pcm=pipe.bytesRead(), gap=pipe.underrunMs();
            for (int i=0;i<4;i++) {
                var silent=pipe.read(block*4);
                assertEquals(block,silent.remaining());
                assertEquals(-1,silent.mismatch(java.nio.ByteBuffer.allocate(block)));
            }
            assertEquals(gap+1000,pipe.underrunMs());
            assertEquals(pcm,pipe.bytesRead());
            feed.write(bytes,split,bytes.length-split);
            feed.close();
            long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while (pipe.bytesRead()==pcm && System.nanoTime()<end) {
                Thread.sleep(5);
                pipe.read(block*4);
            }
            assertTrue(pipe.bytesRead()>pcm);
            assertFalse(pipe.stalled());
            assertNull(pipe.error());
        }
    }
    @Test void seekingAndTrialStopAtGrantLength() throws Exception {
        noise(); duration=1250;
        try(var pipe=new AudioPipe()) {
            pipe.prepare(1,true,750,System.nanoTime()).get(5, TimeUnit.SECONDS);
            assertEquals(750,pipe.startMs());
            assertEquals(1250,pipe.lengthMs());
            assertEquals(2,pipe.getFormat().getChannels());
            assertEquals(4,pipe.read(7).remaining());
            for(int i=0;i<30 && pipe.read(65536)!=null;i++) Thread.sleep(1);
            assertEquals(88200,pipe.bytesRead());
            pipe.close();
            assertNull(pipe.read(65536));
        }
    }
}
