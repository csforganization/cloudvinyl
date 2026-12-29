package dev.ftb.mods.ftbquests.api.event;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

public interface ClaimRewardEvent {
    interface GrantItem extends java.util.function.Predicate<GrantItem.Data> {
        record Data(ServerPlayer player, ItemStack stack) {}
    }
}
