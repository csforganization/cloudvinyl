package dev.limao.cloudvinyl.mixin;

import dev.limao.cloudvinyl.client.CollectorModel;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientChunkCache.class)
abstract class ChunkForgetMixin {
    // A teleport can move the cache center before the forget packet arrives.
    // Vanilla then returns early, skipping the regular chunk-unload event.
    @Inject(method="drop",at=@At("HEAD"))
    private void cloudvinyl$forget(ChunkPos pos,CallbackInfo ci) {
        CollectorModel.forget(pos);
    }
}
