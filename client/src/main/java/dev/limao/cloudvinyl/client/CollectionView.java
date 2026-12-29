package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.*;
import dev.limao.cloudvinyl.mixin.CreativeTabsAccessor;
import net.fabricmc.fabric.api.client.creativetab.v1.FabricCreativeModeInventoryScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.*;
import java.util.Collection;
import java.util.List;

/** Coalesce catalogue changes on the client thread, independently of JEI startup order. */
public final class CollectionView {
    private static boolean tabsDirty, browserDirty;
    private static Runnable browser;

    public static void update(Catalog old, Catalog next) {
        var tracks = List.copyOf(next.collection.values());
        if (!CloudVinyl.creative.equals(tracks)) {
            CloudVinyl.creative = tracks;
            tabsDirty = browserDirty = true;
        }
        if (!old.sameRecipes(next)) browserDirty = true;
    }
    public static void browser(Runnable sync) {
        browser = sync;
        browserDirty = sync != null;
    }
    public static void disconnect() {
        if (!CloudVinyl.creative.isEmpty()) {
            CloudVinyl.creative = List.of();
            // Tabs can be reused by another world even when the registry parameters are identical.
            replaceRecords(List.of());
        }
        tabsDirty = browserDirty = true;
    }
    public static void tick(Minecraft mc) {
        if ((!tabsDirty && !browserDirty) || mc.level == null || mc.player == null || mc.getConnection() == null) return;
        if (tabsDirty) {
            tabsDirty = false;
            var access = mc.level.registryAccess();
            if (CreativeModeTabs.searchTab().getDisplayItems().isEmpty()) {
                CreativeModeTabs.tryRebuildTabContents(mc.level.enabledFeatures(),
                    mc.player.canUseGameMasterBlocks() && mc.options.operatorItemsTab().get(), access);
            }
            replaceRecords(CloudVinyl.creative.stream().map(t -> new Disc(t, true).stack()).toList());
            var stacks = List.copyOf(CreativeModeTabs.searchTab().getDisplayItems());
            var trees = mc.getConnection().searchTrees();
            trees.updateCreativeTooltips(access, stacks);
            trees.updateCreativeTags(stacks);
            if (mc.gui.screen() instanceof CreativeModeInventoryScreen screen) {
                var selected = ((FabricCreativeModeInventoryScreen) screen).getSelectedTab();
                if (selected == collection() || selected == CreativeModeTabs.searchTab())
                    ((CreativeTabsAccessor) screen).cloudvinyl$refresh(selected.getDisplayItems());
            }
        }
        if (browserDirty) {
            browserDirty = false;
            if (browser != null) {
                try { browser.run(); }
                catch (RuntimeException | LinkageError e) { CloudVinyl.LOG.warn("JEI 典藏列表更新失败", e); }
            }
        }
    }
    private static CreativeModeTab collection() {
        return BuiltInRegistries.CREATIVE_MODE_TAB.getValue(CloudVinyl.id("collection"));
    }
    private static void replaceRecords(List<ItemStack> records) {
        // A global rebuild can be skipped by per-tab memoizers. Only touch our own entries
        // in the already-built tabs, leaving other mods' additions and ordering intact.
        for (var tab : List.of(collection(), CreativeModeTabs.searchTab())) {
            replace(tab.getDisplayItems(), records);
            replace(tab.getSearchTabDisplayItems(), records);
        }
    }
    private static void replace(Collection<ItemStack> items, List<ItemStack> records) {
        items.removeIf(s -> s.getItem() == CloudVinyl.RECORD);
        items.addAll(records);
    }
}
