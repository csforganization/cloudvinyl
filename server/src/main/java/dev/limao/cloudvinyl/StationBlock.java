package dev.limao.cloudvinyl;

import com.mojang.serialization.MapCodec;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerBlockEntityEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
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
import net.minecraft.world.level.block.state.*;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.phys.BlockHitResult;

/** Three workstations share their job lifecycle. Only running machines need a server ticker. */
public final class StationBlock extends HorizontalDirectionalBlock implements EntityBlock {
    public enum Phase implements StringRepresentable {
        EMPTY, LOADED, WORKING, READY;
        @Override public String getSerializedName() {return name().toLowerCase(java.util.Locale.ROOT);}
    }
    public static final EnumProperty<Phase> PHASE=EnumProperty.create("phase",Phase.class);
    public enum Kind { BINDER, CHANNEL, UNSEALER }
    private static final MapCodec<StationBlock> BIND=simpleCodec(p->new StationBlock(p,Kind.BINDER));
    private static final MapCodec<StationBlock> TUNE=simpleCodec(p->new StationBlock(p,Kind.CHANNEL));
    private static final MapCodec<StationBlock> UNSEAL=simpleCodec(p->new StationBlock(p,Kind.UNSEALER));
    private final Kind kind;
    StationBlock(Properties props,Kind kind) {
        super(props);
        this.kind=kind;
        registerDefaultState(defaultBlockState().setValue(FACING,Direction.NORTH).setValue(PHASE,Phase.EMPTY));
    }
    public boolean channel() {return kind==Kind.CHANNEL;}
    public boolean unsealer() {return kind==Kind.UNSEALER;}
    @Override protected MapCodec<StationBlock> codec() {return channel()?TUNE:unsealer()?UNSEAL:BIND;}
    @Override public BlockEntity newBlockEntity(BlockPos pos,BlockState state) {return new StationEntity(pos,state);}
    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> builder) {builder.add(FACING,PHASE);}
    @Override public BlockState getStateForPlacement(BlockPlaceContext ctx) {
        return defaultBlockState().setValue(FACING,ctx.getHorizontalDirection().getOpposite());
    }
    static void register() {
        UseBlockCallback.EVENT.register((player,level,hand,hit)->{
            if (!player.isShiftKeyDown() || player.isSpectator() ||
                    !(level.getBlockState(hit.getBlockPos()).getBlock() instanceof StationBlock station)) return InteractionResult.PASS;
            return station.interact(level,hit.getBlockPos(),player,hand);
        });
        ServerBlockEntityEvents.BLOCK_ENTITY_LOAD.register((entity,world)->{
            if (entity instanceof StationEntity station && station.getBlockState().getValue(PHASE)!=station.phase())
                world.scheduleTick(station.getBlockPos(),station.getBlockState().getBlock(),1);
        });
    }
    private InteractionResult interact(Level level,BlockPos pos,Player player,InteractionHand hand) {
        if (player.isSpectator()) return InteractionResult.PASS;
        if (player instanceof ServerPlayer sp && level.getBlockEntity(pos) instanceof StationEntity station)
            station.use(sp,hand);
        return InteractionResult.SUCCESS;
    }
    @Override protected InteractionResult useItemOn(ItemStack item,BlockState state,Level level,BlockPos pos,
                                                    Player player,InteractionHand hand,BlockHitResult hit) {
        return interact(level,pos,player,hand);
    }
    @Override protected InteractionResult useWithoutItem(BlockState state,Level level,BlockPos pos,Player player,BlockHitResult hit) {
        return interact(level,pos,player,InteractionHand.MAIN_HAND);
    }
    @Override public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level,BlockState state,BlockEntityType<T> type) {
        if (level.isClientSide() || type!=CloudVinyl.STATION_ENTITY || state.getValue(PHASE)!=Phase.WORKING) return null;
        return (world,pos,block,be)-> {
            if (be instanceof StationEntity station && station.remaining()==0) station.wake((ServerLevel)world);
        };
    }
    @Override protected void tick(BlockState state,ServerLevel world,BlockPos pos,RandomSource random) {
        if (world.getBlockEntity(pos) instanceof StationEntity station) station.wake(world);
    }
}
