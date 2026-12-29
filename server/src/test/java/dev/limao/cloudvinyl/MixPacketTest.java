package dev.limao.cloudvinyl;

import dev.limao.cloudvinyl.music.Track;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class MixPacketTest {
    private static final Track SONG=new Track(900001,"松林夜航","青苔电台",165000);
    private static final String LEVEL="minecraft:overworld";
    private static int roundTrip(List<Wire.Playback> items) {
        var packet=new Wire.Mix(items);
        var buf=new FriendlyByteBuf(Unpooled.buffer());
        try {
            Wire.Mix.CODEC.encode(buf,packet);
            int n=buf.readableBytes();
            assertEquals(packet.events(),Wire.Mix.CODEC.decode(buf).events());
            assertEquals(0,buf.readableBytes());
            return n;
        } finally { buf.release(); }
    }
    @Test void localArrivalUsesTheReceivingClockAndDoesNotChangeTheWireFormat() {
        var event=new Wire.Playback("",0,null,100,4);
        var buf=new FriendlyByteBuf(Unpooled.buffer());
        var control=new FriendlyByteBuf(Unpooled.buffer());
        try {
            Wire.Mix.CODEC.encode(buf,new Wire.Mix(List.of(event),Long.MIN_VALUE));
            Wire.Mix.CODEC.encode(control,new Wire.Mix(List.of(event),Long.MAX_VALUE));
            assertEquals(control,buf);
            // Empty dimension, no songs, one event, position and three single-byte VarInts.
            assertEquals(14,buf.readableBytes());
            long before=System.nanoTime();
            var decoded=Wire.Mix.CODEC.decode(buf);
            assertTrue(decoded.arrivalNanos()>=before && decoded.arrivalNanos()<=System.nanoTime());
            assertEquals(List.of(event),decoded.events());
        } finally {buf.release();control.release();}
    }
    @Test void deduplicatesEqualTracksAndOmitsMetadataFromTimingAndStops() {
        var starts=new ArrayList<Wire.Playback>();
        var progress=new ArrayList<Wire.Playback>();
        int json=0;
        for (int i=0;i<7;i++) {
            var first=new Wire.Playback(LEVEL,1234567890000L+i,SONG,0,i+1);
            starts.add(first);
            progress.add(new Wire.Playback("",first.pos(),null,500,i+1));
            json+=Catalog.JSON.toJson(new Wire.Playback(LEVEL,first.pos(),SONG,500,i+1)).getBytes(StandardCharsets.UTF_8).length;
        }
        int start=roundTrip(starts), tick=roundTrip(progress);
        assertTrue(start<roundTrip(starts.subList(0,1))+100);
        assertTrue(tick<start && tick*10<json);
        System.out.println("Seven boxes: previous JSON="+json+", start="+start+", timing="+tick);
        roundTrip(List.of(new Wire.Playback("",-10,null,-1,1),new Wire.Playback("",-10,null,-2,2),
            new Wire.Playback(LEVEL,-10,new Track(2,"另一首","歌手",70000),300,3)));
    }
    @Test void editionsShareTheTrackTableAndOlderClientsSeeTheExistingShape() {
        var first=new Wire.Playback(LEVEL,1,SONG,0,1);
        var second=new Wire.Playback(LEVEL,2,SONG,0,2,true);
        assertEquals(roundTrip(List.of(first,second.standard())),roundTrip(List.of(first,second)));
        var buf=new FriendlyByteBuf(Unpooled.buffer());
        try {
            Wire.LegacyMix.CODEC.encode(buf,new Wire.LegacyMix(new Wire.Mix(List.of(first,second))));
            assertEquals(List.of(first,second.standard()),Wire.LegacyMix.CODEC.decode(buf).mix().events());
            assertEquals(0,buf.readableBytes());
        } finally { buf.release(); }
    }
    @Test void rejectsOversizedBatchBeforeAllocatingEntries() {
        var buf=new FriendlyByteBuf(Unpooled.buffer());
        try {
            buf.writeUtf(LEVEL);buf.writeVarInt(1000000);
            assertThrows(IllegalArgumentException.class,()->Wire.Mix.CODEC.decode(buf));
        } finally { buf.release(); }
    }
    @Test void onlyTunedStartsCarryAClockAndOldClientsKeepTheirEdition() {
        var items=new ArrayList<Wire.Playback>();
        for (int i=0;i<32;i++) items.add(new Wire.Playback(LEVEL,i,SONG,i,300+i,i%2==0,i<30?2:i==30?Integer.MAX_VALUE:0));
        items.add(new Wire.Playback("",35,null,500,199));
        items.add(new Wire.Playback("",36,null,-1,200));
        var packet=new Wire.Mix(items);
        var buf=new FriendlyByteBuf(Unpooled.buffer());
        try {
            Wire.TunedMix.CODEC.encode(buf,new Wire.TunedMix(packet));
            int size=buf.readableBytes();
            assertEquals(items,Wire.TunedMix.CODEC.decode(buf).mix().events());
            assertEquals(0,buf.readableBytes());
            Wire.Mix.CODEC.encode(buf,packet);
            assertEquals(30+5,size-buf.readableBytes());
            var v2=Wire.Mix.CODEC.decode(buf);
            assertEquals(items.stream().map(e->new Wire.Playback(e.dimension(),e.pos(),e.track(),
                e.ticks(),e.serial(),e.collector())).toList(),v2.events());
            Wire.LegacyMix.CODEC.encode(buf,new Wire.LegacyMix(packet));
            assertEquals(items.stream().map(Wire.Playback::standard).toList(),Wire.LegacyMix.CODEC.decode(buf).mix().events());
            assertEquals(0,buf.readableBytes());
        } finally {buf.release();}
    }
    @Test void rejectsTunedClocksWithoutASongOrWithExcessBits() {
        for (long word:new long[]{128,1L<<38,-1L,64,65,129}) {
            var buf=new FriendlyByteBuf(Unpooled.buffer());
            try {
                buf.writeUtf("");buf.writeVarInt(0);buf.writeVarInt(1);
                buf.writeLong(25);buf.writeVarLong(15);buf.writeVarInt(20);buf.writeVarLong(word);
                assertThrows(IllegalArgumentException.class,()->Wire.TunedMix.CODEC.decode(buf));
            } finally {buf.release();}
        }
    }
}
