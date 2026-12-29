package dev.limao.cloudvinyl;

import com.mojang.serialization.MapCodec;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerBlockEntityEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.phys.BlockHitResult;

public final class EngraverBlock extends HorizontalDirectionalBlock implements EntityBlock {
    public enum Phase implements StringRepresentable {
        EMPTY, BOUND, WORKING, READY;
        @Override public String getSerializedName() { return name().toLowerCase(java.util.Locale.ROOT); }
    }
    public static final EnumProperty<Phase> PHASE = EnumProperty.create("phase",Phase.class);
    private static final MapCodec<EngraverBlock> CODEC = simpleCodec(EngraverBlock::new);

    public EngraverBlock(Properties properties) {
        super(properties);
        registerDefaultState(defaultBlockState().setValue(FACING,Direction.NORTH).setValue(PHASE,Phase.EMPTY));
    }
    static void register() {
        // With an item in either hand vanilla normally skips block interaction
        // when sneaking. Handle that path before item placement on both sides.
        UseBlockCallback.EVENT.register((player,level,hand,hit)->{
            if (!player.isShiftKeyDown() || player.isSpectator() ||
                    !level.getBlockState(hit.getBlockPos()).is(CloudVinyl.PRESS)) return InteractionResult.PASS;
            if (player instanceof ServerPlayer sp) Workshop.openBench(sp,hit.getBlockPos());
            return InteractionResult.SUCCESS;
        });
        ServerBlockEntityEvents.BLOCK_ENTITY_LOAD.register((entity,level)->{
            if (entity instanceof EngraverBlockEntity machine &&
                    machine.getBlockState().getValue(PHASE)!=machine.phase())
                level.scheduleTick(machine.getBlockPos(),CloudVinyl.PRESS,1);
        });
    }
    @Override public EngraverBlockEntity newBlockEntity(BlockPos pos,BlockState state) {
        return new EngraverBlockEntity(pos,state);
    }
    @Override protected MapCodec<EngraverBlock> codec() { return CODEC; }
    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING,PHASE);
    }
    @Override public BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState().setValue(FACING,context.getHorizontalDirection().getOpposite());
    }
    private InteractionResult interact(BlockPos pos,Player player,InteractionHand hand) {
        if (player.isSpectator()) return InteractionResult.PASS;
        if (player instanceof ServerPlayer sp) {
            if (sp.isShiftKeyDown()) Workshop.openBench(sp,pos);
            else Workshop.useBench(sp,pos,hand);
        }
        return InteractionResult.SUCCESS;
    }
    @Override protected InteractionResult useItemOn(ItemStack item,BlockState state,Level level,BlockPos pos,
                                                    Player player,InteractionHand hand,BlockHitResult hit) {
        return interact(pos,player,hand);
    }
    @Override protected InteractionResult useWithoutItem(BlockState state,Level level,BlockPos pos,Player player,BlockHitResult hit) {
        return interact(pos,player,InteractionHand.MAIN_HAND);
    }
    // Vanilla coalesces delayed block ticks at the same coordinates, including
    // ticks left over by an older machine or a chunk unload. Only active jobs
    // get a ticker. The other three phases and the client have no idle work.
    @Override public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level,BlockState state,BlockEntityType<T> type) {
        if (level.isClientSide() || type!=CloudVinyl.PRESS_ENTITY || state.getValue(PHASE)!=Phase.WORKING) return null;
        return (world,pos,block,be)->{
            if (be instanceof EngraverBlockEntity machine && machine.remaining()==0) machine.wake((ServerLevel)world);
        };
    }
    @Override protected void tick(BlockState state,ServerLevel level,BlockPos pos,RandomSource random) {
        if (level.getBlockEntity(pos) instanceof EngraverBlockEntity machine) machine.wake(level);
    }
}
