package dev.limao.cloudvinyl.compat;

import dev.limao.cloudvinyl.*;
import dev.limao.cloudvinyl.client.CloudClient;
import dev.limao.cloudvinyl.client.CollectionView;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.ingredients.IIngredientType;
import mezz.jei.api.registration.ISubtypeRegistration;
import mezz.jei.api.runtime.IIngredientManager;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.item.crafting.display.SlotDisplay;
import java.util.*;

/** This entry point is loaded only by JEI. All catalogue data comes from the server. */
public final class JeiLink implements IModPlugin {
    private record Pattern(long id, Disc disc, List<String> grid) {}
    private final Map<Pattern, RecipeHolder<CraftingRecipe>> known = new HashMap<>();
    private Set<Pattern> visible = Set.of();

    @Override public Identifier getPluginUid() { return CloudVinyl.id("collection"); }
    @Override public void registerItemSubtypes(ISubtypeRegistration types) {
        types.registerSubtypeInterpreter(CloudVinyl.RECORD, (stack, context) -> Disc.read(stack));
    }
    @Override public void onRuntimeAvailable(IJeiRuntime runtime) {
        known.clear();
        visible = Set.of();
        CollectionView.browser(() -> {
            syncItems(runtime);
            syncRecipes(runtime, CloudClient.catalog);
        });
    }
    @Override public void onRuntimeUnavailable() {
        CollectionView.browser(null);
        known.clear();
        visible = Set.of();
    }

    private void syncItems(IJeiRuntime runtime) {
        var manager = runtime.getIngredientManager();
        var missing = new LinkedHashSet<Disc>();
        CloudVinyl.creative.forEach(t -> missing.add(new Disc(t, true)));
        var obsolete = new ArrayList<ItemStack>();
        for (ItemStack stack : manager.getAllItemStacks()) {
            if (stack.getItem() == CloudVinyl.RECORD && !missing.remove(Disc.read(stack))) obsolete.add(stack);
        }
        if (!obsolete.isEmpty()) manager.removeIngredientsAtRuntime(VanillaTypes.ITEM_STACK, obsolete);
        if (!missing.isEmpty()) {
            var added = missing.stream().map(Disc::stack).toList();
            manager.addIngredientsAtRuntime(VanillaTypes.ITEM_STACK, added);
            // Recent JEI invalidates its filter on insertion but doesn't notify the open grid.
            // The optional refresh API does both, preserving the user's filter and page.
            try {
                IIngredientManager.class.getMethod("refreshIngredientsAtRuntime", IIngredientType.class, Collection.class)
                    .invoke(manager, VanillaTypes.ITEM_STACK, added);
            } catch (NoSuchMethodException ignored) {
                refreshLegacyGrid(runtime);
            } catch (ReflectiveOperationException e) {
                CloudVinyl.LOG.debug("JEI 未能重绘已打开的物品列表", e);
                refreshLegacyGrid(runtime);
            }
        }
    }

    private static void refreshLegacyGrid(IJeiRuntime runtime) {
        // JEI 30.35 invalidates the search cache after insertion but leaves the
        // current page untouched. Ask its existing overlay to recompute the layout
        // with the same page anchor. Do not replace the player's search or focus.
        var overlay = runtime.getIngredientListOverlay();
        if (!overlay.isListDisplayed()) return;
        try {
            var updater = overlay.getClass().getMethod("getScreenPropertiesUpdater");
            updater.getReturnType().getMethod("forceUpdate").invoke(updater.invoke(overlay));
        } catch (ReflectiveOperationException e) {
            CloudVinyl.LOG.debug("该版本 JEI 未提供物品列表布局刷新接口", e);
        }
    }

    private void syncRecipes(IJeiRuntime runtime, Catalog catalog) {
        var next = new LinkedHashSet<Pattern>();
        for (var base:BaseRecipe.ALL) if (base.enabled(catalog))
            next.add(new Pattern(base.id,null,List.copyOf(base.pattern(catalog))));
        catalog.recipes.forEach((id, grid) -> {
            var song = catalog.collection.get(id);
            if (song != null) next.add(new Pattern(id, new Disc(song, true), List.copyOf(grid)));
        });
        var hide = visible.stream().filter(p -> !next.contains(p)).map(known::get).toList();
        var show = new ArrayList<RecipeHolder<CraftingRecipe>>();
        var add = new ArrayList<RecipeHolder<CraftingRecipe>>();
        for (var pattern : next) {
            if (visible.contains(pattern)) continue;
            if (known.containsKey(pattern)) show.add(known.get(pattern));
            else {
                var recipe = create(runtime, pattern);
                known.put(pattern, recipe);
                add.add(recipe);
            }
        }
        var manager = runtime.getRecipeManager();
        if (!hide.isEmpty()) manager.hideRecipes(RecipeTypes.CRAFTING, hide);
        if (!add.isEmpty()) manager.addRecipes(RecipeTypes.CRAFTING, add);
        if (!show.isEmpty()) manager.unhideRecipes(RecipeTypes.CRAFTING, show);
        visible = next;
    }

    private RecipeHolder<CraftingRecipe> create(IJeiRuntime runtime, Pattern p) {
        var output = p.disc != null ? p.disc.stack() : new ItemStack(BaseRecipe.of(p.id).item());
        var display = new SlotDisplay.ItemStackSlotDisplay(ItemStackTemplate.fromNonEmptyStack(output));
        var builder = runtime.getJeiHelpers().getVanillaRecipeFactory().createShapedRecipeBuilder(CraftingBookCategory.MISC, display);
        var shape = VinylRecipe.trim(p.grid);
        int size = shape.getLast().startsWith("#") ? shape.size() - 1 : 9;
        int width = size == 9 ? 3 : Integer.parseInt(shape.getLast().substring(1));
        var row = new StringBuilder();
        for (int i = 0; i < size; i++) {
            String item = shape.get(i);
            char symbol = item.isEmpty() ? ' ' : (char) ('a' + i);
            if (symbol != ' ') builder.define(symbol, Ingredient.of(BuiltInRegistries.ITEM.getValue(Identifier.parse(item))));
            row.append(symbol);
            if (row.length() == width) { builder.pattern(row.toString()); row.setLength(0); }
        }
        var key = ResourceKey.create(Registries.RECIPE, CloudVinyl.id("view/" + p.id + "/" + known.size()));
        return new RecipeHolder<>(key, builder.build());
    }
}
