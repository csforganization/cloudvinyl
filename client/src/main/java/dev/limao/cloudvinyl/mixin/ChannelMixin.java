package dev.limao.cloudvinyl.mixin;

import com.mojang.blaze3d.audio.Channel;
import dev.limao.cloudvinyl.client.AudioPipe;
import dev.limao.cloudvinyl.client.DirectionalBass;
import org.spongepowered.asm.mixin.Unique;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import java.nio.ByteBuffer;
import dev.limao.cloudvinyl.client.Listening;
import net.minecraft.client.sounds.AudioStream;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Channel.class)
abstract class ChannelMixin implements DirectionalBass.Voice {
    @Shadow private AudioStream stream;
    @Shadow @Final private int source;

    @Inject(method="play",at=@At("HEAD"))
    private void cloudvinyl$startTogether(CallbackInfo ci) {
        if (stream instanceof AudioPipe pipe) pipe.beforePlay(source);
    }
    @Inject(method="updateStream",at=@At("HEAD"))
    private void cloudvinyl$checkPhase(CallbackInfo ci) {
        if (stream instanceof AudioPipe pipe) pipe.checkPhase();
    }

    @Unique private boolean cloudvinyl$spatial;
    @Unique private DirectionalBass cloudvinyl$bass;
    @Override public void cloudvinyl$spatial(boolean eligible) {
        cloudvinyl$spatial=eligible;
        cloudvinyl$bass=null;
    }
    @ModifyExpressionValue(method="pumpBuffers",at=@At(value="INVOKE",target="Lnet/minecraft/client/sounds/AudioStream;read(I)Ljava/nio/ByteBuffer;"))
    private ByteBuffer cloudvinyl$compensate(ByteBuffer pcm) {
        if (pcm==null || !cloudvinyl$spatial) return pcm;
        boolean active=DirectionalBass.active();
        if (cloudvinyl$bass==null) {
            if (!active || !DirectionalBass.supports(stream.getFormat())) return pcm;
            cloudvinyl$bass=new DirectionalBass(stream.getFormat());
        }
        return cloudvinyl$bass.stream(pcm,active);
    }

    // Gate the final gain, after vanilla decides whether to create a voice.
    // New sounds, loops and moving tickable sounds keep their natural timeline.
    @ModifyVariable(method="setVolume",at=@At("HEAD"),argsOnly=true)
    private float cloudvinyl$previewGain(float gain) {
        return Listening.channelVolume(stream,gain);
    }

    // Background volume transitions can call unpause() directly on the audio
    // thread, without ever resuming Minecraft. Leave all other streams alone.
    @Inject(method="unpause",at=@At("HEAD"),cancellable=true)
    private void cloudvinyl$holdPausedStream(CallbackInfo ci) {
        if (stream instanceof AudioPipe pipe && pipe.blocksResume()) ci.cancel();
    }
}
