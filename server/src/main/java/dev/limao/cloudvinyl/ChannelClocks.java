package dev.limao.cloudvinyl;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerBlockEntityEvents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.JukeboxSong;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.*;

/** Only ticking jukeboxes participate. A controller is keyed by its persistent
 * channel UUID, never by its location. No world searches or chunk tickets. */
public final class ChannelClocks {
    private ChannelClocks() {}
    public interface Saved {
        long cloudvinyl$start();
        void cloudvinyl$start(long tick);
    }
    private record Key(UUID group,long song) {}
    private static int nextRun;
    private static int newRun() {
        if (nextRun==Integer.MAX_VALUE) nextRun=0;
        return ++nextRun;
    }
    private static final class Band {
        final Key key;
        final int period;
        long start;
        int members,loops,run;
        JukeboxBlockEntity master;
        int signalTick;
        long age;
        Band(Key key,long start,int period) {
            this.key=key;this.start=start;this.period=period;
            if (key!=null) run=newRun();
        }
    }
    private record Member(Band band,Disc disc) {}
    // Old channels did not persist insertion order. Keep those clocks separate
    // until their owner picks a master by tuning the discs again.
    private static final Map<Key,Band> groups=new HashMap<>();
    private static final Map<UUID,Band> controllers=new HashMap<>();
    private static final List<JukeboxBlockEntity> masters=new ArrayList<>(),followers=new ArrayList<>();
    private static final Map<JukeboxBlockEntity,Member> members=new IdentityHashMap<>();
    // Only used on the first tick after reloading an expired saved channel.
    // A loop member in the very same chunk may tick after its non-loop peers.
    private static final List<JukeboxBlockEntity> restored=new ArrayList<>();
    static void register() {
        ServerBlockEntityEvents.BLOCK_ENTITY_UNLOAD.register((entity,world)->{
            if (entity instanceof JukeboxBlockEntity box) leave(box);
        });
    }
    public static void changed(JukeboxBlockEntity box) {
        if (!(box.getLevel() instanceof ServerLevel)) return;
        var current=members.get(box);
        if (current!=null && (!box.getSongPlayer().isPlaying() || current.disc()!=Disc.read(box.getTheItem()))) leave(box);
        if (!box.getSongPlayer().isPlaying()) ((Saved)box).cloudvinyl$start(-1);
        Jukeboxes.discardChangedControl(box);
    }
    static void leave(JukeboxBlockEntity box) {
        var member=members.remove(box);
        if (member==null) return;
        Band band=member.band;
        if (band.master!=null) {
            controllers.remove(band.key.group,band);
            return;
        }
        if (member.disc.stamp().loop()) band.loops--;
        if (--band.members==0) groups.remove(band.key,band);
    }
    static void clear() {
        groups.clear();members.clear();restored.clear();
        controllers.clear();masters.clear();followers.clear();
    }

