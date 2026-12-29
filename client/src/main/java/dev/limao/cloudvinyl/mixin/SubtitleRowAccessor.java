package dev.limao.cloudvinyl.mixin;

import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets="net.minecraft.client.gui.components.SubtitleOverlay$Subtitle")
public interface SubtitleRowAccessor {
    @Accessor("text") Component cloudvinyl$text();
}
