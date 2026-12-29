package dev.limao.cloudvinyl.mixin;

import dev.limao.cloudvinyl.client.RecordText;
import net.minecraft.client.gui.components.SubtitleOverlay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Translate the native block as a unit. Keep its arrows, ordering and lifetime. */
@Mixin(SubtitleOverlay.class)
abstract class SubtitleLayoutMixin {
    @ModifyArg(method="extractRenderState",at=@At(value="INVOKE",
        target="Lorg/joml/Matrix3x2fStack;translate(FF)Lorg/joml/Matrix3x2f;"),index=1,require=0)
    private float cloudvinyl$avoidHotbar(float center,float rowY) {
        return RecordText.subtitleY(center,rowY,((SubtitleOverlayAccessor)this).cloudvinyl$audibleSubtitles().size());
    }
}
