package dev.limao.cloudvinyl;

import dev.limao.cloudvinyl.music.Track;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.FriendlyByteBuf;
import java.util.*;

public final class Wire {
    public record Request(String action, long id, long revision, String value) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(CloudVinyl.id("action"));
        @Override public Type<Request> type() { return TYPE; }
    }
    // A legacy "play" notification takes the same path through the client
    // task queue as a compact mix. Arrival times are strictly process-local.
    public record Reply(String action, String json, long arrivalNanos) implements CustomPacketPayload {
        public Reply(String action,String json) { this(action,json,System.nanoTime()); }
        public static final Type<Reply> TYPE = new Type<>(CloudVinyl.id("reply"));
        @Override public Type<Reply> type() { return TYPE; }
    }
    public record BenchInfo(Track bound,EngraverBlock.Phase phase,int ticks) {}
    public record State(Catalog catalog, boolean operator, long bench, String message, BenchInfo machine) {
        public State(Catalog catalog,boolean operator,long bench,String message) { this(catalog,operator,bench,message,null); }
    }
    public record Playback(String dimension, long pos, Track track, long ticks, long serial, boolean collector, int band) {
        public Playback(String dimension,long pos,Track track,long ticks,long serial,boolean collector) {
            this(dimension,pos,track,ticks,serial,collector,0);
        }
        public Playback(String dimension,long pos,Track track,long ticks,long serial) {
            this(dimension,pos,track,ticks,serial,false);
        }
        Playback standard() { return collector || band!=0 ? new Playback(dimension,pos,track,ticks,serial) : this; }
    }
    /** Negotiated only for starts of tuned discs. A short-lived number
     * identifies one run of a song. No UUID, extra packet or pulse data. */
    public record TunedMix(Mix mix) implements CustomPacketPayload {
        public static final Type<TunedMix> TYPE=new Type<>(CloudVinyl.id("mix_v3"));
        public static final StreamCodec<FriendlyByteBuf,TunedMix> CODEC=StreamCodec.of(
            (buf,p)->p.mix.write(buf,true),buf->new TunedMix(Mix.read(buf,true)));
        @Override public Type<TunedMix> type() {return TYPE;}
    }
    /** Only starts containing non-platform songs negotiate the extended table. */
    public record CustomMix(Mix mix) implements CustomPacketPayload {
        public static final Type<CustomMix> TYPE=new Type<>(CloudVinyl.id("mix_v4"));
        public static final StreamCodec<FriendlyByteBuf,CustomMix> CODEC=StreamCodec.of(
            (buf,p)->p.mix.write(buf,true,true),buf->new CustomMix(Mix.read(buf,true,true)));
        @Override public Type<CustomMix> type() {return TYPE;}
    }
    /** Older clients have a song index but no edition bit. Never send them the new encoding. */
    public record LegacyMix(Mix mix) implements CustomPacketPayload {
        public static final Type<LegacyMix> TYPE = new Type<>(CloudVinyl.id("mix"));
        public static final StreamCodec<FriendlyByteBuf,LegacyMix> CODEC = Mix.CODEC.map(LegacyMix::new,
            old -> new Mix(old.mix.events().stream().map(Playback::standard).toList()));
        @Override public Type<LegacyMix> type() { return TYPE; }
    }
    /**
     * One update per listener, including all simultaneous starts, clock corrections and exits.
     * Only starts carry a dimension and a track. Equal tracks occur once in the packet.
     */
    public record Mix(List<Playback> events, long arrivalNanos) implements CustomPacketPayload {
        // Constructed on decode (or by the integrated server for a local
        // connection). Never transmit or compare clocks from different JVMs.
        public Mix(List<Playback> events) { this(events,System.nanoTime()); }
        public static final Type<Mix> TYPE = new Type<>(CloudVinyl.id("mix_v2"));
        public static final StreamCodec<FriendlyByteBuf,Mix> CODEC = StreamCodec.of(
            (buf,p)->p.write(buf,false),buf->read(buf,false));
        @Override public Type<Mix> type() { return TYPE; }
        private void write(FriendlyByteBuf buf,boolean tuned) { write(buf,tuned,false); }
        private void write(FriendlyByteBuf buf,boolean tuned,boolean custom) {
            var songs = new LinkedHashMap<Track,Integer>();
            String dimension="";
            for (var e:events) if (e.track()!=null) {
                dimension=e.dimension();
                songs.putIfAbsent(e.track(),songs.size()+1);
            }
            buf.writeUtf(dimension,256);
            buf.writeVarInt(songs.size());
            for (var t:songs.keySet()) {
                buf.writeVarLong(t.id());
                buf.writeUtf(t.title(),160); buf.writeUtf(t.artist(),160);
                buf.writeVarInt(t.durationMs());
                if (t.custom()) {
                    if (!custom) throw new IllegalArgumentException("Custom track needs mix_v4");
                    buf.writeUtf(Catalog.JSON.toJson(t.audio()),384);
                }
            }
            buf.writeVarInt(events.size());
            for (var e:events) {
                buf.writeLong(e.pos()); buf.writeVarLong(e.serial());
                buf.writeVarInt(Math.toIntExact(e.ticks()+2));
                // At most 32 track indices. Bit 6 identifies a collector start
                // without enlarging the VarInt or repeating anything on clock pulses.
                int ref=e.track()==null?0:songs.get(e.track()) | (e.collector()?64:0);
                if (tuned && ref!=0) buf.writeVarLong(((long)e.band()<<7)|ref);
                else buf.writeVarInt(ref);
            }
        }
        private static Mix read(FriendlyByteBuf buf,boolean tuned) { return read(buf,tuned,false); }
        private static Mix read(FriendlyByteBuf buf,boolean tuned,boolean custom) {
            String dimension=buf.readUtf(256);
            int count=buf.readVarInt();
            if (count<0 || count>Jukeboxes.NEARBY) throw new IllegalArgumentException("Invalid song table");
            var songs=new Track[count+1];
            for (int i=1;i<=count;i++) {
                long id=buf.readVarLong();
                songs[i]=new Track(id,buf.readUtf(160),buf.readUtf(160),buf.readVarInt(),
                    custom && dev.limao.cloudvinyl.music.AudioRef.reserved(id)?
                        Catalog.JSON.fromJson(buf.readUtf(384),dev.limao.cloudvinyl.music.AudioRef.class):null);
            }
            int n=buf.readVarInt();
            if (n<0 || n>Jukeboxes.NEARBY*2) throw new IllegalArgumentException("Invalid mix size");
            var result=new ArrayList<Playback>(n);
            for (int i=0;i<n;i++) {
                long pos=buf.readLong(),serial=buf.readVarLong(),ticks=(long)buf.readVarInt()-2;
                long word=tuned?buf.readVarLong():buf.readVarInt();
                long band=word>>>7;
                int reference=(int)word&127;
                boolean collector=(reference & 64)!=0;
                int song=reference & ~64;
                if (band>(tuned?Integer.MAX_VALUE:0) || band!=0 && (song==0 || ticks<0) ||
                        collector && song==0 || song>count || ticks< -2 || ticks>Track.MAX_MS/50+20 || serial<0)
                    throw new IllegalArgumentException("Invalid playhead");
                result.add(new Playback(song==0?"":dimension,pos,songs[song],ticks,serial,collector,(int)band));
            }
            return new Mix(List.copyOf(result));
        }
    }

    public static void common() {
        AudioWire.register();
        PayloadTypeRegistry.clientboundPlay().register(CustomMix.TYPE, CustomMix.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Mix.TYPE, Mix.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(TunedMix.TYPE, TunedMix.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(LegacyMix.TYPE, LegacyMix.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(Request.TYPE, StreamCodec.composite(
            ByteBufCodecs.stringUtf8(24), Request::action, ByteBufCodecs.VAR_LONG, Request::id,
            ByteBufCodecs.VAR_LONG, Request::revision, ByteBufCodecs.stringUtf8(2048), Request::value, Request::new));
        PayloadTypeRegistry.clientboundPlay().register(Reply.TYPE, StreamCodec.composite(
            ByteBufCodecs.stringUtf8(24), Reply::action, ByteBufCodecs.stringUtf8(900000), Reply::json, Reply::new));
        ServerPlayNetworking.registerGlobalReceiver(Request.TYPE, (request, ctx) -> Workshop.handle(ctx.player(), request));
    }
    public static void send(ServerPlayer player, String action, Object data) {
        send(player, new Reply(action, Catalog.JSON.toJson(data)));
    }
    public static void send(ServerPlayer player, Reply reply) {
        if (ServerPlayNetworking.canSend(player, Reply.TYPE)) ServerPlayNetworking.send(player, reply);
    }
}
