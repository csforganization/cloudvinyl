package dev.limao.cloudvinyl.mixin;

import net.minecraft.client.gui.Hud;
import net.minecraft.client.gui.components.SubtitleOverlay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Hud.class)
public interface HudSubtitleAccessor {
    @Accessor("subtitleOverlay") SubtitleOverlay cloudvinyl$subtitleOverlay();
}
