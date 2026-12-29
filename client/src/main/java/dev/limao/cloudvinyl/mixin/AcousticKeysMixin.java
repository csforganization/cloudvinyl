package dev.limao.cloudvinyl.mixin;

import dev.limao.cloudvinyl.client.Listening;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Use the actual debug modifier so F3 rebinding, overlay suppression and
 * priority of vanilla debug actions remain Minecraft's responsibility. */
@Mixin(KeyboardHandler.class)
abstract class AcousticKeysMixin {
    @Unique private boolean cloudvinyl$press;

    @Inject(method="keyPress",at=@At("HEAD"))
    private void cloudvinyl$action(long window,int action,KeyEvent key,CallbackInfo ci) {
        cloudvinyl$press=action==GLFW.GLFW_PRESS;
    }
    @Inject(method="handleDebugKeys",at=@At("RETURN"),cancellable=true)
    private void cloudvinyl$debug(KeyEvent key,CallbackInfoReturnable<Boolean> ci) {
        if (ci.getReturnValue() || key.key()!=GLFW.GLFW_KEY_8) return;
        var mc=Minecraft.getInstance();
        if (mc.gui.screen()!=null || mc.player==null || mc.player.isReducedDebugInfo()) return;
        if (cloudvinyl$press) Listening.togglePaths();
        ci.setReturnValue(true);
    }
}
