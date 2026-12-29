package dev.limao.cloudvinyl.mixin;

import dev.limao.cloudvinyl.DiscProtection;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.JukeboxBlock;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(JukeboxBlock.class)
abstract class JukeboxUseMixin {
    @Inject(method="useWithoutItem",at=@At("HEAD"),cancellable=true)
    private void cloudvinyl$take(BlockState state,Level level,BlockPos pos,Player player,BlockHitResult hit,
                                  CallbackInfoReturnable<InteractionResult> cir) {
        if (state.getValue(JukeboxBlock.HAS_RECORD) && level.getBlockEntity(pos) instanceof JukeboxBlockEntity box
                && DiscProtection.locked(box)) {
            DiscProtection.withdraw(level,pos,player,box);
            cir.setReturnValue(InteractionResult.SUCCESS);
        }
    }
}
