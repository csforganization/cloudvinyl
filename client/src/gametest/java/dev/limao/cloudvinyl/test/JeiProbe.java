package dev.limao.cloudvinyl.test;

import dev.limao.cloudvinyl.*;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.constants.*;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.crafting.display.ShapedCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplayContext;
import net.minecraft.core.registries.BuiltInRegistries;

import java.util.Collection;
import java.util.List;
import static dev.limao.cloudvinyl.test.Fixture.log;

/** An independent observer using only JEI public APIs, never adding stacks or recipes. */
public final class JeiProbe implements IModPlugin {
    private static IJeiRuntime runtime;
    @Override public Identifier getPluginUid() { return Identifier.fromNamespaceAndPath("cloudvinyl_test","observer"); }
    @Override public void onRuntimeAvailable(IJeiRuntime jei) { runtime=jei;log("JEI observer ready"); }
    @Override public void onRuntimeUnavailable() { runtime=null; }
    public static String describe(Collection<ItemStack> items) {
        return items.stream().filter(x->x.getItem()==CloudVinyl.RECORD)
            .map(x->{var d=Disc.read(x);return d==null?"bare":(d.collector()?"c":"o")+d.track().id();}).sorted().toList().toString();
    }
    public static void query(String args) {
        if(runtime==null) {log("JEI waiting");return;}
        if(args.startsWith("filter ")) runtime.getIngredientFilter().setFilterText(args.substring(7));
        if(args.startsWith("recipe ")) {
            var id=Long.parseLong(args.substring(7));
            var item = switch((int)id) {
                case 0 -> new ItemStack(CloudVinyl.BLANK);
                case -1,-2,-3,-4,-5 -> new ItemStack(BaseRecipe.of(id).item());
                default -> new Disc(CloudClientData.song(id),true).stack();
            };
            var focus=runtime.getJeiHelpers().getFocusFactory().createFocus(RecipeIngredientRole.OUTPUT,VanillaTypes.ITEM_STACK,item);
            var recipes=runtime.getRecipeManager().createRecipeLookup(RecipeTypes.CRAFTING).limitFocus(List.of(focus))
                .get().filter(r->r.id().identifier().getNamespace().equals("cloudvinyl")).toList();
            var ids=recipes.stream().map(r->r.id().identifier().toString()).toList();
            String shape="";
            if (recipes.size()==1 && recipes.getFirst().value().display().getFirst() instanceof ShapedCraftingRecipeDisplay r) {
                var context=SlotDisplayContext.fromLevel(Minecraft.getInstance().level);
                shape=" shape="+r.width()+"x"+r.height()+" grid="+r.ingredients().stream()
                    .map(slot->slot.resolveForFirstStack(context))
                    .map(stack->stack.isEmpty()?"-":BuiltInRegistries.ITEM.getKey(stack.getItem()).toString()).toList();
            }
            log("JEI recipes="+ids+" count="+ids.size()+shape);
            if (!ids.isEmpty()) runtime.getRecipesGui().show(focus);
            return;
        }
        var overlay=runtime.getIngredientListOverlay();
        log("JEI all="+describe(runtime.getIngredientManager().getAllItemStacks())
            +" filtered="+describe(runtime.getIngredientFilter().getFilteredItemStacks())
            +" visible="+describe(overlay.getVisibleIngredients(VanillaTypes.ITEM_STACK))+" displayed="+overlay.isListDisplayed());
    }
    private static final class CloudClientData {
        static dev.limao.cloudvinyl.music.Track song(long id) {
            return dev.limao.cloudvinyl.client.CloudClient.catalog.collection.get(id);
        }
    }
}
