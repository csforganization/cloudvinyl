package dev.limao.cloudvinyl;

import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentTarget;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerBlockEntityEvents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.world.level.storage.ValueInput;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

/** Local, non-persistent views for the model, Jade and extraction checks.
 * All visible marks travel together in the vanilla block entity update.
 * Chunk tracking supplies the initial view, including to late joiners. */
public final class CollectorJukebox {
    public static final AttachmentType<Boolean> GOLD=AttachmentRegistry.create(CloudVinyl.id("collector_jukebox"));
    public static final AttachmentType<Stamp> STAMP=AttachmentRegistry.create(CloudVinyl.id("stamp"));
    public static final AttachmentType<Disc> STOPPED=AttachmentRegistry.create(CloudVinyl.id("stopped_disc"));
    private static final AttachmentType<Boolean> TRACKED=AttachmentRegistry.create(CloudVinyl.id("cabinet_view"));

    // A client can still see a jukebox outside the simulation distance. Only
    // refresh that channel on transitions. No per-tick walks or chunk loads.
    private static final Map<UUID,Set<JukeboxBlockEntity>> receivers=new HashMap<>();
    private static final Set<UUID> dirty=new HashSet<>();

    private CollectorJukebox() {}
    static void register() {
        ServerBlockEntityEvents.BLOCK_ENTITY_LOAD.register((entity, level) -> {
            if (entity instanceof JukeboxBlockEntity box) refresh(box,false);
        });
        ServerBlockEntityEvents.BLOCK_ENTITY_UNLOAD.register((entity, level) -> {
            if (entity instanceof JukeboxBlockEntity box) unwatch(box,watched((AttachmentTarget)box));
        });
    }
    private static UUID watched(AttachmentTarget target) {
        var mark=target.getAttached(STAMP);
        return mark!=null && mark.receiver()?mark.channel().orElse(null):null;
    }
    private static void unwatch(JukeboxBlockEntity box,UUID group) {
        if (group==null) return;
        var boxes=receivers.get(group);
        if (boxes!=null && boxes.remove(box) && boxes.isEmpty()) receivers.remove(group);
    }
    static void clear() {receivers.clear();dirty.clear();}
    static void invalidate(UUID group) {if (receivers.containsKey(group)) dirty.add(group);}
    static void flush() {
        if (dirty.isEmpty()) return;
        for (var group:dirty) {
            var boxes=receivers.get(group);
            if (boxes==null) continue;
            var active=ChannelClocks.broadcast(group);
            var stamp=active==null?Receiver.mark(group):active.stamp();
            Boolean gold=active!=null && active.collector()?Boolean.TRUE:null;
            for (var box:boxes) {
                if (box.isRemoved() || !group.equals(Receiver.channel(box.getTheItem()))) continue;
                var target=(AttachmentTarget)box;
                boolean update=set(target,STAMP,stamp);
                update|=set(target,GOLD,gold);
                if (update) changed(box,true);
            }
        }
        dirty.clear();
    }

    private static <T> boolean set(AttachmentTarget target,AttachmentType<T> key,T value) {
        if (Objects.equals(value,target.getAttached(key))) return false;
        if (value==null) target.removeAttached(key);
        else target.setAttached(key,value);
        return true;
    }
    private static void changed(JukeboxBlockEntity box,boolean publish) {
        // Retain the marker until this block unloads, so the last ejection
        // also reaches clients. Vanilla-only jukeboxes never send our data.
        var target=(AttachmentTarget)box;
        if (!target.hasAttached(TRACKED)) target.setAttached(TRACKED,true);
        if (publish && box.getLevel() instanceof ServerLevel level) {
            var state=box.getBlockState();
            level.sendBlockUpdated(box.getBlockPos(),state,state,Block.UPDATE_CLIENTS);
        }
    }
    public static void refresh(JukeboxBlockEntity box) {refresh(box,true);}
    private static void refresh(JukeboxBlockEntity box,boolean publish) {
        if (!(box.getLevel() instanceof ServerLevel) || box.isRemoved()) return;
        var disc=Disc.read(box.getTheItem());
        var receiver=Receiver.channel(box.getTheItem());
        var target=(AttachmentTarget)box;
        var previous=watched(target);
        if (!Objects.equals(previous,receiver)) unwatch(box,previous);
        if (receiver!=null) {
            receivers.computeIfAbsent(receiver,id->Collections.newSetFromMap(new WeakHashMap<>())).add(box);
            disc=ChannelClocks.broadcast(receiver);
        }
        Stamp stamp=disc!=null && disc.stamp().marks()!=0?disc.stamp():receiver!=null?Receiver.mark(receiver):null;
        boolean changed=set(target,GOLD,disc!=null && disc.collector()?Boolean.TRUE:null);
        changed|=set(target,STAMP,stamp);
        changed|=set(target,STOPPED,receiver==null && !box.getSongPlayer().isPlaying()?disc:null);
        if (changed) changed(box,publish);
    }
    public static boolean tracked(JukeboxBlockEntity box) {return ((AttachmentTarget)box).hasAttached(TRACKED);}

    // The active title already travels once per distinct track in the mix.
    // A stopped disc includes its stamp. Never send the item or master token.
    public static void write(JukeboxBlockEntity box,CompoundTag tag) {
        var target=(AttachmentTarget)box;
        if (!target.hasAttached(TRACKED)) return;
        tag.putInt("cloudvinyl:view",target.hasAttached(GOLD)?1:0);
        var stopped=target.getAttached(STOPPED);
        if (stopped!=null) tag.store("cloudvinyl:stopped",Disc.CODEC,stopped);
        else tag.storeNullable("cloudvinyl:mark",Stamp.CODEC,target.getAttached(STAMP));
    }
    public static void read(JukeboxBlockEntity box,ValueInput input) {
        var target=(AttachmentTarget)box;
        var stopped=input.read("cloudvinyl:stopped",Disc.CODEC).orElse(null);
        var mark=stopped==null?input.read("cloudvinyl:mark",Stamp.CODEC).orElse(null):
            stopped.stamp().marks()==0?null:stopped.stamp();
        set(target,GOLD,input.getIntOr("cloudvinyl:view",0)==1?Boolean.TRUE:null);
        set(target,STAMP,mark);
        set(target,STOPPED,stopped);
    }
}
