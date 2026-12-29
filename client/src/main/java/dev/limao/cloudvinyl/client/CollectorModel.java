package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.CloudVinyl;
import dev.limao.cloudvinyl.CollectorJukebox;
import net.fabricmc.fabric.api.attachment.v1.AttachmentTarget;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientBlockEntityEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.model.loading.v1.ModelLoadingPlugin;
import net.fabricmc.fabric.api.client.model.loading.v1.SimpleUnbakedExtraModel;
import net.fabricmc.fabric.api.client.model.loading.v1.wrapper.WrapperBlockStateModel;
import net.fabricmc.fabric.api.client.model.loading.v1.wrapper.WrapperUnbakedRootBlockStateModel;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter;
import net.fabricmc.fabric.api.client.renderer.v1.model.FabricBlockStateModel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.ResolvableModel;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.JukeboxBlock;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/** Choose a baked cube while compiling a section, with no per-frame renderer or music dependencies. */
public final class CollectorModel extends WrapperBlockStateModel {
    // Only the client thread writes. Section workers compare the snapshot's block
    // entity by identity so a reused position in another world cannot inherit gold.
    private static final Map<ChunkPos,Set<JukeboxBlockEntity>> GOLD=new ConcurrentHashMap<>();
    private static final Map<ChunkPos,Map<JukeboxBlockEntity,Integer>> MARKS=new ConcurrentHashMap<>();
    private static volatile boolean enabled;
    private final BlockStateModel[] models;

    private CollectorModel(BlockStateModel regular,BlockStateModel[] models) {
        super(regular);
        this.models=models;
    }

