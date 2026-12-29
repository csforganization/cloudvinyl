package dev.limao.cloudvinyl.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import dev.limao.cloudvinyl.client.BeamShader;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
abstract class StageDepthMixin {
    @Shadow public abstract RenderTarget translucentTarget();

    @Inject(method="lambda$addMainPass$0",at=@At(value="INVOKE",
            target="Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;executeOutline()V"),require=0)
    private void cloudvinyl$beforeTerrain(CallbackInfo ci) {
        if (BeamShader.active()) BeamShader.depth(translucentTarget(),false);
    }

    @Inject(method="lambda$addMainPass$0",at=@At(value="INVOKE",
            target="Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;executeTranslucentAfterTerrain()V"),require=0)
    private void cloudvinyl$afterTerrain(CallbackInfo ci) {
        if (BeamShader.active()) BeamShader.depth(translucentTarget(),true);
    }
}
