package dev.limao.cloudvinyl;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerBlockEntityEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.component.DataComponentGetter;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

import java.util.*;

/** The server tracks one clock per loaded channel. Its lamps have no ticker.
 * Only start/stop, a replacement run or a mode change needs a client update. */
public final class SpotlightEntity extends BlockEntity {
    public enum Mode {
        SWEEP("交叉扫动"), ORBIT("环绕"), FIXED("定向");
        public final String label;
        Mode(String label) {this.label=label;}
        private static final Mode[] MODES=values();
        static Mode read(int n) {return n>=0 && n<MODES.length?MODES[n]:SWEEP;}
    }
    private static final class Group {
        final Set<SpotlightEntity> lamps=Collections.newSetFromMap(new IdentityHashMap<>());
        int run,brightness;
        boolean dirty;
    }
    private static final Map<UUID,Group> groups=new HashMap<>();
    private UUID channel;
    private Mode mode=Mode.SWEEP;
    private int run;
    private long start;
    public SpotlightEntity(BlockPos pos,BlockState state) {super(CloudVinyl.SPOTLIGHT_ENTITY,pos,state);}
    public static UUID channel(ItemStack stack) {
        return stack.getItem()==CloudVinyl.SPOTLIGHT_ITEM?stack.get(CloudVinyl.SPOTLIGHT_CHANNEL):null;
    }
    public String code() {return channel==null?"":Stamp.shortId(channel);}
    public Mode mode() {return mode;}
    public int run() {return run;}
    public long start() {return start;}
    public boolean active() {return run>0 && getBlockState().getValue(SpotlightBlock.LIT);}
    static void register() {
        ServerBlockEntityEvents.BLOCK_ENTITY_LOAD.register((entity,world)->{
            if (entity instanceof SpotlightEntity lamp) lamp.subscribe();
        });
        ServerBlockEntityEvents.BLOCK_ENTITY_UNLOAD.register((entity,world)->{
            if (entity instanceof SpotlightEntity lamp) lamp.unsubscribe();
        });
    }
    private void unsubscribe() {
        var group=groups.get(channel);
        if (group!=null && group.lamps.remove(this) && group.lamps.isEmpty()) groups.remove(channel);
    }
    private void subscribe() {
        // Include an untuned lamp only if a stale lit state needs to be cleared.
        if (channel==null && !getBlockState().getValue(SpotlightBlock.LIT) && run==0) return;
        var group=groups.computeIfAbsent(channel,k->new Group());
        if (group.lamps.add(this)) group.dirty=true;
    }
    private void bind(UUID value) {
        if (Objects.equals(value,channel)) return;
        boolean placed=level instanceof ServerLevel && !isRemoved();
        if (placed) unsubscribe();
        channel=value;
        if (placed) {subscribe();changed();}
    }
    static void tick(int tick) {
        if (groups.isEmpty()) return;
        boolean enabled=Catalog.current().spotlights;
        List<SpotlightEntity> updates=null;
        for (var entry:groups.entrySet()) {
            var group=entry.getValue();
            var key=entry.getKey();
            int next=enabled && key!=null?ChannelClocks.lightRun(key,tick):0;
            int brightness=next==0?0:Catalog.current().spotlightBrightness;
            if (!group.dirty && group.run==next && brightness==group.brightness) continue;
            group.run=next;
            group.brightness=brightness;
            group.dirty=false;
            if (updates==null) updates=new ArrayList<>();
            updates.addAll(group.lamps);
        }
        // World updates can load/unload block entities and mutate the subscriber sets.
        if (updates!=null) for (var lamp:updates) {
            var group=groups.get(lamp.channel);
            if (group!=null) lamp.signal(group.run,group.run==0?0:ChannelClocks.lightStart(lamp.channel),group.brightness);
        }
    }
    static void clear() {groups.clear();}
    private void signal(int next,long time,int brightness) {
        if (isRemoved() || !(level instanceof ServerLevel server)) return;
        var state=getBlockState();
        boolean lit=next!=0, relight=state.getValue(SpotlightBlock.LIT)!=lit ||
            state.getValue(SpotlightBlock.BRIGHTNESS)!=brightness;
        if (!relight && next==run && time==start) return;
        run=next;
        start=time;
        // Keep the light engine and chunk mesh independent of the music envelope.
        if (relight) server.setBlock(worldPosition,state.setValue(SpotlightBlock.LIT,lit).setValue(SpotlightBlock.BRIGHTNESS,brightness),Block.UPDATE_CLIENTS);
        else server.sendBlockUpdated(worldPosition,state,state,Block.UPDATE_CLIENTS);
    }
    private void changed() {
        setChanged();
        level.sendBlockUpdated(worldPosition,getBlockState(),getBlockState(),Block.UPDATE_CLIENTS);
    }
    void cycle(ServerPlayer player) {
        if (!(level instanceof ServerLevel server) || player.level()!=server || !player.isAlive() || player.isSpectator()
                || !player.isWithinBlockInteractionRange(worldPosition,.5) || !player.mayInteract(server,worldPosition)
                || !player.mayBuild() || !player.getMainHandItem().isEmpty() || server.getBlockEntity(worldPosition)!=this) return;
        if (!Catalog.current().spotlights) {player.sendOverlayMessage(Component.literal("服务器已关闭射灯"));return;}
        mode=Mode.read(mode.ordinal()+1);
        changed();
        player.sendOverlayMessage(Component.literal("射灯 · "+mode.label+(channel==null?" · 请在调谐台接入频道":" · 频道 "+code())));
    }
    @Override protected void applyImplicitComponents(DataComponentGetter components) {
        super.applyImplicitComponents(components);
        bind(components.get(CloudVinyl.SPOTLIGHT_CHANNEL));
    }
    @Override protected void collectImplicitComponents(DataComponentMap.Builder builder) {
        super.collectImplicitComponents(builder);
        if (channel!=null) builder.set(CloudVinyl.SPOTLIGHT_CHANNEL,channel);
    }
    @Override protected void saveAdditional(ValueOutput output) {
        super.saveAdditional(output);
        if (channel!=null) output.store("channel",UUIDUtil.CODEC,channel);
        output.putInt("motion",mode.ordinal());
    }
    @Override protected void loadAdditional(ValueInput input) {
        super.loadAdditional(input);
        mode=Mode.read(input.getIntOr("motion",0));
        if (level!=null && level.isClientSide()) {
            channel=input.read("channel",UUIDUtil.CODEC).orElse(null);
            run=input.getIntOr("run",0);
            start=input.getLongOr("start",0);
        } else bind(input.read("channel",UUIDUtil.CODEC).orElse(null));
    }
    @Override public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        var tag=new CompoundTag();
        if (channel!=null) tag.store("channel",UUIDUtil.CODEC,channel);
        tag.putInt("motion",mode.ordinal());
        if (run!=0) {tag.putInt("run",run);tag.putLong("start",start);}
        return tag;
    }
    @Override public ClientboundBlockEntityDataPacket getUpdatePacket() {return ClientboundBlockEntityDataPacket.create(this);}
}
