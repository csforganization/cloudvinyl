package dev.limao.cloudvinyl.mixin;

import dev.limao.cloudvinyl.client.DanceStage;
import net.minecraft.client.Camera;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Camera.class)
abstract class DanceCameraMixin {
    @Shadow public abstract Entity entity();
    @Shadow public abstract boolean isDetached();
    @Shadow public abstract Vec3 position();
    @Shadow protected abstract void setPosition(Vec3 position);

    @Inject(method="alignWithEntity",at=@At("TAIL"))
    private void cloudvinyl$stage(float partial,CallbackInfo ci) {
        float dy=DanceStage.frame(entity(),!isDetached(),partial);
        if (dy!=0) setPosition(position().add(0,dy,0));
    }
}
