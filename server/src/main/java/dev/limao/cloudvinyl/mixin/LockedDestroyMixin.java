package dev.limao.cloudvinyl.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import dev.limao.cloudvinyl.DiscProtection;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Level.class)
abstract class LockedDestroyMixin {
    @Inject(method="destroyBlock",at=@At(value="INVOKE",target="Lnet/minecraft/world/level/Level;getFluidState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/material/FluidState;"),cancellable=true)
    private void cloudvinyl$beforeLoot(BlockPos pos,boolean drops,Entity breaker,int flags,
                                        CallbackInfoReturnable<Boolean> cir,@Local BlockState state) {
        if (state.is(Blocks.JUKEBOX) && DiscProtection.locked(((Level)(Object)this).getBlockEntity(pos)))
            cir.setReturnValue(false);
    }
}
