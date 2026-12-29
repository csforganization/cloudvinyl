package dev.limao.cloudvinyl.client;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.shapes.VoxelShape;
import java.util.IdentityHashMap;

import static dev.limao.cloudvinyl.client.AcousticMaterial.*;

/** The only material lookup that needs game classes. Cache state, never positions or chunks. */
final class BlockAcoustics {
    // Resolve named public constants once on the game side. Unknown and
    // modded sound types get the table default, never a guessed material.
    private static final IdentityHashMap<SoundType,Integer> TYPES=types();
    private static IdentityHashMap<SoundType,Integer> types() {
        var result=new IdentityHashMap<SoundType,Integer>();
        try {
            for (var field:SoundType.class.getFields()) {
                if (field.getType()==SoundType.class && java.lang.reflect.Modifier.isStatic(field.getModifiers()))
                    result.put((SoundType)field.get(null),AcousticResponse.index(field.getName()));
            }
        } catch (IllegalAccessException e) {throw new ExceptionInInitializerError(e);}
        return result;
    }
    static int response(SoundType type) {return TYPES.getOrDefault(type,0);}
    private final IdentityHashMap<BlockState,Integer> surfaces=new IdentityHashMap<>();
    private final IdentityHashMap<VoxelShape,Integer> shapes=new IdentityHashMap<>();
    final AcousticGeometry geometry=new AcousticGeometry();

