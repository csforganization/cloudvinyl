package dev.limao.cloudvinyl;

import com.mojang.serialization.JsonOps;
import dev.limao.cloudvinyl.music.*;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AudioFilesTest {
    @TempDir Path root;
    private static final byte[] CONTENT=new byte[AudioWire.DOWN+71];
    static {new Random(43).nextBytes(CONTENT);}
    private static final String HASH=HexFormat.of().formatHex(AudioFiles.sha256().digest(CONTENT));
    private static final AudioRef FILE=new AudioRef(AudioRef.Origin.FILE,HASH,PlaybackPlan.Codec.WAV,CONTENT.length,44100,2);
    private static final AudioRef DIRECT=new AudioRef(AudioRef.Origin.DIRECT,HASH,PlaybackPlan.Codec.WAV,CONTENT.length,44100,2);
    private static final String A="https://one.example/a", B="https://two.example/b";
    private static void transfer(AudioFiles.Upload u,byte[] bytes) throws IOException {
        for(int offset=0;offset<bytes.length;offset+=AudioWire.UP) {
            int end=Math.min(bytes.length,offset+AudioWire.UP);
            assertEquals(end==bytes.length,u.append(offset,Arrays.copyOfRange(bytes,offset,end)));
        }
    }
    private static String url(AudioFiles f) throws IOException {return new String(f.read(HASH,true,0),StandardCharsets.US_ASCII);}
    @Test void pendingReplacementIsPrivateAndFailedSaveRestoresOriginal() throws IOException {
        var files=new AudioFiles(root);
        try(var u=files.new Upload(DIRECT)) {
            assertTrue(u.open(A,0,0));
            u.commit();
            assertThrows(NoSuchFileException.class,()->url(files));
            u.confirm();
            assertEquals(A,url(files));
        }
        try(var u=files.new Upload(DIRECT)) {
            assertTrue(u.open(B,0,0));
            u.commit();
            assertEquals(A,url(files));
            try(var other=files.new Upload(DIRECT)) {
                other.open(A,0,0);
                assertThrows(IllegalArgumentException.class,other::commit);
            }
        }
        assertEquals(A,url(files));
        try(var u=files.new Upload(DIRECT)) {
            u.open(B,0,0);
            u.commit();
            u.confirm();
        }
        assertEquals(B,url(files));
        try(var entries=Files.list(root)) {assertEquals(1,entries.count());}
    }
    @Test void fileQuotaOrderDigestExpiryAndAbort() throws IOException {
        var files=new AudioFiles(root);
        try(var u=files.new Upload(FILE)) {
            assertThrows(IllegalArgumentException.class,()->u.open("",CONTENT.length,CONTENT.length-1));
        }
        try(var u=files.new Upload(FILE)) {
            assertFalse(u.open("",CONTENT.length,CONTENT.length));
            assertThrows(IllegalArgumentException.class,()->u.append(1,new byte[AudioWire.UP]));
            assertThrows(IllegalStateException.class,u::commit);
            byte[] bad=CONTENT.clone();
            bad[20]^=1;
            assertThrows(IllegalArgumentException.class,()->transfer(u,bad));
            assertThrows(IllegalStateException.class,u::commit);
        }
        try(var u=files.new Upload(FILE)) {
            u.open("",CONTENT.length,CONTENT.length);
            transfer(u,CONTENT);
            u.commit();
            assertFalse(files.exists(FILE));
        }
        assertFalse(files.exists(FILE));
        Files.write(root.resolve("upload-interrupted.part"),CONTENT);
        files.clean();
        try(var entries=Files.list(root)) {assertEquals(0,entries.count());}
    }
    @Test void duplicateFileReusesStorageAndSparseTailIsExact() throws IOException {
        var files=new AudioFiles(root);
        try(var u=files.new Upload(FILE)) {
            u.open("",CONTENT.length,CONTENT.length);
            transfer(u,CONTENT);u.commit();u.confirm();
        }
        try(var u=files.new Upload(FILE)) {
            assertTrue(u.open("",CONTENT.length,CONTENT.length));
            u.commit();u.confirm();
        }
        assertArrayEquals(Arrays.copyOfRange(CONTENT,0,AudioWire.DOWN),files.read(HASH,false,0));
        assertArrayEquals(Arrays.copyOfRange(CONTENT,AudioWire.DOWN,CONTENT.length),files.read(HASH,false,AudioWire.DOWN));
        assertThrows(IllegalArgumentException.class,()->files.read(HASH,false,1));
        assertThrows(EOFException.class,()->files.read(HASH,false,2*AudioWire.DOWN));
        Files.move(root.resolve(HASH+".audio"),root.resolve(HASH+".audio.previous"));
        files.clean();
        assertTrue(files.exists(FILE));
    }
    @Test void persistentComponentsAndPacketTableRemainCompatible() {
        var old=new Track(52,"旧唱片","演出",19311);
        var file=FILE.track("夜色","测试",3000);
        var direct=DIRECT.track("光束","测试",3000);
        assertNotEquals(file.id(),direct.id());
        for(var track:List.of(old,file,direct)) {
            var json=Track.CODEC.encodeStart(JsonOps.INSTANCE,track).getOrThrow();
            assertEquals(track.custom(),json.getAsJsonObject().has("audio"));
            assertEquals(track,Track.CODEC.parse(JsonOps.INSTANCE,json).getOrThrow());
            assertEquals(track,Catalog.JSON.fromJson(Catalog.JSON.toJson(track),Track.class));
        }
        var events=new ArrayList<Wire.Playback>();
        for(var t:List.of(file,file,direct,old)) events.add(new Wire.Playback("minecraft:overworld",events.size(),t,60,53,true,19));
        events.add(new Wire.Playback("",41,null,-1,3));
        var buf=new FriendlyByteBuf(Unpooled.buffer());
        try {
            Wire.CustomMix.CODEC.encode(buf,new Wire.CustomMix(new Wire.Mix(events)));
            assertEquals(events,Wire.CustomMix.CODEC.decode(buf).mix().events());
            assertEquals(0,buf.readableBytes());
            assertThrows(IllegalArgumentException.class,()->Wire.Mix.CODEC.encode(buf,new Wire.Mix(events)));
        } finally {buf.release();}
    }
    @Test void playerEngravingRequiresMembershipAndIndependentPermission() {
        var c=new Catalog();
        var x=FILE.track("文件","测试",3200);
        var y=DIRECT.track("外链","测试",3200);
        c.addCustom(x);c.addCustom(y);
        assertFalse(c.accepts(x)||c.accepts(y));
        c.allowFileEngraving=true;
        assertTrue(c.accepts(x));
        assertFalse(c.accepts(y));
        c.allowFileEngraving=false;
        c.allowDirectEngraving=true;
        assertFalse(c.accepts(x));
        assertTrue(c.accepts(y));
        c.deny.add(y.id());
        assertFalse(c.accepts(y));
        c.deny.clear();c.collection.put(y.id(),y);
        c.custom.remove(y.id());
        assertFalse(c.accepts(y));
        assertEquals(y,c.findCustom(y.id()));
        assertThrows(IllegalArgumentException.class,()->new Track(y.id(),"t","a",3000));
    }
}
