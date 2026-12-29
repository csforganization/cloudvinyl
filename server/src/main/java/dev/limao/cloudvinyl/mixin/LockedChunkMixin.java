package dev.limao.cloudvinyl.mixin;

import dev.limao.cloudvinyl.DiscProtection;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunk.class)
abstract class LockedChunkMixin {
    // Covers fire, falling blocks, direct replacement and removal. No world
    // lookup, new chunk load or mutation during terrain generation or client sync.
    @Inject(method="setBlockState",at=@At("HEAD"),cancellable=true)
    private void cloudvinyl$beforeWrite(BlockPos pos,BlockState next,int flags,CallbackInfoReturnable<BlockState> cir) {
        var chunk=(LevelChunk)(Object)this;
        if (chunk.getLevel().isClientSide() || chunk.getBlockEntities().isEmpty()) return;
        if (DiscProtection.locked(chunk.getBlockEntities().get(pos)) &&
                !(next.getBlock() instanceof net.minecraft.world.level.block.JukeboxBlock &&
                next.getValue(net.minecraft.world.level.block.JukeboxBlock.HAS_RECORD))) cir.setReturnValue(null);
    }
}
