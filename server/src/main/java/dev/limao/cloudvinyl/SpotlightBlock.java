package dev.limao.cloudvinyl;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/** FACING points out of the mounting surface, not along the moving optical axis. */
public final class SpotlightBlock extends DirectionalBlock implements EntityBlock {
    private static final MapCodec<SpotlightBlock> CODEC=simpleCodec(SpotlightBlock::new);
    public static final BooleanProperty LIT=BlockStateProperties.LIT;
    public static final net.minecraft.world.level.block.state.properties.IntegerProperty BRIGHTNESS=BlockStateProperties.LEVEL;
    private static final VoxelShape FLOOR=box(1,0,1,15,15,15), CEILING=box(1,1,1,15,16,15),
        NORTH=box(1,1,1,15,15,16), SOUTH=box(1,1,0,15,15,15),
        EAST=box(0,1,1,15,15,15), WEST=box(1,1,1,16,15,15);

    SpotlightBlock(Properties props) {
        super(props);
        registerDefaultState(defaultBlockState().setValue(FACING,Direction.UP).setValue(LIT,false).setValue(BRIGHTNESS,0));
    }
    @Override protected MapCodec<SpotlightBlock> codec() {return CODEC;}
    @Override public BlockEntity newBlockEntity(BlockPos pos,BlockState state) {return new SpotlightEntity(pos,state);}
    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> builder) {builder.add(FACING,LIT,BRIGHTNESS);}
    @Override public BlockState getStateForPlacement(BlockPlaceContext ctx) {
        return defaultBlockState().setValue(FACING,ctx.getClickedFace());
    }
    @Override protected BlockState rotate(BlockState state,Rotation rotation) {
        return state.setValue(FACING,rotation.rotate(state.getValue(FACING)));
    }
    @Override protected BlockState mirror(BlockState state,Mirror mirror) {
        return rotate(state,mirror.getRotation(state.getValue(FACING)));
    }
    @Override protected VoxelShape getShape(BlockState state,BlockGetter view,BlockPos pos,CollisionContext context) {
        return switch (state.getValue(FACING)) {
            case UP -> FLOOR; case DOWN -> CEILING; case NORTH -> NORTH; case SOUTH -> SOUTH;
            case EAST -> EAST; case WEST -> WEST;
        };
    }
    @Override protected InteractionResult useWithoutItem(BlockState state,Level level,BlockPos pos,Player player,BlockHitResult hit) {
        if (player.isSpectator()) return InteractionResult.PASS;
        if (player instanceof ServerPlayer sp && level.getBlockEntity(pos) instanceof SpotlightEntity lamp)
            lamp.cycle(sp);
        return InteractionResult.SUCCESS;
    }
}
