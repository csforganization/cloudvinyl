package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.music.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class CustomMediaTest {
    @TempDir Path dir;
    @AfterEach void clear() {CustomMedia.clear();}
    private Path encode(String format) throws Exception {
        return encode(format,44100);
    }
    private Path encode(String format,int rate,String... args) throws Exception {
        return encodeSeconds(format,rate,6,args);
    }
    private Path encodeSeconds(String format,int rate,int seconds,String... args) throws Exception {
        Path file=dir.resolve("原始信号."+format);
        var cmd=new ArrayList<>(List.of("ffmpeg","-loglevel","error","-nostdin","-f","lavfi","-i",
            "anoisesrc=duration="+seconds+":sample_rate="+rate+":amplitude=0.03:seed=2321","-ac","2","-threads","1"));
        cmd.addAll(List.of(args));
        if (format.equals("wav")) cmd.addAll(List.of("-c:a","pcm_s24le"));
        cmd.add(file.toString());
        var process=new ProcessBuilder(cmd).inheritIO().start();
        assertEquals(0,process.waitFor());
        return Files.move(file,dir.resolve("unknown.dat"));
    }
    private Path fragmented(String flags) throws Exception {
        return encode("m4a",48000,"-c:a","aac","-movflags","+empty_moov"+flags,
                "-frag_duration","500000","-f","mp4");
    }
    @ParameterizedTest @ValueSource(strings={"","+default_base_moof+dash","+default_base_moof+global_sidx"})
    void fragmentedAacSeeksAcrossPagesWithoutRefetch(String flags) throws Exception {
        var input=fragmented(flags);
        var fetches=new AtomicInteger();
        try (var audio=CustomMedia.inspect(true,"https://audio.example/fragmented",s->{},(url,sink)->{
            fetches.incrementAndGet();
            Files.copy(input,sink);
        })) {
            assertEquals(PlaybackPlan.Codec.M4A,audio.ref().format());
            assertEquals(48000,audio.ref().rate());
            assertEquals(2,audio.ref().channels());
            assertEquals(6000,audio.duration(),50);
            var song=audio.track("分片测试","");
            Files.delete(input);
            try (var session=new AudioSession(song.id(),true,CustomMedia.plan(song,true))) {
                for (int offset:new int[]{0,3100,5650,400,2600})
                    try (var pipe=new AudioPipe().prepare(session,offset,0).get(6,TimeUnit.SECONDS)) {
                        assertEquals(48000,pipe.getFormat().getSampleRate());
                        assertTrue(pipe.read(32768).remaining()>8192);
                        assertNull(pipe.error());
                    }
            }
            assertEquals(1,fetches.get());
        }
    }
    private static void rejectAac(Path file,byte[] data) throws Exception {
        Files.write(file,data);
        assertThrows(Music.PlaybackError.class,()->CustomMedia.inspect(false,file.toString(),s->{}));
    }
    @Test @Timeout(18) void sharedSnapshotRollsPcmPagesThenRewindsWithoutRefetch() throws Exception {
        Path file=encodeSeconds("m4a",48000,18,"-c:a","aac","-movflags","+empty_moov+default_base_moof+dash",
                "-frag_duration","500000","-f","mp4");
        var fetches=new AtomicInteger();
        try (var audio=CustomMedia.inspect(true,"https://audio.example/fixture",s->{},(url,sink)->{
            fetches.incrementAndGet();
            Files.copy(file,sink);
        })) {
            Files.delete(file);
            var song=audio.track("回放测试","");
            byte[] tail=new byte[4096];
            int at=15000;
            try (var session=new AudioSession(song.id(),true,CustomMedia.plan(song,true))) {
                byte[] prefix=new byte[4096];
                try (var a=new AudioPipe().prepare(session,0,0).get(5,TimeUnit.SECONDS);
                     var b=new AudioPipe().prepare(session,0,0).get(5,TimeUnit.SECONDS)) {
                    assertSame(a.window,b.window);
                    var left=ByteBuffer.allocate(32768);
                    var right=ByteBuffer.allocate(32768);
                    while (true) {
                        boolean ended=a.window.ended;
                        a.window.copy(a,left.clear());
                        if (left.position()==0) {
                            if (ended) break;
                            Thread.sleep(1);
                            continue;
                        }
                        if (b.cursor==0) left.get(0,prefix);
                        int pos=(int)((at*48L-b.cursor)*4);
                        int first=Math.max(0,pos),end=Math.min(left.position(),pos+tail.length);
                        if (first<end) left.get(first,tail,first-pos,end-first);
                        b.window.copy(b,right.clear().limit(left.position()));
                        assertEquals(left.flip(),right.flip());
                    }
                    assertNull(a.error());
                    assertNull(b.error());
                    assertEquals(18000,a.cursor*1000L/48000,50);
                    assertEquals(a.cursor,b.cursor);
                    assertTrue(session.bufferedBytes()<=EncodedAudio.PAGE);
                }
                try (var rewind=new AudioPipe().prepare(session,0,0).get(5,TimeUnit.SECONDS)) {
                    assertEquals(ByteBuffer.wrap(prefix),rewind.read(prefix.length));
                }
            }
            // A fresh playhead should reuse the checked fragment index, start
            // after byte zero and produce the same PCM as continuous playback.
            try (var later=new AudioSession(song.id(),true,CustomMedia.plan(song,true));
                 var pipe=new AudioPipe().prepare(later,at,0).get(5,TimeUnit.SECONDS)) {
                var zero=new EncodedAudio.Mark(0,0,0);
                assertTrue(pipe.window.feed.index().before(at-500,zero).offset()>0);
                assertEquals(ByteBuffer.wrap(tail),pipe.read(tail.length));
            }
            assertEquals(1,fetches.get());
        }
    }
    @Test void fragmentedAacRejectsIncompleteAndInconsistentPages() throws Exception {
        Path file=fragmented("+default_base_moof+global_sidx");
        byte[] bytes=Files.readAllBytes(file);
        String boxes=new String(bytes,StandardCharsets.ISO_8859_1);
        int lastFragment=boxes.lastIndexOf("moof")-4;
        int lastPayload=boxes.lastIndexOf("mdat")+4;
        int run=boxes.indexOf("trun",lastFragment)+4;
        assertTrue(boxes.indexOf("sidx")>0 && lastFragment>boxes.indexOf("moof") &&
                run>lastFragment && lastPayload>run+12);
        // Even a complete previous mdat is too short for the advertised global sidx.
        for (int cut:new int[]{lastFragment,lastFragment+12,lastPayload+11})
            rejectAac(file,Arrays.copyOf(bytes,cut));
        // Sample count outside the budget, then an offset pointing into moof.
        rejectAac(file,ByteBuffer.wrap(bytes.clone()).putInt(run+4,Integer.MAX_VALUE).array());
        rejectAac(file,ByteBuffer.wrap(bytes.clone()).putInt(run+8,0).array());
        // Preserve every box and packet length. A damaged final payload must
        // fail real AAC synthesis even after a long sequence of valid packets.
        byte[] corrupt=bytes.clone();
        int payloadEnd=lastPayload-8+ByteBuffer.wrap(bytes).getInt(lastPayload-8);
        Arrays.fill(corrupt,lastPayload,payloadEnd,(byte)0xff);
        rejectAac(file,corrupt);
        // A trailing fragment without its media data is also invalid without a global index.
        int index=boxes.indexOf("sidx");
        ByteBuffer.wrap(bytes).putInt(index,AudioIndex.tag("free"));
        rejectAac(file,Arrays.copyOf(bytes,lastPayload-8));
        rejectAac(file,Arrays.copyOf(bytes,lastPayload+11));
    }
    @ParameterizedTest @ValueSource(strings={"mp3","m4a","ogg","wav","flac"})
    void realDecoderChecksNamedSnapshotsAndPreviewSeeks(String ext) throws Exception {
        Path input=encode(ext);
        try (var audio=CustomMedia.inspect(false,input.toString(),s->{})) {
            var ref=audio.ref();
            assertEquals(44100,ref.rate());
            assertEquals(2,ref.channels());
            assertEquals(ext.toUpperCase(Locale.ROOT),ref.format().name());
            assertEquals(6000,audio.duration(),50);
            assertThrows(IllegalArgumentException.class,()->audio.track(" ",""));
            var song=audio.track("演出测试","云胶");
            assertFalse(ref.direct());
            assertTrue(audio.link().isEmpty());
            var original=Files.readAllBytes(input);
            Files.delete(input);
            try (var stream=audio.open(1024)) {assertArrayEquals(Arrays.copyOfRange(original,1024,original.length),stream.readAllBytes());}
            try (var session=new AudioSession(song.id(),true,CustomMedia.plan(song,true))) {
                for (int offset:new int[]{0,4150,450}) try (var pipe=new AudioPipe().prepare(session,offset,0).get(6,TimeUnit.SECONDS)) {
                    assertEquals(2,pipe.getFormat().getChannels());
                    assertTrue(pipe.read(32768).remaining()>8192);
                    assertNull(pipe.error());
                }
            }
        }
    }
    @Test void onePublicFetchCoversValidationAndBothEditions() throws Exception {
        var file=encode("mp3");
        var calls=new AtomicInteger();
        try (var audio=CustomMedia.inspect(true,"https://audio.example/file",s->{},(url,sink)->{
            calls.incrementAndGet();Files.copy(file,sink);
        })) {
            assertTrue(audio.ref().direct());
            var song=audio.track("上传校验","测试");
            for (boolean premium:new boolean[]{false,true}) {
                var reader=CustomMedia.plan(song,true).select(premium).reader();
                for (int offset:new int[]{0,8401,500}) try(var data=reader.at(offset).data()) {
                    assertEquals(Files.size(file)-offset,data.readAllBytes().length);
                }
            }
            assertEquals(1,calls.get());
        }
    }
    private static AudioRef direct(byte[] data) throws Exception {
        new Random(50342).nextBytes(data);
        String digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        return new AudioRef(AudioRef.Origin.DIRECT,digest,PlaybackPlan.Codec.MP3,data.length,44100,2);
    }
    @Test @Timeout(10) void boundedReadAheadReusesPausedTransferThenReleasesIt() throws Exception {
        byte[] data=new byte[2<<20];
        var ref=direct(data);
        long epoch=AudioClient.epoch();
        var calls=new AtomicInteger();
        var written=new AtomicInteger();
        var prefetched=new CountDownLatch(1);
        var stopped=new CountDownLatch(1);
        CustomMedia.DirectSource source=(offset,sink)->{
            if (calls.incrementAndGet()==2) {
                assertEquals(written.get(),offset);
                sink.write(data,offset,data.length-offset);
                return;
            }
            assertEquals(0,offset);
            try {
                for (int i=0;i<data.length;i+=8192) {
                    sink.write(data,i,8192);
                    if (written.addAndGet(8192)>=256*1024) prefetched.countDown();
                }
            } finally {stopped.countDown();}
        };
        try (var in=CustomMedia.open(ref,0,epoch,source)) {
            assertEquals(data[0]&255,in.read());
            assertTrue(prefetched.await(3,TimeUnit.SECONDS));
            assertFalse(stopped.await(100,TimeUnit.MILLISECONDS));
            assertEquals(256*1024,written.get());
        }
        try (var later=CustomMedia.open(ref,450123,epoch,source);
             var earlier=CustomMedia.open(ref,32001,epoch,source)) {
            assertArrayEquals(Arrays.copyOfRange(data,450123,450205),later.readNBytes(82));
            assertEquals(data[32001]&255,earlier.read());
            assertEquals(1,calls.get());
        }
        assertTrue(stopped.await(5,TimeUnit.SECONDS));
        assertTrue(written.get()<=450205+256*1024+8192);
        try (var cached=CustomMedia.open(ref,0,epoch,source)) {
            assertArrayEquals(Arrays.copyOf(data,96000),cached.readNBytes(96000));
            assertEquals(1,calls.get());
            assertArrayEquals(Arrays.copyOfRange(data,96000,data.length),cached.readAllBytes());
            assertEquals(2,calls.get());
        }
    }
    @Test @Timeout(10) void changedContentIsRejectedAndSuccessfulRetryIsShared() throws Exception {
        byte[] data=new byte[402123];
        var ref=direct(data);
        var calls=new AtomicInteger();
        long epoch=AudioClient.epoch();
        CustomMedia.DirectSource source=(offset,sink)->{
            int run=calls.incrementAndGet();
            if (run==1) sink.write(new byte[data.length]);
            else if (run==2) sink.write(data,0,data.length-1);
            else sink.write(data);
        };
        for (int i=0;i<2;i++) try (var in=CustomMedia.open(ref,0,epoch,source)) {
            assertThrows(IllegalArgumentException.class,in::readAllBytes);
        }
        try (var in=CustomMedia.open(ref,0,epoch,source)) {assertArrayEquals(data,in.readAllBytes());}
        try (var tail=CustomMedia.open(ref,data.length-15,epoch,source)) {
            assertArrayEquals(Arrays.copyOfRange(data,data.length-15,data.length),tail.readAllBytes());
        }
        assertEquals(3,calls.get());
    }
    @Test @Timeout(8) void disconnectStopsBlockedWriterAndRetiresSharedReaders() throws Exception {
        byte[] data=new byte[1<<20];
        var ref=direct(data);
        var stopped=new CountDownLatch(1);
        var started=new CountDownLatch(1);
        CustomMedia.DirectSource source=(offset,sink)->{
            try {
                started.countDown();
                for (int i=0;i<data.length;i+=8192) sink.write(data,i,8192);
            } finally {stopped.countDown();}
        };
        try (var in=CustomMedia.open(ref,0,AudioClient.epoch(),source)) {
            assertTrue(started.await(2,TimeUnit.SECONDS));
            CustomMedia.clear();
            assertTrue(stopped.await(2,TimeUnit.SECONDS));
            assertThrows(InterruptedIOException.class,in::read);
        }
    }
    @Test void rejectsTruncatedAndHtmlBeforePublishing() throws Exception {
        Path file=encode("flac");
        try (var raf=new RandomAccessFile(file.toFile(),"rw")) {raf.setLength(raf.length()/2);}
        assertThrows(Exception.class,()->CustomMedia.inspect(false,file.toString(),s->{}));
        Files.writeString(file,"<html>File is unavailable. Login required.</html>");
        assertThrows(Music.PlaybackError.class,()->CustomMedia.inspect(false,file.toString(),s->{}));
    }
    @Test void onlyPublicAddressesAndBoundedLinks() throws Exception {
        for (var ip:List.of("127.0.0.1","10.4.0.1","0.0.0.0","169.254.169.254","172.31.0.2","100.64.0.2","192.168.0.1",
                "::1","2001:db8::1","fc00::10","fe80::1","::ffff:127.0.0.1","224.0.0.3"))
            assertFalse(DirectAudio.publicAddress(InetAddress.getByName(ip)),ip);
        assertTrue(DirectAudio.publicAddress(InetAddress.getByName("8.8.8.8")));
        for (String bad:List.of("file:///music.mp3","https://name:pwd@example.org/track","http://localhost/","ftp://host.test/x","https://bad host"))
            assertThrows(IllegalArgumentException.class,()->AudioRef.publicUri(bad));
    }
    private static Socket response(String text) {
        return new Socket() {
            @Override public InputStream getInputStream() {return new ByteArrayInputStream(text.getBytes(StandardCharsets.US_ASCII));}
            @Override public OutputStream getOutputStream() {return OutputStream.nullOutputStream();}
        };
    }
    @Test void exactRangeResumesAndNonRangeHostSkipsPrefixOnce() throws Exception {
        for (var reply:List.of("206 Partial Content\r\nContent-Range: bytes 3-5/6\r\nContent-Length: 3\r\n\r\ndef",
                               "200 OK\r\nContent-Length: 6\r\n\r\nabcdef")) {
            var request=new ByteArrayOutputStream();
            var data=new ByteArrayOutputStream();
            DirectAudio.fetch("https://audio.example/song",data,3,6,uri->new Socket() {
                @Override public InputStream getInputStream() {
                    return new ByteArrayInputStream(("HTTP/1.1 "+reply).getBytes(StandardCharsets.US_ASCII));
                }
                @Override public OutputStream getOutputStream() {return request;}
            });
            assertTrue(request.toString().contains("\r\nRange: bytes=3-\r\n"));
            assertEquals("def",data.toString());
        }
        for (var range:List.of("bytes 2-5/6","bytes 3-5/7","bytes 3-4/6","")) {
            assertThrows(IOException.class,()->DirectAudio.fetch("https://audio.example/song",OutputStream.nullOutputStream(),
                3,6,uri->response("HTTP/1.1 206 Partial Content\r\nContent-Range: "+range+"\r\nContent-Length: 3\r\n\r\ndef")));
        }
    }
    @Test void verifiedRedirectChunkedAndInvalidResponses() throws Exception {
        var out=new ByteArrayOutputStream();
        var seen=new ArrayList<String>();
        DirectAudio.fetch("https://audio.example/song",out,uri->{
            seen.add(uri.toString());
            if (seen.size()==1) return response("HTTP/1.1 302 Found\r\nLocation: /asset\r\n\r\n");
            return response("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nabc\r\n3\r\ndef\r\n0\r\n\r\n");
        });
        assertEquals("abcdef",out.toString());
        assertEquals(List.of("https://audio.example/song","https://audio.example/asset"),seen);
        for (var text:List.of("200 OK\r\nContent-Length: 4\r\n\r\nab","200 OK\r\nContent-Type: text/html\r\n\r\nbody",
                "401 Unauthorized\r\n\r\nbad","302 Found\r\nLocation: http://audio.example/leak\r\n\r\n",
                "302 Found\r\nLocation: file:///tmp/music.mp3\r\n\r\n"))
            assertThrows(Exception.class,()->DirectAudio.fetch("https://audio.example/song",out,uri->response("HTTP/1.1 "+text)));
    }
}
