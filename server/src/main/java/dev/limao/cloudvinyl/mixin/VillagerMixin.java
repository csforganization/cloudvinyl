package dev.limao.cloudvinyl.mixin;

import dev.limao.cloudvinyl.Drops;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.npc.villager.Villager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Villager.class)
abstract class VillagerMixin {
    @Inject(method="updateTrades", at=@At("TAIL"))
    private void cloudvinyl$trade(ServerLevel level, CallbackInfo ci) {
        Drops.onTrades((Villager)(Object)this);
    }
}
