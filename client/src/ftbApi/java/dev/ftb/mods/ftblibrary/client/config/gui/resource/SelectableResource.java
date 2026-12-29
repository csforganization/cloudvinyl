package dev.ftb.mods.ftblibrary.client.config.gui.resource;

import net.minecraft.world.item.ItemStack;

public interface SelectableResource<T> {
    static SelectableResource<ItemStack> item(ItemStack item) { throw new UnsupportedOperationException("Compile only"); }
}
