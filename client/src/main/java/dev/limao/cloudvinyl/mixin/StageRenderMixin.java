package dev.limao.cloudvinyl.mixin;

import dev.limao.cloudvinyl.client.BeamShader;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class StageRenderMixin {
    @Shadow public abstract net.minecraft.client.renderer.state.GameRenderState gameRenderState();

    // The world matrix includes bobView and hurt effects. The camera state's
    // projection is the unmodified copy and the hand has a different FOV.
    @ModifyArg(method="renderLevel",at=@At(value="INVOKE",
            target="Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/blaze3d/buffers/GpuBufferSlice;"),index=0)
    private Matrix4f cloudvinyl$beginWorld(Matrix4f projection) {
        BeamShader.beginWorld(projection);
        return projection;
    }

    @Inject(method="renderLevel",at=@At(value="INVOKE",
            target="Lnet/minecraft/client/renderer/Projection;setupPerspective(FFFFF)V"))
    private void cloudvinyl$afterWorld(DeltaTracker delta,CallbackInfo ci) {
        BeamShader.afterWorld(gameRenderState().levelRenderState.cameraRenderState.viewRotationMatrix);
    }

    @Inject(method="close",at=@At("HEAD"))
    private void cloudvinyl$close(CallbackInfo ci) { BeamShader.close(); }
}
