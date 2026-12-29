package dev.limao.cloudvinyl.mixin;
import com.mojang.blaze3d.audio.Library;
import com.mojang.blaze3d.audio.DeviceList;
import dev.limao.cloudvinyl.client.DirectionalBass;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Library.class)
abstract class LibraryMixin {
    @Shadow private long currentDevice;
    @Inject(method="init",at=@At("RETURN"))
    private void cloudvinyl$device(String name,DeviceList devices,boolean directional,CallbackInfo ci) {
        DirectionalBass.device(currentDevice,directional);
    }
    @Inject(method="cleanup",at=@At("HEAD"))
    private void cloudvinyl$disconnect(CallbackInfo ci) {DirectionalBass.device(0,false);}
}
