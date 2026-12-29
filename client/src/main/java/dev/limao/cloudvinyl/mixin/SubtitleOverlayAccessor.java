package dev.limao.cloudvinyl.mixin;

import java.util.List;
import net.minecraft.client.gui.components.SubtitleOverlay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SubtitleOverlay.class)
public interface SubtitleOverlayAccessor {
    @Accessor("subtitles") List<?> cloudvinyl$subtitles();
    @Accessor("audibleSubtitles") List<?> cloudvinyl$audibleSubtitles();
}