    static void register() {
        settingsChanged();
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client,level) -> {GOLD.clear();MARKS.clear();});
        ClientBlockEntityEvents.BLOCK_ENTITY_LOAD.register((entity,level) -> {
            if (!(entity instanceof JukeboxBlockEntity box)) return;
            var target=(AttachmentTarget)box;
            target.onAttachedSet(CollectorJukebox.GOLD).register((before,after) -> update(box,Boolean.TRUE.equals(after)));
            target.onAttachedSet(CollectorJukebox.STAMP).register((before,after)->mark(box,after));
            update(box,Boolean.TRUE.equals(target.getAttached(CollectorJukebox.GOLD)));
            mark(box,target.getAttached(CollectorJukebox.STAMP));
        });
        ClientBlockEntityEvents.BLOCK_ENTITY_UNLOAD.register((entity,level) -> {
            if (entity instanceof JukeboxBlockEntity box) {remove(box);mark(box,null);}
        });
        // Evicting a whole section can clear all its block entities in bulk,
        // without invoking the single-block unload hook for each one.
        ClientChunkEvents.CHUNK_UNLOAD.register((level,chunk) -> {
            if (level==Minecraft.getInstance().level) forget(chunk.getPos());
        });
        ModelLoadingPlugin.register(context -> context.modifyBlockModelOnLoad().register((original,ctx) -> {
            var state=ctx.state();
            if (!state.is(Blocks.JUKEBOX) || !state.getValue(JukeboxBlock.HAS_RECORD)) return original;
            return new WrapperUnbakedRootBlockStateModel(original) {
                private final Map<Integer,SimpleUnbakedExtraModel<BlockStateModel>> marks=new java.util.HashMap<>();
                {
                    for (int mask:new int[]{1,3,4,5,7,9,11,12,13,15,20,21,23,28,29,31})
                        marks.put(mask,SimpleUnbakedExtraModel.blockStateModel(CloudVinyl.id("block/marked_"+mask)));
                }
                private final SimpleUnbakedExtraModel<BlockStateModel> gold=
                    SimpleUnbakedExtraModel.blockStateModel(CloudVinyl.id("block/collector_jukebox"));
                @Override public void resolveDependencies(ResolvableModel.Resolver resolver) {
                    super.resolveDependencies(resolver);
                    gold.resolveDependencies(resolver);
                    marks.values().forEach(m->m.resolveDependencies(resolver));
                }
                @Override public Object visualEqualityGroup(BlockState state) { return this; }
                @Override public BlockStateModel bake(BlockState state,ModelBaker baker) {
                    var result=new BlockStateModel[32];
                    result[0]=super.bake(state,baker);
                    result[8]=gold.bake(baker);
                    marks.forEach((mask,m)->result[mask]=m.bake(baker));
                    return new CollectorModel(result[0],result);
                }
            };
        }));
    }
    static void clear() { GOLD.clear();MARKS.clear();settingsChanged(); }
    public static void forget(ChunkPos pos) { if (!GOLD.isEmpty()) GOLD.remove(pos); if (!MARKS.isEmpty()) MARKS.remove(pos); }
    private static boolean remove(JukeboxBlockEntity box) {
        if (GOLD.isEmpty()) return false;
        var pos=ChunkPos.containing(box.getBlockPos());
        var group=GOLD.get(pos);
        if (group==null || !group.remove(box)) return false;
        if (group.isEmpty()) GOLD.remove(pos);
        return true;
    }
    private static void update(JukeboxBlockEntity box,boolean gold) {
        boolean changed=gold ? GOLD.computeIfAbsent(ChunkPos.containing(box.getBlockPos()),
            pos -> ConcurrentHashMap.newKeySet()).add(box) : remove(box);
        if (changed && enabled) invalidate(SectionPos.of(box.getBlockPos()));
    }
    private static void mark(JukeboxBlockEntity box,dev.limao.cloudvinyl.Stamp stamp) {
        var pos=ChunkPos.containing(box.getBlockPos());
        if (stamp==null || stamp.marks()==0) {
            var group=MARKS.get(pos);
            if (group==null || group.remove(box)==null) return;
            if (group.isEmpty()) MARKS.remove(pos);
        } else {
            var old=MARKS.computeIfAbsent(pos,p->new ConcurrentHashMap<>()).put(box,stamp.marks());
            if (old!=null && old==stamp.marks()) return;
        }
        invalidate(SectionPos.of(box.getBlockPos()));
    }
    private static void invalidate(SectionPos section) {
        Minecraft.getInstance().levelExtractor.setSectionDirty(section.x(),section.y(),section.z());
    }
    static void settingsChanged() {
        boolean show=Preferences.data.collectorJukebox && CloudClient.catalog.collectorJukebox;
        if (enabled==show) return;
        enabled=show;
        GOLD.values().stream().flatMap(Set::stream).map(box -> SectionPos.of(box.getBlockPos()))
            .distinct().forEach(CollectorModel::invalidate);
    }
    private FabricBlockStateModel model(BlockAndTintGetter view,BlockPos pos) {
        var group=enabled && !GOLD.isEmpty()?GOLD.get(ChunkPos.containing(pos)):null;
        var marks=MARKS.isEmpty()?null:MARKS.get(ChunkPos.containing(pos));
        int mask=0;
        if ((group!=null || marks!=null) && view.getBlockEntity(pos) instanceof JukeboxBlockEntity box) {
            if (group!=null && group.contains(box)) mask=8;
            if (marks!=null) mask|=marks.getOrDefault(box,0);
        }
        return (FabricBlockStateModel)models[mask];
    }
    @Override public void emitQuads(QuadEmitter emitter,BlockAndTintGetter view,BlockPos pos,BlockState state,
                                    RandomSource random,Predicate<Direction> cull) {
        model(view,pos).emitQuads(emitter,view,pos,state,random,cull);
    }
    @Override public Object createGeometryKey(BlockAndTintGetter view,BlockPos pos,BlockState state,RandomSource random) {
        return model(view,pos).createGeometryKey(view,pos,state,random);
    }
    @Override public Material.Baked particleMaterial(BlockAndTintGetter view,BlockPos pos,BlockState state) {
        return model(view,pos).particleMaterial(view,pos,state);
    }
    @Override public int materialFlags(BlockAndTintGetter view,BlockPos pos,BlockState state,RandomSource random) {
        return model(view,pos).materialFlags(view,pos,state,random);
    }
    @Override public boolean hasMaterialFlag(BlockAndTintGetter view,BlockPos pos,BlockState state,RandomSource random,int flag) {
        return model(view,pos).hasMaterialFlag(view,pos,state,random,flag);
    }
}
