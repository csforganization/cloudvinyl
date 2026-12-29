package dev.limao.cloudvinyl;

import net.minecraft.world.item.Item;
import java.util.List;

/** Stable, nonpositive IDs keep station patterns disjoint from positive NetEase song IDs. */
public enum BaseRecipe {
    BLANK(0,"空白唱片","blankRecipe",Catalog.DEFAULT_BLANK),
    ENGRAVER(-1,"刻录机","engraverRecipe",Catalog.DEFAULT_ENGRAVER),
    BINDER(-2,"铭刻台","binderRecipe",Catalog.DEFAULT_BINDER),
    CHANNEL(-3,"调谐台","channelRecipe",Catalog.DEFAULT_CHANNEL),
    SPOTLIGHT(-4,"射灯","spotlightRecipe",Catalog.DEFAULT_SPOTLIGHT),
    UNSEALER(-5,"解印台","unsealerRecipe",Catalog.DEFAULT_UNSEALER);
    public static final List<BaseRecipe> ALL=List.of(values());
    public final int id;
    public final String label,action;
    public final List<String> defaults;
    BaseRecipe(int id,String label,String action,List<String> defaults) {
        this.id=id;this.label=label;this.action=action;this.defaults=defaults;
    }
    public static BaseRecipe of(long id) {
        if (id>0 || id<=-ALL.size()) throw new IllegalArgumentException("未知基础配方");
        return ALL.get((int)-id);
    }
    public Item item() {
        return switch (this) {
            case BLANK -> CloudVinyl.BLANK;
            case ENGRAVER -> CloudVinyl.PRESS_ITEM;
            case BINDER -> CloudVinyl.BINDER_ITEM;
            case CHANNEL -> CloudVinyl.CHANNEL_ITEM;
            case SPOTLIGHT -> CloudVinyl.SPOTLIGHT_ITEM;
            case UNSEALER -> CloudVinyl.UNSEALER_ITEM;
        };
    }
    public List<String> pattern(Catalog c) {
        return switch (this) {
            case BLANK -> c.blankRecipe;
            case ENGRAVER -> c.engraverRecipe;
            case BINDER -> c.binderRecipe;
            case CHANNEL -> c.channelRecipe;
            case SPOTLIGHT -> c.spotlightRecipe;
            case UNSEALER -> c.unsealerRecipe;
        };
    }
    void pattern(Catalog c,List<String> grid) {
        switch (this) {
            case BLANK -> c.blankRecipe=grid;
            case ENGRAVER -> c.engraverRecipe=grid;
            case BINDER -> c.binderRecipe=grid;
            case CHANNEL -> c.channelRecipe=grid;
            case SPOTLIGHT -> c.spotlightRecipe=grid;
            case UNSEALER -> c.unsealerRecipe=grid;
        }
    }
    public boolean enabled(Catalog c) {
        return switch (this) {
            case BLANK -> c.blankCrafting!=null?c.blankCrafting:c.crafting;
            case ENGRAVER -> c.engraverCrafting!=null?c.engraverCrafting:c.crafting;
            case BINDER -> c.binderCrafting;
            case CHANNEL -> c.channelCrafting;
            case SPOTLIGHT -> c.spotlightCrafting;
            case UNSEALER -> c.unsealerCrafting;
        };
    }
    public void enable(Catalog c,boolean value) {
        switch (this) {
            case BLANK -> c.blankCrafting=value;
            case ENGRAVER -> c.engraverCrafting=value;
            case BINDER -> c.binderCrafting=value;
            case CHANNEL -> c.channelCrafting=value;
            case SPOTLIGHT -> c.spotlightCrafting=value;
            case UNSEALER -> c.unsealerCrafting=value;
        }
    }
}
