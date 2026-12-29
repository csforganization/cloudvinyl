package dev.limao.cloudvinyl.compat;

import dev.ftb.mods.ftblibrary.client.config.gui.resource.*;
import dev.ftb.mods.ftblibrary.icon.ItemIcon;
import dev.limao.cloudvinyl.CloudVinyl;
import dev.limao.cloudvinyl.Disc;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import java.util.Collection;

public final class QuestSelector {
    public static void register() {
        SelectItemStackScreen.KNOWN_MODES.appendMode(new ResourceSearchMode.SearchMode<ItemStack>(
            Component.literal("云胶典藏"), () -> ItemIcon.ofItem(CloudVinyl.RECORD)) {
            @Override public Collection<? extends SelectableResource<ItemStack>> getAllResources() {
                return CloudVinyl.creative.stream().map(t -> SelectableResource.item(new Disc(t, true).stack())).toList();
            }
        });
    }
}
