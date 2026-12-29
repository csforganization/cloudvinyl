package dev.limao.cloudvinyl.mixin;

import dev.limao.cloudvinyl.client.Listening;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class PauseMixin {
    @Shadow public abstract boolean isPaused();

    // After vanilla has decided whether this frame actually pauses its integrated
    // server and paused the existing native channels. Esc on a server stays live.
    @Inject(method="runTick",at=@At("TAIL"))
    private void cloudvinyl$pauseEdge(boolean advanceGameTime, CallbackInfo ci) {
        Listening.gamePause(isPaused());
    }
}
