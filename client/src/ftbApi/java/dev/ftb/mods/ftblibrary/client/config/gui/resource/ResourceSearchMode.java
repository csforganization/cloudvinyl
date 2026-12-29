package dev.ftb.mods.ftblibrary.client.config.gui.resource;

import dev.ftb.mods.ftblibrary.icon.Icon;
import net.minecraft.network.chat.Component;
import java.util.Collection;
import java.util.function.Supplier;

public interface ResourceSearchMode<T> {
    Collection<? extends SelectableResource<T>> getAllResources();
    abstract class SearchMode<T> implements ResourceSearchMode<T> {
        protected SearchMode(Component name, Supplier<Icon<?>> icon) { throw new UnsupportedOperationException("Compile only"); }
    }
}
