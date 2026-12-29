package dev.limao.cloudvinyl.mixin;

import dev.limao.cloudvinyl.DiscProtection;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.util.function.BiConsumer;

@Mixin(BlockBehaviour.class)
abstract class LockedExplosionMixin {
    // Avoid scheduling loot before the final chunk write is refused.
    @Inject(method="onExplosionHit",at=@At("HEAD"),cancellable=true)
    private void cloudvinyl$guard(BlockState state,ServerLevel level,BlockPos pos,Explosion explosion,
                                    BiConsumer<ItemStack,BlockPos> drops,CallbackInfo ci) {
        if (state.is(Blocks.JUKEBOX) && DiscProtection.locked(level.getBlockEntity(pos))) ci.cancel();
    }
}
