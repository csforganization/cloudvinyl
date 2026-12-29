package dev.limao.cloudvinyl.test.mixin;

import dev.limao.cloudvinyl.client.StageBenchmark;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Keep the lamp, music and client camera running while comparing two
 * projections of the same moving head. Lives only in the GameTest JAR. */
@Mixin(targets="dev.limao.cloudvinyl.client.DanceStage",remap=false)
abstract class StageClock {
    @Inject(method="frame",at=@At("RETURN"))
    private static void freeze(Entity viewer,boolean firstPerson,float partial,CallbackInfoReturnable<Float> ci) {
        StageBenchmark.applyClock();
    }
}
