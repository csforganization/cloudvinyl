package dev.limao.cloudvinyl.compat;

import dev.ftb.mods.ftbquests.api.fabric.FTBQuestsEvents;
import dev.limao.cloudvinyl.Disc;
import net.minecraft.network.chat.Component;

public final class QuestRewards {
    public static void register() {
        FTBQuestsEvents.CLAIM_REWARD_GRANT_ITEM.register(data -> {
            if (Disc.rewardAllowed(data.stack())) return true;
            if (data.player() != null) data.player().sendSystemMessage(
                Component.literal("云胶唱片 · 标准版不能作为任务奖励，请联系管理员更换为典藏版。"));
            return false;
        });
    }
}
