package dev.limao.cloudvinyl;

import dev.limao.cloudvinyl.music.Track;
import net.fabricmc.fabric.api.loot.v3.LootTableEvents;
import net.minecraft.tags.EntityTypeTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import java.util.List;

public final class Drops {
    public static void register() {
        LootTableEvents.MODIFY_DROPS.register((table, context, items) -> {
            if (Catalog.current().natural.isEmpty()) return;
            var key = table.unwrapKey().orElse(null);
            if (key == null || !key.identifier().getNamespace().equals("minecraft")) return;
            int category = category(key.identifier().getPath());
            if (category == 3) {
                var attacker = context.getOptionalParameter(LootContextParams.ATTACKING_ENTITY);
                if (attacker == null || !attacker.getType().builtInRegistryHolder().is(EntityTypeTags.SKELETONS)) return;
            }
            if (category < 0) return;
            var selected = roll(Catalog.current(), category, context.getRandom());
            if (selected != null) items.add(new Disc(selected, false).stack());
        });
    }
    public static int category(String path) {
        if (path.startsWith("chests/village/")) return 2;
        if (path.startsWith("chests/stronghold_")) return 0;
        if (path.startsWith("chests/bastion_")) return 1;
        return switch (path) {
            case "chests/simple_dungeon", "chests/abandoned_mineshaft", "chests/woodland_mansion" -> 0;
            case "chests/ancient_city", "chests/trial_chambers/reward_unique", "chests/trial_chambers/reward_ominous_unique" -> 1;
            case "entities/creeper" -> 3;
            default -> -1;
        };
    }
    public static Track roll(Catalog catalog, int category, RandomSource random) {
        if (catalog.natural.isEmpty() || random.nextDouble() * 100 >= catalog.chances[category]) return null;
        return List.copyOf(catalog.natural.values()).get(random.nextInt(catalog.natural.size()));
    }
    public static void onTrades(Villager villager) {
        var data = villager.getVillagerData();
        if (data.level() != 5 || !data.profession().is(VillagerProfession.LIBRARIAN)) return;
        var c = Catalog.current();
        var track = roll(c, 4, villager.getRandom());
        if (track == null || villager.getOffers().stream().anyMatch(o -> Disc.read(o.getResult()) != null)) return;
        villager.getOffers().add(new MerchantOffer(new ItemCost(Items.EMERALD, c.emeralds),
            new Disc(track, false).stack(), c.stock, 15, 0.0f));
    }
}
