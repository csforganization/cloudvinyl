package dev.limao.cloudvinyl.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.limao.cloudvinyl.compat.OpenYsmHud;
import net.minecraft.client.gui.render.pip.GuiEntityRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.state.gui.pip.GuiEntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GuiEntityRenderer.class)
abstract class DanceHudMixin {
    // OpenYSM's custom model bypasses EntityRenderDispatcher in the picture
    // pass. Animate the local model matrix after the doll's position and
    // rotation, leaving its feet, UI bounds and every other preview alone.
    @Inject(method="renderToTexture(Lnet/minecraft/client/renderer/state/gui/pip/GuiEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V",
        at=@At(value="INVOKE",target="Lcom/mojang/blaze3d/vertex/PoseStack;mulPose(Lorg/joml/Quaternionfc;)V",shift=At.Shift.AFTER))
    private void cloudvinyl$paperDoll(GuiEntityRenderState state,PoseStack pose,SubmitNodeCollector collector,CallbackInfo ci) {
        if (!(state.renderState() instanceof AvatarRenderState)) return;
        var move=OpenYsmHud.pose(state.renderState());
        if (move!=null) {
            if (move.yaw()!=0) pose.mulPose(Axis.YP.rotationDegrees(move.yaw()));
            pose.scale(move.width(),move.height(),move.width());
        }
    }
}
