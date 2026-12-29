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

/** Locks authorize extraction only. Breaking a cabinet never grants its disc. */
public final class DiscProtection {
    public interface Withdrawal {
        ItemStack cloudvinyl$withdraw(ServerPlayer player);
    }
    private DiscProtection() {}
    public static boolean locked(BlockEntity entity) {
        return entity instanceof JukeboxBlockEntity box && effective(box).bound();
    }
    /** Physical music discs keep their own marks. A receiver borrows the
     * current channel lock only while installed, regardless of client audio. */
    public static Stamp effective(JukeboxBlockEntity box) {
        if (box.getLevel()!=null && box.getLevel().isClientSide()) {
            var stamp=((AttachmentTarget)box).getAttached(CollectorJukebox.STAMP);
            return stamp==null?Stamp.NONE:stamp;
        }
        var stack=box.getTheItem();
        var group=Receiver.channel(stack);
        var disc=group==null?Disc.read(stack):ChannelClocks.broadcast(group);
        return disc==null?Stamp.NONE:disc.stamp();
    }
    private static boolean denied(Player player,BlockEntity entity) {
        if (!(entity instanceof StationEntity station) || station.allowed(player)) return false;
        player.sendOverlayMessage(Component.literal("这台机器里有其他玩家的唱片"));
        return true;
    }
    public static void withdraw(Level level,BlockPos pos,Player player,JukeboxBlockEntity box) {
        if (!(player instanceof ServerPlayer sp) || sp.isSpectator() || !sp.isAlive() || sp.level()!=level || !sp.mayInteract(sp.level(),pos)
                || !sp.isWithinBlockInteractionRange(pos,.5) || level.getBlockEntity(pos)!=box) return;
        var stamp=effective(box);
        if (!stamp.bound()) return;
        if (!stamp.allows(sp)) {
            sp.sendOverlayMessage(Component.literal("已绑定给 "+stamp.ownerLabel()+" · 只有绑定者和 OP 能取出"));
            return;
        }
        var inv=sp.getInventory();
        int free=inv.getSlotWithRemainingSpace(box.getTheItem());
        if (free<0 || inv.getItem(free).getCount()+box.getTheItem().getCount()>inv.getItem(free).getMaxStackSize())
            free=inv.getFreeSlot();
        if (free<0) {sp.sendOverlayMessage(Component.literal("请先腾出一格背包空间"));return;}
        var record=((Withdrawal)box).cloudvinyl$withdraw(sp);
        if (record.isEmpty()) return;
        if (inv.getItem(free).isEmpty()) inv.setItem(free,record);
        else inv.getItem(free).grow(record.getCount());
        inv.setChanged();
        sp.sendOverlayMessage(Component.literal(stamp.receiver()?"已取回接收盘 · 已解除临时绑定":"已取回绑定唱片"));
    }
    static void register() {
        AttackBlockCallback.EVENT.register((player,world,hand,pos,face)->{
            if (player.isSpectator()) return InteractionResult.PASS;
            BlockState state=world.getBlockState(pos);
            if (state.getBlock() instanceof StationBlock && denied(player,world.getBlockEntity(pos))) return InteractionResult.FAIL;
            if (!world.isClientSide() && state.is(Blocks.JUKEBOX) && locked(world.getBlockEntity(pos)))
                player.sendOverlayMessage(Component.translatable("cloudvinyl.break_warning").withStyle(net.minecraft.ChatFormatting.RED));
            return InteractionResult.PASS;
        });
        PlayerBlockBreakEvents.BEFORE.register((level,player,pos,state,entity)->!denied(player,entity));
    }
}
