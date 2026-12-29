package dev.limao.cloudvinyl;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.Level;
import java.util.*;

/** Minecraft crops the outside empty cells before matching. Inner spaces and orientation matter. */
public final class VinylRecipe extends CustomRecipe {
    public static final VinylRecipe INSTANCE = new VinylRecipe();
    public static final RecipeSerializer<VinylRecipe> SERIALIZER =
        new RecipeSerializer<>(MapCodec.unit(INSTANCE), StreamCodec.unit(INSTANCE));
    public static final List<String> BLANK = Catalog.DEFAULT_BLANK;
    public static final List<String> MACHINE = Catalog.DEFAULT_ENGRAVER;
    private Catalog indexed;
    private Map<List<String>,Long> shapes = Map.of();

    // The width marker distinguishes 1x3 and 3x1 without relying on the contents.
    public static List<String> trim(List<String> grid) {
        int left = 3, right = -1, top = 3, bottom = -1;
        for (int n = 0; n < 9; n++) if (!grid.get(n).isEmpty()) {
            left = Math.min(left, n%3); right = Math.max(right, n%3);
            top = Math.min(top, n/3); bottom = Math.max(bottom, n/3);
        }
        if (right < 0) return List.of();
        List<String> result = new ArrayList<>();
        for (int y = top; y <= bottom; y++) for (int x = left; x <= right; x++) result.add(grid.get(y*3 + x));
        if (result.size() != 9) result.add("#" + (right-left+1));
        return List.copyOf(result);
    }
    public ItemStack result(CraftingInput input, Catalog config) {
        if (input.isEmpty() || input.size() > 9 || !config.hasRecipes()) return ItemStack.EMPTY;
        if (indexed != config) {
            var table = new HashMap<List<String>,Long>();
            config.recipes.forEach((key, grid) -> table.put(trim(grid), key));
            for (var base:BaseRecipe.ALL) table.put(trim(base.pattern(config)),(long)base.id);
            shapes = table;
            indexed = config;
        }
        List<String> shape = new ArrayList<>(10);
        for (ItemStack s : input.items()) {
            if (Receiver.channel(s)!=null || SpotlightEntity.channel(s)!=null) return ItemStack.EMPTY;
            shape.add(s.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(s.getItem()).toString());
        }
        if (input.size() != 9) shape.add("#" + input.width());
        Long key = shapes.get(shape);
        if (key!=null && key<=0) {
            var base=BaseRecipe.of(key);
            return base.enabled(config)?new ItemStack(base.item()):ItemStack.EMPTY;
        }
        if (key != null && config.collection.containsKey(key)) return new Disc(config.collection.get(key), true).stack();
        return ItemStack.EMPTY;
    }
    @Override public boolean matches(CraftingInput input, Level level) {
        return !level.isClientSide() && !result(input, Catalog.current()).isEmpty();
    }
    @Override public ItemStack assemble(CraftingInput input) { return result(input, Catalog.current()); }
    @Override public RecipeSerializer<VinylRecipe> getSerializer() { return SERIALIZER; }
}
