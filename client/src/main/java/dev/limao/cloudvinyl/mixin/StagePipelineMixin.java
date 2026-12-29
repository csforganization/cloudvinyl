package dev.limao.cloudvinyl.mixin;

import com.mojang.blaze3d.systems.GpuDevice;
import dev.limao.cloudvinyl.client.BeamShader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The world can render between ShaderManager.apply and a Fabric reload
 * listener. Vulkan rejects stale pipelines in that frame before the listener
 * can enable fallback fog. Invalidate at the same boundary as the device. */
@Mixin(GpuDevice.class)
abstract class StagePipelineMixin {
    @Inject(method="clearPipelineCache",at=@At("HEAD"))
    private void cloudvinyl$invalidate(CallbackInfo ci) {
        BeamShader.reload();
    }
}