    /** The vanilla ticker also runs with a stopped record inserted. Resolve
     * followers after the last dimension has ticked so neither load order nor
     * a follower ticking first can cause an extra frame of audio/redstone. */
    public static boolean deferControl(JukeboxBlockEntity box) {
        var d=Disc.read(box.getTheItem());
        if (d==null || d.stamp().role()==Stamp.Role.NONE) return false;
        if (d.stamp().follows()) followers.add(box);
        else if (box.getSongPlayer().isPlaying()) masters.add(box);
        return true;
    }
    static void finishTick(int tick) {
        // Advance both sides in one phase. Between world ticks and this event,
        // other mods must not observe a master one tick ahead of its followers.
        for (int i=0;i<masters.size();i++) {
            var box=masters.get(i);
            if (box.isRemoved() || !(box.getLevel() instanceof ServerLevel level)) continue;
            var disc=Disc.read(box.getTheItem());
            if (disc==null || !disc.stamp().master() || !box.getSongPlayer().isPlaying()) continue;
            Jukeboxes.observe(level,box.getBlockState(),box);
            if (box.getSongPlayer().isPlaying()) box.getSongPlayer().tick(level,box.getBlockState());
        }
        masters.clear();
        if (!followers.isEmpty()) {
            for (int i=0;i<followers.size();i++) follow(followers.get(i),tick);
            followers.clear();
        }
        if (restored.isEmpty()) return;
        for (var box:restored) {
            var m=members.get(box);
            if (m==null || box.isRemoved() || !(box.getLevel() instanceof ServerLevel level)
                    || Disc.read(box.getTheItem())!=m.disc || !box.getSongPlayer().isPlaying()) continue;
            // Loop membership is now final for this tick, across dimensions.
            // Observe before the audience update. Restore the single vanilla
            // increment, without ticking particles or redstone twice.
            Jukeboxes.observe(level,box.getBlockState(),box);
            var player=box.getSongPlayer();
            if (player.isPlaying()) JukeboxSong.fromStack(box.getTheItem()).ifPresent(
                song->player.setSongWithoutPlaying(song,player.getTicksSinceSongStarted()+1));
        }
        restored.clear();
    }
    private static void follow(JukeboxBlockEntity box,int tick) {
        if (box.isRemoved() || !(box.getLevel() instanceof ServerLevel level)) return;
        Disc disc=Disc.read(box.getTheItem());
        if (disc==null || !disc.stamp().follows()) return; // item removed during this tick
        var band=controllers.get(disc.stamp().channel().orElseThrow());
        var player=box.getSongPlayer();
        if (band==null || band.signalTick!=tick || band.key.song!=disc.track().id()
                || band.master.isRemoved() || !band.master.getSongPlayer().isPlaying()) {
            if (player.isPlaying()) player.stop(level,box.getBlockState());
            return;
        }
        if (!player.isPlaying() || player.getTicksSinceSongStarted()!=band.age) {
            var song=JukeboxSong.fromStack(box.getTheItem()).orElse(null);
            if (song==null) return;
            if (!player.isPlaying()) player.play(level,song);
            if (box.isRemoved() || Disc.read(box.getTheItem())!=disc || !player.isPlaying()) return;
            if (player.getTicksSinceSongStarted()!=band.age) player.setSongWithoutPlaying(song,band.age);
        }
        Jukeboxes.track(level,box,disc,band.age,band.period,band.run);
        // Exactly one vanilla tick, including the note particle and game event.
        player.tick(level,box.getBlockState());
    }
    static int period(JukeboxBlockEntity box,Disc disc) {
        var member=members.get(box);
        return member==null?disc.track().ticks():member.band.period;
    }
    static int run(JukeboxBlockEntity box) {
        var member=members.get(box);
        return member==null?0:member.band.run;
    }
    /** Vanilla increments the cursor after this hook. For sync across dimensions
     * use the overworld game clock, which /time set does not change. */
    static long align(ServerLevel level,BlockState state,JukeboxBlockEntity box,Disc disc,long vanilla) {
        var channel=disc.stamp().channel();
        if (channel.isEmpty() && !disc.stamp().loop()) return vanilla;
        var saved=(Saved)box;
        long now=level.getServer().overworld().getGameTime();
        var member=members.get(box);
        if (member==null || member.disc!=disc) {
            leave(box);
            var key=channel.isPresent()?new Key(channel.get(),disc.track().id()):null;
            boolean master=disc.stamp().master();
            if (master) {
                // Creative copies must not take over a running channel.
                Band prior=controllers.get(key.group);
                if (prior!=null && !prior.master.isRemoved() && prior.master.getSongPlayer().isPlaying()) {
                    box.getSongPlayer().stop(level,state);
                    return -1;
                }
            }
            Band band=master || key==null?null:groups.get(key);
            long initial=saved.cloudvinyl$start();
            // An insertion on the very tick that a non-looping group expires
            // must not inherit an already finished playback. The old members
            // will detach their own band without removing its replacement.
            if (band!=null && band.loops==0 && now-band.start>=band.period && initial<0 && vanilla==0)
                band=null;
            if (band==null) {
                // Solo loops resume like vanilla. Channels keep their time even
                // if the last loaded member's chunk has just disappeared.
                long start=key!=null && initial>=0 && initial<=now?initial:now-vanilla;
                band=new Band(key,start,disc.track().ticks());
                if (master) {
                    band.master=box;
                    controllers.put(key.group,band);
                } else if (key!=null) groups.put(key,band);
            }
            band.members++;
            if (disc.stamp().loop()) band.loops++;
            member=new Member(band,disc);
            members.put(box,member);
            if (!master && initial>=0 && band.loops==0 && now-band.start>=band.period) {
                restored.add(box);
                return -1;
            }
        }
        Band band=member.band;
        long age=Math.max(0,now-band.start);
        if (age>=band.period) {
            // Only the master is registered for a controlled channel. A
            // follower's personal loop mark cannot extend its lifetime.
            if (band.loops==0) {
                box.getSongPlayer().stop(level,state);
                return -1;
            }
            age%=band.period;
            band.start=now-age;
            if (band.key!=null) band.run=newRun();
        }
        if (band.master!=null) {
            band.signalTick=level.getServer().getTickCount();
            band.age=age;
        }
        if (saved.cloudvinyl$start()!=band.start) {
            saved.cloudvinyl$start(band.start);
            box.setChanged();
        }
        if (age!=vanilla) JukeboxSong.fromStack(box.getTheItem()).ifPresent(
            song->box.getSongPlayer().setSongWithoutPlaying(song,Math.max(0,now-band.start)));
        return age;
    }
}
