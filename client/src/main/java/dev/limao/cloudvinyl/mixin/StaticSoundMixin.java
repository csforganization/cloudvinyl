package dev.limao.cloudvinyl.mixin;
import com.mojang.blaze3d.audio.SoundBuffer;
import dev.limao.cloudvinyl.client.DirectionalBass;
import org.spongepowered.asm.mixin.*;
import javax.sound.sampled.AudioFormat;
import java.nio.ByteBuffer;

@Mixin(SoundBuffer.class)
abstract class StaticSoundMixin implements DirectionalBass.StaticPCM {
    @Shadow private ByteBuffer data;
    @Shadow @Final private AudioFormat format;
    @Unique private boolean cloudvinyl$filtered;
    @Override public synchronized void cloudvinyl$equalize() {
        if (cloudvinyl$filtered || data==null) return;
        cloudvinyl$filtered=true;
        if (DirectionalBass.supports(format)) new DirectionalBass(format).apply(data,true);
    }
}
