package dev.limao.cloudvinyl.mixin;

import dev.limao.cloudvinyl.client.Listening;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientLevel.class)
abstract class AcousticBlockMixin {
    // Mark locally changed geometry. Never scan the world from a block callback.
    @Inject(method="setBlocksDirty",at=@At("TAIL"))
    private void cloudvinyl$geometryChanged(BlockPos pos,BlockState previous,BlockState state,CallbackInfo ci) {
        if (previous!=state) Listening.blockChanged(pos);
    }
}
