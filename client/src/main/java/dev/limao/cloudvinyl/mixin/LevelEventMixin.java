package dev.limao.cloudvinyl.mixin;

import dev.limao.cloudvinyl.CloudVinyl;
import net.minecraft.client.renderer.LevelEventHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.item.JukeboxSong;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelEventHandler.class)
abstract class LevelEventMixin {
    @Inject(method="playJukeboxSong", at=@At("HEAD"), cancellable=true)
    private void cloudvinyl$customStream(Holder<JukeboxSong> song, BlockPos pos, CallbackInfo ci) {
        if (song.is(CloudVinyl.STREAM)) ci.cancel();
    }
}
