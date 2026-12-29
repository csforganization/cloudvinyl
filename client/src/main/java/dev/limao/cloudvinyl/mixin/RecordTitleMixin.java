package dev.limao.cloudvinyl.mixin;
import dev.limao.cloudvinyl.Disc;
import dev.limao.cloudvinyl.client.RecordText;
import net.minecraft.client.gui.Hud;
import net.minecraft.core.component.DataComponents;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(Hud.class)
abstract class RecordTitleMixin {
    @Shadow private ItemStack lastToolHighlight;
    @Unique private Component cloudvinyl$title,cloudvinyl$fitted;
    @Unique private Language cloudvinyl$language;
    @Unique private int cloudvinyl$width;
    @ModifyArg(method="extractSelectedItemName",at=@At(value="INVOKE",
        target="Lnet/minecraft/network/chat/MutableComponent;append(Lnet/minecraft/network/chat/Component;)Lnet/minecraft/network/chat/MutableComponent;"),index=0,require=0)
    private Component cloudvinyl$limitName(Component name) {
        if (lastToolHighlight.has(DataComponents.CUSTOM_NAME) || Disc.read(lastToolHighlight)==null) return name;
        int width=RecordText.width();
        if (cloudvinyl$title!=name || width!=cloudvinyl$width || cloudvinyl$language!=Language.getInstance()) {
            cloudvinyl$title=name;
            cloudvinyl$width=width;
            cloudvinyl$language=Language.getInstance();
            String full=name.getString(),shortened=RecordText.fit(full,width);
            cloudvinyl$fitted=full.equals(shortened)?name:Component.literal(shortened).setStyle(name.getStyle());
        }
        return cloudvinyl$fitted;
    }
}
