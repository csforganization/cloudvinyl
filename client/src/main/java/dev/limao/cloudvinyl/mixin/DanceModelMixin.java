package dev.limao.cloudvinyl.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.limao.cloudvinyl.client.DanceStage;
import net.fabricmc.fabric.api.client.rendering.v1.FabricRenderState;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(EntityRenderDispatcher.class)
abstract class DanceModelMixin {
    @Unique private static final RenderStateDataKey<DanceStage.Move> CLOUDVINYL_DANCE=RenderStateDataKey.create();

    @Inject(method="extractEntity",at=@At("RETURN"))
    private void cloudvinyl$pose(Entity e,float partial,CallbackInfoReturnable<EntityRenderState> ci) {
        var move=DanceStage.pose(e);
        if (move!=null) ((FabricRenderState)ci.getReturnValue()).setData(CLOUDVINYL_DANCE,move);
    }

    // Apply outside LivingEntityRenderer, including models substituted there
    // by OpenYSM. Preserve vanilla's ground shadow and other submit calls.
    @WrapOperation(method="submit",at=@At(value="INVOKE",target="Lnet/minecraft/client/renderer/entity/EntityRenderer;submit(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"))
    private void cloudvinyl$dance(EntityRenderer<?,?> renderer,EntityRenderState state,PoseStack pose,
                                   SubmitNodeCollector collector,CameraRenderState camera,Operation<Void> submit) {
        var move=((FabricRenderState)state).getData(CLOUDVINYL_DANCE);
        if (move==null) {submit.call(renderer,state,pose,collector,camera);return;}
        pose.pushPose();
        try {
            if (move.yaw()!=0) pose.mulPose(Axis.YP.rotationDegrees(move.yaw()));
            pose.scale(move.width(),move.height(),move.width());
            submit.call(renderer,state,pose,collector,camera);
        } finally {pose.popPose();}
    }
}