    void clear() {surfaces.clear();shapes.clear();geometry.clear();}
    void trim() {if (surfaces.size()>4096 || shapes.size()>1000) clear();}
    int resolve(BlockState state,LevelChunk chunk,BlockPos pos) {
        Integer cached=surfaces.get(state);
        if (cached!=null) return cached;
        int code=describe(state,chunk,pos);
        surfaces.put(state,code);
        return code;
    }
    private int describe(BlockState state,LevelChunk chunk,BlockPos pos) {
        var fluid=state.getFluidState();
        var kind=state.getBlock();
        int wet=fluid.isEmpty()?0:WET;
        int liquid=wet==0?0:fluid.typeHolder().is(FluidTags.LAVA)?LAVA.code:WATER.code;
        var type=state.getSoundType();
        int index=response(type);
        if (state.is(BlockTags.LEAVES)) return wet|RoomSampler.LEAVES|LEAF.withResponse(index);
        if (kind instanceof LiquidBlock || kind instanceof BubbleColumnBlock) return liquid;
        if (state.is(BlockTags.WOOL_CARPETS)) return wet|CARPET.withResponse(index)|VoxelRay.panel(2,0,1);
        if (kind instanceof FenceGateBlock && state.getValue(FenceGateBlock.OPEN)) return liquid;
        if (type==SoundType.POWDER_SNOW) return SNOW.withResponse(index);
        if (type==SoundType.COBWEB || type==SoundType.VINE || type==SoundType.AZALEA_LEAVES ||
            type==SoundType.CHERRY_LEAVES) return wet|RoomSampler.LEAVES|LEAF.withResponse(index);
        int mask=0;
        // Never invoke a mod's position-sensitive collision callback while walking
        // a ray. Vanilla doors, panes, stairs and fences use state-only shapes.
        if (kind.hasDynamicShape()) {
            if (!state.isSolid()) return liquid;
        } else if (!state.isCollisionShapeFullBlock(chunk,pos)) {
            var shape=state.getCollisionShape(chunk,pos);
            if (shape.isEmpty()) return liquid;
            mask=shapes.computeIfAbsent(shape,this::encode);
        }
        if (kind instanceof DoorBlock || kind instanceof TrapDoorBlock)
            mask|=VoxelRay.THIN|(state.getValue(DoorBlock.OPEN)?VoxelRay.OPEN:0);
        if (kind instanceof FenceBlock || kind instanceof FenceGateBlock || kind instanceof WallBlock)
            mask|=VoxelRay.POROUS;
        if (state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(BlockTags.BASE_STONE_NETHER)
            || type==SoundType.DRIPSTONE_BLOCK) mask|=RoomSampler.ROCK;
        return wet|mask|material(kind,type).withResponse(index);
    }
    private static AcousticMaterial material(Block kind,SoundType t) {
        if (kind==Blocks.BOOKSHELF || t==SoundType.CHISELED_BOOKSHELF || t==SoundType.SHELF) return BOOKS;
        if (kind instanceof IceBlock || kind==Blocks.PACKED_ICE || kind==Blocks.BLUE_ICE) return ICE;
        if (kind==Blocks.IRON_BARS || t==SoundType.COPPER_GRATE || t==SoundType.CHAIN ||
            t==SoundType.SCAFFOLDING || t==SoundType.SPAWNER || t==SoundType.LADDER) return GRILLE;
        if (t==SoundType.GLASS) return GLASS;
        if (t==SoundType.WOOL || t==SoundType.MOSS || t==SoundType.MOSS_CARPET || t==SoundType.SPONGE
            || t==SoundType.WET_SPONGE || t==SoundType.SCULK) return FABRIC;
        if (t==SoundType.SLIME_BLOCK || t==SoundType.HONEY_BLOCK || t==SoundType.RESIN) return GEL;
        if (t==SoundType.SNOW || t==SoundType.POWDER_SNOW) return SNOW;
        if (t==SoundType.SAND || t==SoundType.SOUL_SAND || t==SoundType.GRAVEL ||
            t==SoundType.SUSPICIOUS_GRAVEL || t==SoundType.SUSPICIOUS_SAND) return SAND;
        if (t==SoundType.GRASS || t==SoundType.WET_GRASS || t==SoundType.MUD || t==SoundType.ROOTED_DIRT
            || t==SoundType.SOUL_SOIL || t==SoundType.PACKED_MUD || t==SoundType.MUDDY_MANGROVE_ROOTS) return EARTH;
        if (t==SoundType.WOOD || t==SoundType.BAMBOO_WOOD || t==SoundType.CHERRY_WOOD ||
            t==SoundType.NETHER_WOOD || t==SoundType.BAMBOO || t==SoundType.STEM) return TIMBER;
        if (t==SoundType.IRON || t==SoundType.METAL || t==SoundType.ANVIL || t==SoundType.NETHERITE_BLOCK ||
            t==SoundType.HEAVY_CORE || t==SoundType.COPPER || t==SoundType.COPPER_BULB ||
            t==SoundType.COPPER_GOLEM_STATUE || t==SoundType.LANTERN || t==SoundType.VAULT) return METAL;
        if (t==SoundType.AMETHYST || t==SoundType.AMETHYST_CLUSTER) return CRYSTAL;
        if (t==SoundType.POLISHED_DEEPSLATE || t==SoundType.POLISHED_TUFF || kind==Blocks.SMOOTH_STONE ||
            kind==Blocks.POLISHED_GRANITE || kind==Blocks.POLISHED_ANDESITE || kind==Blocks.POLISHED_DIORITE)
            return POLISHED;
        if (t==SoundType.DECORATED_POT || kind==Blocks.TERRACOTTA) return CERAMIC;
        if (kind==Blocks.BRICKS || kind==Blocks.COBBLESTONE || kind==Blocks.MOSSY_COBBLESTONE ||
            kind==Blocks.STONE_BRICKS || t==SoundType.DEEPSLATE_BRICKS || t==SoundType.TUFF_BRICKS ||
            t==SoundType.MUD_BRICKS || t==SoundType.NETHER_BRICKS || t==SoundType.RESIN_BRICKS) return BRICK;
        return STONE;
    }

    private int encode(VoxelShape shape) {
        var boxes=shape.toAabbs();
        if (boxes.size()==1) {
            var b=boxes.getFirst();
            if (b.minX<=0 && b.maxX>=1 && b.minZ<=0 && b.maxZ>=1) return panel(2,b.minY,b.maxY);
            if (b.minY<=0 && b.maxY>=1 && b.minZ<=0 && b.maxZ>=1) return panel(1,b.minX,b.maxX);
            if (b.minX<=0 && b.maxX>=1 && b.minY<=0 && b.maxY>=1) return panel(3,b.minZ,b.maxZ);
        }
        // Bound both the inner loop and the cache for unusually complex modded shapes.
        if (boxes.size()>16) boxes=java.util.List.of(shape.bounds());
        double[] data=new double[boxes.size()*6];
        int i=0;
        for (var b:boxes) {
            data[i++]=b.minX;data[i++]=b.minY;data[i++]=b.minZ;
            data[i++]=b.maxX;data[i++]=b.maxY;data[i++]=b.maxZ;
        }
        return geometry.store(data);
    }
    private static int panel(int axis,double lo,double hi) {
        return VoxelRay.panel(axis,Math.clamp((int)Math.floor(lo*16),0,15),Math.clamp((int)Math.ceil(hi*16),1,16));
    }
}
