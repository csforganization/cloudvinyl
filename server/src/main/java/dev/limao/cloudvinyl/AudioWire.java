package dev.limao.cloudvinyl;

import dev.limao.cloudvinyl.music.AudioRef;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** Media data never passes through the catalog JSON or a jukebox clock packet. */
public final class AudioWire {
    public static final int UP=24*1024, WINDOW=12, DOWN=128*1024;
    public record Begin(int token,long revision,String song,String url) implements CustomPacketPayload {
        public static final Type<Begin> TYPE=new Type<>(CloudVinyl.id("audio_begin"));
        public static final StreamCodec<FriendlyByteBuf,Begin> CODEC=StreamCodec.of(
            (b,p)->{b.writeVarInt(p.token);b.writeVarLong(p.revision);b.writeUtf(p.song,2048);b.writeUtf(p.url,AudioRef.MAX_URL);},
            b->new Begin(b.readVarInt(),b.readVarLong(),b.readUtf(2048),b.readUtf(AudioRef.MAX_URL)));
        @Override public Type<Begin> type() {return TYPE;}
    }
    /** A negative offset cancels a pending upload. */
    public record Put(int token,int offset,byte[] data) implements CustomPacketPayload {
        public static final Type<Put> TYPE=new Type<>(CloudVinyl.id("audio_put"));
        public static final StreamCodec<FriendlyByteBuf,Put> CODEC=StreamCodec.of(
            (b,p)->{b.writeVarInt(p.token);b.writeVarInt(p.offset);b.writeByteArray(p.data);},
            b->new Put(b.readVarInt(),b.readVarInt(),b.readByteArray(UP)));
        @Override public Type<Put> type() {return TYPE;}
    }
    public record Ack(int token,int offset,boolean done,String error) implements CustomPacketPayload {
        public static final Type<Ack> TYPE=new Type<>(CloudVinyl.id("audio_ack"));
        public static final StreamCodec<FriendlyByteBuf,Ack> CODEC=StreamCodec.of(
            (b,p)->{b.writeVarInt(p.token);b.writeVarInt(p.offset);b.writeBoolean(p.done);b.writeUtf(p.error,256);},
            b->new Ack(b.readVarInt(),b.readVarInt(),b.readBoolean(),b.readUtf(256)));
        @Override public Type<Ack> type() {return TYPE;}
    }
    public record Get(int token,String digest,boolean direct,int offset) implements CustomPacketPayload {
        public static final Type<Get> TYPE=new Type<>(CloudVinyl.id("audio_get"));
        public static final StreamCodec<FriendlyByteBuf,Get> CODEC=StreamCodec.of(
            (b,p)->{b.writeVarInt(p.token);b.writeUtf(p.digest,64);b.writeBoolean(p.direct);b.writeVarInt(p.offset);},
            b->new Get(b.readVarInt(),b.readUtf(64),b.readBoolean(),b.readVarInt()));
        @Override public Type<Get> type() {return TYPE;}
    }
    public record Data(int token,int offset,String error,byte[] data) implements CustomPacketPayload {
        public static final Type<Data> TYPE=new Type<>(CloudVinyl.id("audio_data"));
        public static final StreamCodec<FriendlyByteBuf,Data> CODEC=StreamCodec.of(
            (b,p)->{b.writeVarInt(p.token);b.writeVarInt(p.offset);b.writeUtf(p.error,128);b.writeByteArray(p.data);},
            b->new Data(b.readVarInt(),b.readVarInt(),b.readUtf(128),b.readByteArray(DOWN)));
        @Override public Type<Data> type() {return TYPE;}
    }
    static void register() {
        PayloadTypeRegistry.serverboundPlay().register(Begin.TYPE,Begin.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(Put.TYPE,Put.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(Get.TYPE,Get.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Ack.TYPE,Ack.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Data.TYPE,Data.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(Begin.TYPE,(r,c)->AudioStore.begin(c.player(),r));
        ServerPlayNetworking.registerGlobalReceiver(Put.TYPE,(r,c)->AudioStore.put(c.player(),r));
        ServerPlayNetworking.registerGlobalReceiver(Get.TYPE,(r,c)->AudioStore.read(c.player(),r));
        AudioStore.register();
    }
}
