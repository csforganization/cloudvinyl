package dev.limao.cloudvinyl;

import dev.limao.cloudvinyl.music.Track;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import java.util.*;

/** Vanilla owns elapsed ticks, save/load, redstone and particles. Only timing and metadata travel. */
public final class Jukeboxes {
    private static final Map<JukeboxBlockEntity,Session> ACTIVE = new IdentityHashMap<>();
    private record Audience(ServerLevel level, Vec3 position, Set<Session> nearby) {}
    private record Ranked(Session session,double score) {}
    private static final Map<ServerPlayer,Audience> HEARD = new IdentityHashMap<>();
    private record Location(ServerLevel level,BlockPos pos) {}
    private static final LinkedHashMap<Location,Session> DORMANT=new LinkedHashMap<>();
    public static final int RANGE = 64;
    public static final int NEARBY = 32;
    private static long nextSerial;
    private static boolean changed,rewound;
    // A round trip may finish before the next 5-tick audience scan, at the
    // exact same coordinates. The client has already discarded its descriptors
    // on transfer and needs a full start, even if the serial has not changed.
    static void changedLevel(ServerPlayer player) { HEARD.remove(player); }
    private static final class Session {
        final Track track;
        final Disc original;
        final boolean collector;
        final long serial=++nextSerial;
        final ServerLevel level;
        final BlockPos pos;
        final Vec3 center;
        int lastTick,band;
        long ticks;
        boolean ended,repeat;
        Session(Disc disc, ServerLevel level, BlockPos pos,int period) {
            original=disc;
            var t=disc.track();
            // Older pressings can have a different duration. Only the clock
            // comes from the master. A custom disc still needs its AudioRef.
            this.track=period==t.ticks()?t:new Track(t.id(),t.title(),t.artist(),period*50,t.audio());
            collector=disc.collector();
            this.level=level;
            this.pos=pos;
            center=Vec3.atCenterOf(pos);
        }
        boolean stillInserted(JukeboxBlockEntity box) {
            var stack=box.getTheItem();
            return original.stamp().receiver()
                ?original.stamp().channel().orElseThrow().equals(Receiver.channel(stack))
                :Disc.read(stack)==original;
        }
        Wire.Playback event(long elapsed, boolean initial) {
            return new Wire.Playback(initial ? level.dimension().identifier().toString() : "",
                pos.asLong(),initial ? track : null,elapsed,serial,initial && collector,initial && elapsed>=0?band:0);
        }
    }
    public static void observe(ServerLevel level, BlockState state, JukeboxBlockEntity box) {
        var player=box.getSongPlayer();
        if (!player.isPlaying()) return;
        var disc=Disc.read(box.getTheItem());
        if (disc==null) {
            if (box.getTheItem().getItem()==CloudVinyl.RECORD) player.stop(level,state);
            return;
        }
        long ticks=ChannelClocks.align(level,state,box,disc,player.getTicksSinceSongStarted());
        if (ticks<0) return;
        if (disc.stamp().channel().isEmpty() && ticks>=disc.track().ticks()+20L) {
            player.stop(level,state);
            return;
        }
        track(level,box,disc,ticks,ChannelClocks.period(box,disc),ChannelClocks.run(box));
    }
    // A stop and re-insertion may both occur between audience updates.
    static void discardChangedControl(JukeboxBlockEntity box) {
        var old=ACTIVE.get(box);
        if (old!=null && old.original.stamp().role()!=Stamp.Role.NONE &&
                (!box.getSongPlayer().isPlaying() || !old.stillInserted(box))) {
            ACTIVE.remove(box);
            old.ended=changed=true;
        }
    }
    static void track(ServerLevel level,JukeboxBlockEntity box,Disc disc,long ticks,int period,int run) {
        var session=ACTIVE.get(box);
        boolean looping=session!=null && (ticks<session.ticks || run!=0 && session.band!=run)
            && session.original.equals(disc) && session.track.ticks()==period
            && (disc.stamp().loop() || disc.stamp().channel().isPresent());
        if (looping) {
            // Keep the serial so the client can reuse the existing authorized response.
            session.repeat=true;
            rewound=changed=true;
        } else if (session==null || !session.original.equals(disc) || ticks<session.ticks || session.track.ticks()!=period) {
            if (session!=null) session.ended=true;
            var resume=DORMANT.remove(new Location(level,box.getBlockPos()));
            if (resume!=null && resume.original.equals(disc) && resume.track.ticks()==period
                && (disc.stamp().role()==Stamp.Role.NONE || resume.band==run) && ticks>0 && ticks>=resume.ticks
                && ticks-resume.ticks<=3 && level.getServer().getTickCount()-resume.lastTick<=160) session=resume;
            else session=new Session(disc,level,box.getBlockPos(),period);
            ACTIVE.put(box,session);
            changed=true;
        }
        if (session.ticks<session.track.ticks() && ticks>=session.track.ticks()) changed=true;
        session.band=run;
        session.ticks=ticks;
        session.lastTick=level.getServer().getTickCount();
    }

