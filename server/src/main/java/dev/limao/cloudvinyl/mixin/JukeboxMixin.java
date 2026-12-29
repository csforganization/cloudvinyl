package dev.limao.cloudvinyl.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.Holder;
import net.minecraft.world.item.JukeboxSong;
import net.minecraft.world.item.JukeboxSongPlayer;
import net.minecraft.world.level.LevelAccessor;
import dev.limao.cloudvinyl.CollectorJukebox;
import dev.limao.cloudvinyl.DiscProtection;
import dev.limao.cloudvinyl.Disc;
import dev.limao.cloudvinyl.Receiver;
import net.minecraft.core.UUIDUtil;
import dev.limao.cloudvinyl.ChannelClocks;
import org.spongepowered.asm.mixin.Unique;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import dev.limao.cloudvinyl.Jukeboxes;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(JukeboxBlockEntity.class)
abstract class JukeboxMixin extends BlockEntity implements DiscProtection.Withdrawal,ChannelClocks.Saved {
    private JukeboxMixin(BlockEntityType<?> type,BlockPos pos,BlockState state) {super(type,pos,state);}

    @Override public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        var tag=super.getUpdateTag(registries);
        CollectorJukebox.write((JukeboxBlockEntity)(Object)this,tag);
        return tag;
    }
    @Override public Packet<ClientGamePacketListener> getUpdatePacket() {
        return CollectorJukebox.tracked((JukeboxBlockEntity)(Object)this)
            ?ClientboundBlockEntityDataPacket.create(this):super.getUpdatePacket();
    }
    @Inject(method="loadAdditional",at=@At("HEAD"),cancellable=true)
    private void cloudvinyl$readView(ValueInput input,CallbackInfo ci) {
        if (level!=null && level.isClientSide() && input.getIntOr("cloudvinyl:view",-1)>=0) {
            CollectorJukebox.read((JukeboxBlockEntity)(Object)this,input);
            ci.cancel();
        }
    }

    @Unique private ChannelClocks.Ticket cloudvinyl$token;
    @Override public ChannelClocks.Ticket cloudvinyl$ticket() {return cloudvinyl$token;}
    @Override public void cloudvinyl$ticket(ChannelClocks.Ticket value) {cloudvinyl$token=value;}
    @Unique private long cloudvinyl$anchor=-1;
    @Override public long cloudvinyl$start() {return cloudvinyl$anchor;}
    @Override public void cloudvinyl$start(long tick) {cloudvinyl$anchor=tick;}
    @Inject(method="saveAdditional",at=@At("TAIL"))
    private void cloudvinyl$saveClock(ValueOutput output,CallbackInfo ci) {
        if (cloudvinyl$token!=null) output.store("cloudvinyl_session",UUIDUtil.CODEC,cloudvinyl$token.id());
        if (cloudvinyl$anchor>=0) output.putLong("cloudvinyl_start",cloudvinyl$anchor);
    }
    @Inject(method="loadAdditional",at=@At("TAIL"))
    private void cloudvinyl$loadClock(ValueInput input,CallbackInfo ci) {
        cloudvinyl$anchor=input.getLongOr("cloudvinyl_start",-1);
        var disc=Disc.read(item);
        cloudvinyl$token=disc!=null && disc.stamp().master()?input.read("cloudvinyl_session",UUIDUtil.CODEC)
            .map(id->new ChannelClocks.Ticket(disc.stamp().channel().orElseThrow(),id)).orElse(null):null;
    }
    @Shadow private ItemStack item;
    @Shadow public abstract void setTheItem(ItemStack next);
    @Override public ItemStack cloudvinyl$withdraw(ServerPlayer player) {
        var mark=DiscProtection.effective((JukeboxBlockEntity)(Object)this);
        if (!mark.bound() || !mark.allows(player)) return ItemStack.EMPTY;
        var result=item;
        // Detach first. The vanilla setter can now update state, signals and audio normally.
        item=ItemStack.EMPTY;
        setTheItem(ItemStack.EMPTY);
        return result;
    }
    // This is an actual removal, unlike setRemoved() on chunk unload. The
    // cabinet follows vanilla loot rules. Never spawn the locked disc, even
    // for an owner, a creative player, an explosion or a direct replacement.
    @Inject(method="preRemoveSideEffects",at=@At("HEAD"))
    private void cloudvinyl$discardLocked(CallbackInfo ci) {
        var box=(JukeboxBlockEntity)(Object)this;
        if (!(level instanceof ServerLevel server) || !DiscProtection.locked(box)) return;
        item=ItemStack.EMPTY;
        box.getSongPlayer().stop(server,box.getBlockState());
        ChannelClocks.destroyed(server,box);
    }
    @Inject(method={"popOutTheItem","setTheItem","setSongItemWithoutPlaying"},at=@At("HEAD"),cancellable=true)
    private void cloudvinyl$locked(CallbackInfo ci) {
        if (DiscProtection.locked((JukeboxBlockEntity)(Object)this)) ci.cancel();
    }
    @Inject(method="splitTheItem",at=@At("HEAD"),cancellable=true)
    private void cloudvinyl$split(CallbackInfoReturnable<ItemStack> cir) {
        if (DiscProtection.locked((JukeboxBlockEntity)(Object)this)) cir.setReturnValue(ItemStack.EMPTY);
    }
    @Inject(method="canTakeItem",at=@At("HEAD"),cancellable=true)
    private void cloudvinyl$hopper(CallbackInfoReturnable<Boolean> cir) {
        if (DiscProtection.locked((JukeboxBlockEntity)(Object)this)) cir.setReturnValue(false);
    }

    // Keep an inserted follower genuinely idle until the master ticks. In
    // particular, do not send a spurious 1010 start or pulse redstone.
    @WrapOperation(method="setTheItem",at=@At(value="INVOKE",
        target="Lnet/minecraft/world/item/JukeboxSongPlayer;play(Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/core/Holder;)V"))
    private void cloudvinyl$waitForMaster(JukeboxSongPlayer player,LevelAccessor level,Holder<JukeboxSong> song,Operation<Void> original) {
        var disc=Disc.read(item);
        var box=(JukeboxBlockEntity)(Object)this;
        if (level instanceof ServerLevel server && (Receiver.channel(item)!=null ||
                disc!=null && (disc.stamp().follows() || disc.stamp().master() && !ChannelClocks.insertMaster(server,box,disc)))) {
            if (player.isPlaying()) player.stop(level,box.getBlockState());
            else box.onSongChanged();
        } else original.call(player,level,song);
    }
    // Both manual ejection and extraction by a hopper go through setTheItem.
    @Inject(method={"setTheItem","setSongItemWithoutPlaying","loadAdditional","onSongChanged"},at=@At("RETURN"))
    private void cloudvinyl$edition(CallbackInfo ci) {
        var box=(JukeboxBlockEntity)(Object)this;
        ChannelClocks.changed(box);
        CollectorJukebox.refresh(box);
    }

    @Inject(method="tick", at=@At("HEAD"),cancellable=true)
    private static void cloudvinyl$play(Level level, BlockPos pos, BlockState state, JukeboxBlockEntity box, CallbackInfo ci) {
        if (!(level instanceof ServerLevel server)) return;
        if (ChannelClocks.deferControl(box)) ci.cancel();
        else Jukeboxes.observe(server,state,box);
    }
}
