package dev.limao.cloudvinyl;

import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentSyncPredicate;
import net.fabricmc.fabric.api.attachment.v1.AttachmentTarget;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerBlockEntityEvents;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;

/** A disc's edition belongs to the stack, even when the song has finished.
 *  Derive both transient views from that stack. Never persist a second copy. */
public final class CollectorJukebox {
    public static final AttachmentType<Boolean> GOLD = AttachmentRegistry.create(
        CloudVinyl.id("collector_jukebox"), b -> b.syncWith(ByteBufCodecs.BOOL, AttachmentSyncPredicate.all()));
    public static final AttachmentType<Stamp> STAMP=AttachmentRegistry.create(CloudVinyl.id("stamp"),
        b->b.syncWith(ByteBufCodecs.fromCodec(Stamp.CODEC),AttachmentSyncPredicate.all()));
    // While playing, the existing nearby mix packet already has the song.
    // A stopped disc needs one snapshot for late joins, even on non-Jade servers.
    public static final AttachmentType<Disc> STOPPED = AttachmentRegistry.create(
        CloudVinyl.id("stopped_disc"), b -> b.syncWith(ByteBufCodecs.fromCodec(Disc.CODEC), AttachmentSyncPredicate.all()));

    private CollectorJukebox() {}
    static void register() {
        ServerBlockEntityEvents.BLOCK_ENTITY_LOAD.register((entity, level) -> {
            if (entity instanceof JukeboxBlockEntity box) refresh(box);
        });
    }
    public static void refresh(JukeboxBlockEntity box) {
        if (!(box.getLevel() instanceof ServerLevel) || box.isRemoved()) return;
        var disc=Disc.read(box.getTheItem());
        boolean gold=disc!=null && disc.collector();
        var target=(AttachmentTarget)box;
        if (gold!=target.hasAttached(GOLD)) {
            if (gold) target.setAttached(GOLD,true);
            else target.removeAttached(GOLD);
        }
        Stamp stamp=disc==null || disc.stamp().marks()==0?null:disc.stamp();
        if (!java.util.Objects.equals(stamp,target.getAttached(STAMP))) {
            if (stamp==null) target.removeAttached(STAMP);
            else target.setAttached(STAMP,stamp);
        }
        Disc stopped=disc!=null && !box.getSongPlayer().isPlaying()?disc:null;
        if (!java.util.Objects.equals(stopped,target.getAttached(STOPPED))) {
            if (stopped==null) target.removeAttached(STOPPED);
            else target.setAttached(STOPPED,stopped);
        }
    }
}