    private static Set<Session> select(ServerPlayer player,Set<Session> previous) {
        var near=new ArrayList<Session>();
        for (var s:ACTIVE.values()) {
            if (s.level==player.level() && s.ticks<s.track.ticks() && player.distanceToSqr(s.center)<=RANGE*RANGE)
                near.add(s);
        }
        if (near.size()>NEARBY) {
            // Compute each priority once. A small margin keeps the last slots
            // from swapping on every step along an equidistant row.
            var ranked=new ArrayList<Ranked>(near.size());
            for (var s:near)
                ranked.add(new Ranked(s,Math.sqrt(player.distanceToSqr(s.center))-(previous.contains(s)?1.5:0)));
            ranked.sort(Comparator.comparingDouble(Ranked::score).thenComparingLong(r -> r.session.serial));
            var songs=new HashSet<Long>();
            var selected=new LinkedHashSet<Session>();
            for (var r:ranked) {
                var s=r.session;
                if (songs.add(s.track.id())) selected.add(s);
                if (selected.size()==NEARBY) break;
            }
            for (var r:ranked) {
                if (selected.size()==NEARBY) break;
                selected.add(r.session);
            }
            return selected.equals(previous)?previous:selected;
        }
        return previous.size()==near.size() && previous.containsAll(near)?previous:new LinkedHashSet<>(near);
    }

    private static void sync(ServerPlayer player, boolean pulse, boolean refresh) {
        var saved=HEARD.get(player);
        var previous=saved==null?Set.<Session>of():saved.nearby;
        var current=previous;
        // Session clocks advance in place. Stationary listeners, including
        // those hearing nothing, do not need another range scan or sort.
        if (refresh || saved==null || saved.level!=player.level() || !saved.position.equals(player.position())) {
            current=select(player,previous);
            HEARD.put(player,new Audience(player.level(),player.position(),current));
        }
        if (!rewound && current==previous && (!pulse || current.isEmpty())) return;
        boolean editions=ServerPlayNetworking.canSend(player,Wire.Mix.TYPE);
        boolean compact=editions || ServerPlayNetworking.canSend(player,Wire.LegacyMix.TYPE);
        var events=new ArrayList<Wire.Playback>();
        for (var s:previous) if (!current.contains(s)) {
            // A quick step across the radius may resume this serial. Ejects never do.
            boolean suspended=!s.ended && player.level()==s.level && s.ticks<s.track.ticks();
            events.add(s.event(suspended && compact ? -2 : -1,!compact));
        }
        boolean tuned=false;
        for (var s:current) {
            boolean start=s.repeat || !previous.contains(s);
            tuned|=start && s.band!=0;
            if (start || pulse) events.add(s.event(s.ticks,start || !compact));
        }
        if (events.isEmpty()) return;
        if (events.stream().anyMatch(e->e.track()!=null && e.track().custom())) {
            if (ServerPlayNetworking.canSend(player,Wire.CustomMix.TYPE)) {
                ServerPlayNetworking.send(player,new Wire.CustomMix(new Wire.Mix(List.copyOf(events))));
                return;
            }
            events.removeIf(e->e.track()!=null && e.track().custom());
            if (events.isEmpty()) return;
        }
        if (tuned && ServerPlayNetworking.canSend(player,Wire.TunedMix.TYPE))
            ServerPlayNetworking.send(player,new Wire.TunedMix(new Wire.Mix(List.copyOf(events))));
        else if (editions) ServerPlayNetworking.send(player,new Wire.Mix(List.copyOf(events)));
        else if (compact) ServerPlayNetworking.send(player,new Wire.LegacyMix(new Wire.Mix(List.copyOf(events))));
        else for (var e:events) Wire.send(player,"play",e); // 1.0.0 client
    }
    public static void tick(MinecraftServer server) {
        int tick=server.getTickCount();
        ChannelClocks.finishTick(tick);
        SpotlightEntity.tick(tick);
        if (!DORMANT.isEmpty() && tick%20==0) DORMANT.values().removeIf(s -> tick-s.lastTick>160);
        if (ACTIVE.isEmpty() && HEARD.isEmpty()) {CollectorJukebox.flush();return;}
        ACTIVE.entrySet().removeIf(pair -> {
            var box=pair.getKey();
            var s=pair.getValue();
            boolean playing=box.getSongPlayer().isPlaying() && s.stillInserted(box);
            int grace=s.original.stamp().role()==Stamp.Role.NONE?2:0;
            if (!box.isRemoved() && playing && tick-s.lastTick<=grace) return false;
            ChannelClocks.leave(box);
            // Crossing the simulation boundary can stop ticking before a listener walks
            // back into range. Retain only the serial and timing, never a chunk ticket.
            if (playing && s.ticks<s.track.ticks()) {
                DORMANT.put(new Location(s.level,s.pos),s);
                if (DORMANT.size()>512) DORMANT.pollFirstEntry();
            } else s.ended=true;
            changed=true;
            return true;
        });
        CollectorJukebox.flush();
        if (!changed && tick%5!=0) return;
        boolean refresh=changed;
        changed=false;
        HEARD.keySet().removeIf(p -> p.isRemoved() || p.hasDisconnected()
            || server.getPlayerList().getPlayer(p.getUUID())!=p);
        for (var player:server.getPlayerList().getPlayers()) {
            if (!player.isRemoved() && !player.hasDisconnected()) sync(player,tick%100==0,refresh);
        }
        if (rewound) { for (var s:ACTIVE.values()) s.repeat=false;rewound=false; }
        if (ACTIVE.isEmpty()) HEARD.clear();
    }
    static String networkStatus() {
        long listeners=HEARD.values().stream().filter(a -> !a.nearby().isEmpty()).count();
        return "云胶同步 · "+ACTIVE.size()+" 台唱片机 · "+listeners+" 名范围内玩家\n网易云与直链由客户端访问，上传文件经游戏连接读取";
    }
    public static void clear() { ACTIVE.clear(); HEARD.clear(); DORMANT.clear(); ChannelClocks.clear(); SpotlightEntity.clear(); changed=rewound=false; }
}
