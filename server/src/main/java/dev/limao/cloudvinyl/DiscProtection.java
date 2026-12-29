package dev.limao.cloudvinyl;

import net.fabricmc.fabric.api.attachment.v1.AttachmentTarget;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** Extraction and breaking are separate permissions. Even the owner ejects first. */
public final class DiscProtection {
    public interface Withdrawal {
        ItemStack cloudvinyl$withdraw(ServerPlayer player);
    }
    private DiscProtection() {}
    public static boolean locked(BlockEntity entity) {
        if (!(entity instanceof JukeboxBlockEntity box)) return false;
        if (box.getLevel()!=null && box.getLevel().isClientSide()) {
            var stamp=((AttachmentTarget)box).getAttached(CollectorJukebox.STAMP);
            return stamp!=null && stamp.bound();
        }
        var disc=Disc.read(box.getTheItem());
        return disc!=null && disc.stamp().bound();
    }
    private static boolean denied(Player player,BlockEntity entity) {
        boolean locked=locked(entity);
        if (!locked && (!(entity instanceof StationEntity station) || station.allowed(player))) return false;
        player.sendOverlayMessage(Component.literal(locked?
            "唱片机已锁定 · 请由绑定者或 OP 先取出唱片":"这台机器里有其他玩家的唱片"));
        return true;
    }
    public static void withdraw(Level level,BlockPos pos,Player player,JukeboxBlockEntity box) {
        if (!(player instanceof ServerPlayer sp) || sp.isSpectator() || !sp.isAlive() || sp.level()!=level || !sp.mayInteract(sp.level(),pos)
                || !sp.isWithinBlockInteractionRange(pos,.5) || level.getBlockEntity(pos)!=box) return;
        var disc=Disc.read(box.getTheItem());
        if (disc==null) return;
        if (!disc.stamp().allows(sp)) {
            sp.sendOverlayMessage(Component.literal("已绑定给 "+disc.stamp().ownerLabel()+" · 只有绑定者和 OP 能取出"));
            return;
        }
        var inv=sp.getInventory();
        int free=inv.getFreeSlot();
        if (free<0) {sp.sendOverlayMessage(Component.literal("请先腾出一格背包空间"));return;}
        var record=((Withdrawal)box).cloudvinyl$withdraw(sp);
        if (record.isEmpty()) return;
        inv.setItem(free,record);
        inv.setChanged();
        sp.sendOverlayMessage(Component.literal("已取回绑定唱片"));
    }
    static void register() {
        AttackBlockCallback.EVENT.register((player,world,hand,pos,face)->{
            if (player.isSpectator()) return InteractionResult.PASS;
            BlockState state=world.getBlockState(pos);
            if ((state.is(Blocks.JUKEBOX) || state.getBlock() instanceof StationBlock)
                    && denied(player,world.getBlockEntity(pos))) return InteractionResult.FAIL;
            return InteractionResult.PASS;
        });
        PlayerBlockBreakEvents.BEFORE.register((level,player,pos,state,entity)->!denied(player,entity));
    }
}
