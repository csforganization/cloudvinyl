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
    public record Ticket(UUID group,UUID id) {}
    public interface Saved {
        Ticket cloudvinyl$ticket();
        void cloudvinyl$ticket(Ticket ticket);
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
        Disc broadcast; // one effective song/edition for all blank receivers
        int signalTick;
        long age;
        Band(Key key,long start,int period) {
            this.key=key;this.start=start;this.period=period;
            if (key!=null) run=newRun();
        }
    }
    /** Lights subscribe to the same run as a receiver. A loaded but unsimulated
     * master cannot leave a floor lit indefinitely. No music data goes to a lamp. */
    static int lightRun(UUID group,int tick) {
        Band b=controllers.get(group);
        return b!=null && b.signalTick==tick && !b.master.isRemoved() && b.master.getSongPlayer().isPlaying()?b.run:0;
    }
    static long lightStart(UUID group) {return controllers.get(group).start;}
    private record Member(Band band,Disc disc) {}
    // Old channels did not persist insertion order. Keep those clocks separate
    // until their owner picks a master by tuning the discs again.
    private static final Map<Key,Band> groups=new HashMap<>();
    private static final Map<UUID,Band> controllers=new HashMap<>();
    // Insertion order is authoritative, including two player actions in the
    // same tick. Persisting/loading a block is never an insertion.
    private record Insertion(JukeboxBlockEntity box,Disc broadcast,int tick) {}
    private static final Map<UUID,Insertion> inserted=new HashMap<>();
    private static final List<JukeboxBlockEntity> masters=new ArrayList<>(),followers=new ArrayList<>();
    private static final Map<JukeboxBlockEntity,Member> members=new IdentityHashMap<>();
    // Only used on the first tick after reloading an expired saved channel.
    // A loop member in the very same chunk may tick after its non-loop peers.
    private static final List<JukeboxBlockEntity> restored=new ArrayList<>();
    static void register() {
        ServerBlockEntityEvents.BLOCK_ENTITY_UNLOAD.register((entity,world)->{
            if (entity instanceof JukeboxBlockEntity box) {
                leave(box);
                var ticket=((Saved)box).cloudvinyl$ticket();
                if (ticket!=null) forgetInsertion(ticket.group(),box);
            }
        });
    }
    private static Insertion forgetInsertion(UUID group,JukeboxBlockEntity box) {
        var entry=inserted.get(group);
        if (entry==null || entry.box!=box) return null;
        inserted.remove(group);
        CollectorJukebox.invalidate(group);
        return entry;
    }
    // The winning insertion owns the lock immediately, including between
    // player actions and before the new master's first block entity tick.
    static Disc broadcast(UUID group) {
        var pending=inserted.get(group);
        var band=controllers.get(group);
        if (pending==null && band==null) return null;
        var box=pending!=null?pending.box:band.master;
        if (box.isRemoved() || !box.getSongPlayer().isPlaying()) return null;
        var disc=Disc.read(box.getTheItem());
        if (disc==null || !disc.stamp().master() || !group.equals(disc.stamp().channel().orElse(null))) return null;
        return pending!=null?pending.broadcast:band.broadcast;
    }
    private static void release(ServerLevel level,JukeboxBlockEntity box,Saved saved) {
        var ticket=saved.cloudvinyl$ticket();
        if (ticket==null) return;
        forgetInsertion(ticket.group(),box);
        MasterSessions.of(level).end(ticket);
        saved.cloudvinyl$ticket(null);
    }

    /** Called only on real setTheItem insertions. Same-song creative copies
     * stay silent. A different master takes over without ejecting the old one. */
    public static boolean insertMaster(ServerLevel level,JukeboxBlockEntity box,Disc disc) {
        var group=disc.stamp().channel().orElseThrow();
        var pending=inserted.get(group);
        var old=pending==null?null:pending.box;
        var prior=controllers.get(group);
        if (old==null && prior!=null) old=prior.master;
        if (old!=null && old!=box && !old.isRemoved() && old.getSongPlayer().isPlaying()) {
            var other=Disc.read(old.getTheItem());
            if (other!=null && other.track().id()==disc.track().id()) return false;
            old.getSongPlayer().stop(old.getLevel(),old.getBlockState());
        }
        var saved=(Saved)box;
        release(level,box,saved);
        leave(box);
        saved.cloudvinyl$start(-1);
        saved.cloudvinyl$ticket(MasterSessions.of(level).start(group));
        inserted.put(group,new Insertion(box,Receiver.broadcast(disc),level.getServer().getTickCount()));
        CollectorJukebox.invalidate(group);
        return true;
    }
    private static boolean resumeMaster(ServerLevel level,Saved saved,UUID group) {
        var sessions=MasterSessions.of(level);
        var ticket=saved.cloudvinyl$ticket();
        if (ticket!=null) return ticket.group().equals(group) && sessions.valid(ticket);
        // Upgrade playing masters saved before play tokens existed.
        if (sessions.claimed(group)) return false;
        saved.cloudvinyl$ticket(sessions.start(group));
        return true;
    }
    public static void destroyed(ServerLevel level,JukeboxBlockEntity box) {
        leave(box);
        release(level,box,(Saved)box);
        Jukeboxes.discardChangedControl(box);
    }
    public static void changed(JukeboxBlockEntity box) {
        if (!(box.getLevel() instanceof ServerLevel level) || box.isRemoved()) return;
        var current=members.get(box);
        var disc=Disc.read(box.getTheItem());
        var saved=(Saved)box;
        boolean playing=box.getSongPlayer().isPlaying();
        if (current!=null && (!playing || current.disc()!=disc)) leave(box);
        if (!playing) saved.cloudvinyl$start(-1);
        if (!playing || disc==null || !disc.stamp().master()) release(level,box,saved);
        Jukeboxes.discardChangedControl(box);
    }
    static void leave(JukeboxBlockEntity box) {
        var member=members.remove(box);
        if (member==null) return;
        Band band=member.band;
        if (band.master!=null) {
            if (controllers.remove(band.key.group,band)) CollectorJukebox.invalidate(band.key.group);
            return;
        }
        if (member.disc.stamp().loop()) band.loops--;
        if (--band.members==0) groups.remove(band.key,band);
    }
    static void clear() {
        CollectorJukebox.clear();
        groups.clear();members.clear();restored.clear();
        controllers.clear();inserted.clear();masters.clear();followers.clear();
    }

    /** The vanilla ticker also runs with a stopped record inserted. Resolve
     * followers after the last dimension has ticked so neither load order nor
     * a follower ticking first can cause an extra frame of audio/redstone. */
    public static boolean deferControl(JukeboxBlockEntity box) {
        var d=Disc.read(box.getTheItem());
        if (d==null) {
            if (Receiver.channel(box.getTheItem())==null) return false;
            followers.add(box);
            return true;
        }
        if (d.stamp().role()==Stamp.Role.NONE) return false;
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
        // A hopper can insert after the jukebox has already ticked. Keep its
        // lock through the next tick, but never pin an unsimulated master.
        if (!inserted.isEmpty()) inserted.entrySet().removeIf(entry->{
            if (entry.getValue().tick==tick) return false;
            CollectorJukebox.invalidate(entry.getKey());
            return true;
        });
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
        var stack=box.getTheItem();
        Disc disc=Disc.read(stack);
        UUID group=disc==null?Receiver.channel(stack):disc.stamp().follows()?disc.stamp().channel().orElse(null):null;
        if (group==null) return; // item removed during this tick
        var band=controllers.get(group);
        var player=box.getSongPlayer();
        if (band==null || band.signalTick!=tick || disc!=null && band.key.song!=disc.track().id()
                || band.master.isRemoved() || !band.master.getSongPlayer().isPlaying()) {
            if (player.isPlaying()) player.stop(level,box.getBlockState());
            return;
        }
        if (!player.isPlaying() || player.getTicksSinceSongStarted()!=band.age) {
            var song=JukeboxSong.fromStack(box.getTheItem()).orElse(null);
            if (song==null) return;
            if (!player.isPlaying()) player.play(level,song);
            if (box.isRemoved() || box.getTheItem()!=stack || !player.isPlaying()) return;
            if (player.getTicksSinceSongStarted()!=band.age) player.setSongWithoutPlaying(song,band.age);
        }
        Jukeboxes.track(level,box,disc==null?band.broadcast:disc,band.age,band.period,band.run);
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
                Band prior=controllers.get(key.group);
                if (prior!=null && !prior.master.isRemoved() && prior.master.getSongPlayer().isPlaying()
                        || !resumeMaster(level,saved,key.group)) {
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
                    var pending=forgetInsertion(key.group,box);
                    band.broadcast=pending==null?Receiver.broadcast(disc):pending.broadcast;
                    CollectorJukebox.invalidate(key.group);
                    controllers.put(key.group,band);
                    box.setChanged();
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
