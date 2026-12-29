package dev.limao.cloudvinyl;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static dev.limao.cloudvinyl.StationBlock.Phase;

/** A private tray of actual stacks, never a template for generating more discs. */
public final class StationEntity extends BlockEntity {
    public static final int CAPACITY=32;
    private final List<ItemStack> tray=new ArrayList<>();
    private final boolean channel;
    private UUID user;
    private String name="";
    private boolean loop,ready;
    private long due,cooldown;
    private int total;
    private View view=View.EMPTY;

    public record View(String title,String artist,String operator,int count,boolean loop,long due,int total,String code,boolean hasStandard) {
        static final View EMPTY=new View("","","",0,false,0,0,"",false);
        public int remaining(long time) {return Math.clamp(due-time,0,total);}
        public float progress(long time) {return total>0?1-remaining(time)/(float)total:0;}
    }
    public StationEntity(BlockPos pos,BlockState state) {
        super(CloudVinyl.STATION_ENTITY,pos,state);
        channel=state.getBlock() instanceof StationBlock b && b.channel();
    }
    public View view() {return view;}
    public int count() {return tray.size();}
    private boolean hasStandard() {
        for (var stack:tray) if (!Disc.read(stack).collector()) return true;
        return false;
    }
    public boolean allowed(net.minecraft.world.entity.player.Player player) {
        return user==null || user.equals(player.getUUID()) || player instanceof ServerPlayer sp && Workshop.operator(sp);
    }
    public Phase phase() {
        return tray.isEmpty()?Phase.EMPTY:ready?Phase.READY:due>0?Phase.WORKING:Phase.LOADED;
    }
    public int remaining() {return level==null || due==0?0:Math.clamp(due-level.getGameTime(),0,600);}
    private static void tell(ServerPlayer p,String text) {p.sendOverlayMessage(Component.literal(text));}
    public void use(ServerPlayer player,InteractionHand hand) {
        if (!(level instanceof ServerLevel server) || server!=player.level() || player.isSpectator() || !player.isAlive()
                || isRemoved() || !player.isWithinBlockInteractionRange(worldPosition,.5)
                || !player.mayInteract(server,worldPosition) || server.getBlockEntity(worldPosition)!=this) return;
        if (!allowed(player)) {tell(player,"正在由 "+name+" 使用");return;}
        if (server.getGameTime()<cooldown) return;
        if (phase()==Phase.WORKING) {
            tell(player,(channel?"编组中":"绑定中")+" · 还需 "+((remaining()+19)/20)+" 秒");
            return;
        }
        boolean sneak=player.isShiftKeyDown();
        var held=player.getItemInHand(hand);
        if (phase()==Phase.READY) {take(server,player); return;}
        // The main-hand callback runs first, even with a disc in the other
        // hand. A sneaking player adding that disc must not cancel the tray.
        if (Disc.read(held)==null && hand==InteractionHand.MAIN_HAND && Disc.read(player.getOffhandItem())!=null)
            held=player.getOffhandItem();
        // Reloading the policy must never block collection or cancellation.
        // Jobs already started run to completion. Recheck an idle tray because
        // a standard disc may have been loaded before a reload or a restart.
        if (channel && !tray.isEmpty() && held.isEmpty() && sneak) {take(server,player);return;}
        boolean standardAllowed=Catalog.current().allowsStandard(channel);
        if (channel && !standardAllowed && hasStandard()) {
            tell(player,"调谐台已禁用标准版唱片 · 潜行空手右键退回整组");return;
        }
        if (held.isEmpty() && channel && !tray.isEmpty()) {
            if (tray.size()<2) {tell(player,"至少需要两张同曲唱片 · 潜行空手右键退回");return;}
            start(server,player);
            return;
        }
        var disc=Disc.read(held);
        if (disc!=null && !disc.collector() && !standardAllowed) {
            tell(player,channel?"调谐台仅允许典藏版唱片":"铭刻台仅允许典藏版唱片");return;
        }
        if (disc==null || channel && !sneak) {
            tell(player,channel?"潜行右键逐张放入同曲唱片 · 第一张为主控":"手持云胶唱片右键绑定 · 潜行右键同时开启循环");return;
        }
        if (!disc.stamp().allows(player)) {tell(player,"这张唱片已绑定给 "+disc.stamp().ownerLabel());return;}
        if (!tray.isEmpty() && disc.track().id()!=Disc.read(tray.getFirst()).track().id()) {
            tell(player,"只能放入同一首歌 · 当前歌曲 #"+Disc.read(tray.getFirst()).track().id());return;
        }
        if (tray.size()>=CAPACITY) {tell(player,"已放满 "+CAPACITY+" 张 · 空手右键开始");return;}
        if (tray.isEmpty()) {
            user=player.getUUID();
            name=player.getGameProfile().name();
            loop=!channel && sneak;
        }
        tray.add(held.split(1));
        player.getInventory().setChanged();
        server.playSound(null,worldPosition,SoundEvents.CHISELED_BOOKSHELF_INSERT,SoundSource.BLOCKS,.7f,1f);
        if (channel) {
            refresh(server);
            tell(player,count()==1?"已放入主控唱片 · 继续潜行右键放入同曲唱片":"已放入 "+count()+" 张 · 第一张为主控，空手右键开始");
        } else start(server,player);
    }
    private void start(ServerLevel server,ServerPlayer p) {
        total=(15+server.getRandom().nextInt(16))*20;
        due=server.getGameTime()+total;
        refresh(server);
        server.playSound(null,worldPosition,SoundEvents.COPPER_BULB_TURN_ON,SoundSource.BLOCKS,.6f,1.2f);
        tell(p,(channel?"正在为 "+count()+" 张唱片编组":loop?"正在绑定并开启循环":"正在绑定")+" · "+total/20+" 秒后右键取回");
    }
    void wake(ServerLevel server) {
        if (isRemoved()) return;
        if (phase()==Phase.WORKING && remaining()==0) {
            UUID group=channel?UUID.randomUUID():null;
            // Tray order survives a save. Never infer control from the order
            // of inventory slots, jukebox insertion or block entity ticks.
            for (int i=0;i<tray.size();i++) {
                var stack=tray.get(i);
                Disc d=Disc.read(stack);
                d.stamp(stack,channel?d.stamp().tune(group,i==0?Stamp.Role.MASTER:Stamp.Role.FOLLOWER)
                    :d.stamp().bind(user,name,loop));
            }
            due=0;total=0;ready=true;
            server.sendParticles(ParticleTypes.NOTE,worldPosition.getX()+.5,worldPosition.getY()+1.1,
                worldPosition.getZ()+.5,3,.12,.03,.12,0);
            server.playSound(null,worldPosition,SoundEvents.COPPER_BULB_TURN_OFF,SoundSource.BLOCKS,.75f,1.5f);
            refresh(server);
        } else if (getBlockState().getValue(StationBlock.PHASE)!=phase()) refresh(server);
    }
    private void take(ServerLevel server,ServerPlayer p) {
        var inv=p.getInventory();
        long free=inv.getNonEquipmentItems().stream().filter(ItemStack::isEmpty).count();
        if (free<count()) {tell(p,"请再腾出 "+(count()-free)+" 格背包空间，唱片仍在机器里");return;}
        int size=count();
        boolean finished=ready;
        for (var stack:tray) inv.setItem(inv.getFreeSlot(),stack);
        inv.setChanged();
        clear();
        cooldown=server.getGameTime()+6;
        refresh(server);
        server.playSound(null,worldPosition,SoundEvents.CHISELED_BOOKSHELF_PICKUP,SoundSource.BLOCKS,.8f,1.1f);
        tell(p,(finished?"已取回 ":"已取消并退回 ")+size+" 张唱片"+(finished && channel?" · 金冠为主控":""));
    }
    private void clear() {
        tray.clear();user=null;name="";loop=false;ready=false;total=0;due=0;
    }
    private void refresh(ServerLevel server) {
        setChanged();
        var old=getBlockState();
        if (old.getValue(StationBlock.PHASE)!=phase())
            server.setBlockAndUpdate(worldPosition,old.setValue(StationBlock.PHASE,phase()));
        else server.sendBlockUpdated(worldPosition,old,old,Block.UPDATE_CLIENTS);
    }
    @Override public void preRemoveSideEffects(BlockPos pos,BlockState state) {
        if (level instanceof ServerLevel server) {
            for (var stack:tray) {
                var drop=new ItemEntity(server,pos.getX()+.5,pos.getY()+.6,pos.getZ()+.5,stack);
                drop.setDefaultPickUpDelay();
                if (user!=null) drop.setTarget(user);
                server.addFreshEntity(drop);
            }
            clear();
        }
        super.preRemoveSideEffects(pos,state);
    }
    @Override public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        var tag=new CompoundTag();
        if (!tray.isEmpty()) {
            var disc=Disc.read(tray.getFirst());
            tag.putString("title",disc.track().title());
            tag.putString("artist",disc.track().artist());
            tag.putString("operator",name);
            tag.putInt("size",count());
            // Sync the tray's contents as a flag, not the policy. An OP can
            // change that policy without causing any block entity update.
            if (channel && phase()==Phase.LOADED && hasStandard()) tag.putBoolean("standard",true);
            if (channel && ready) tag.putString("code",disc.stamp().code());
            if (loop) tag.putBoolean("repeat",true);
            if (due>0) {tag.putLong("due",due);tag.putInt("total",total);}
        }
        return tag;
    }
    @Override public ClientboundBlockEntityDataPacket getUpdatePacket() {return ClientboundBlockEntityDataPacket.create(this);}
    @Override protected void saveAdditional(ValueOutput output) {
        super.saveAdditional(output);
        if (tray.isEmpty()) return;
        output.store("records",ItemStack.CODEC.listOf(),tray);
        if (user!=null) output.store("user",UUIDUtil.CODEC,user);
        output.putString("operator",name);
        output.putBoolean("repeat",loop);
        output.putBoolean("ready",ready);
        output.putLong("due",due);
        output.putInt("total",total);
    }
    @Override protected void loadAdditional(ValueInput input) {
        super.loadAdditional(input);
        if (level!=null && level.isClientSide()) {
            view=new View(input.getStringOr("title",""),input.getStringOr("artist",""),input.getStringOr("operator",""),
                Math.clamp(input.getIntOr("size",0),0,CAPACITY),input.getBooleanOr("repeat",false),input.getLongOr("due",0),
                Math.clamp(input.getIntOr("total",0),0,600),input.getStringOr("code",""),input.getBooleanOr("standard",false));
            return;
        }
        clear();
        for (var stack:input.listOrEmpty("records",ItemStack.CODEC)) {
            if (tray.size()==(channel?CAPACITY:1)) break;
            if (Disc.read(stack)!=null) tray.add(stack.copyWithCount(1));
        }
        if (tray.isEmpty()) return;
        user=input.read("user",UUIDUtil.CODEC).orElse(null);
        name=input.getStringOr("operator","");
        loop=!channel && input.getBooleanOr("repeat",false);
        ready=input.getBooleanOr("ready",false);
        due=ready?0:input.getLongOr("due",0);
        total=Math.clamp(input.getIntOr("total",0),0,600);
        long id=Disc.read(tray.getFirst()).track().id();
        if (user==null || channel && due>0 && tray.size()<2 || !channel && due<=0 ||
                tray.stream().anyMatch(s->Disc.read(s).track().id()!=id)) {
            // Malformed or edited jobs can be reclaimed, never used to create an invalid group.
            due=0;total=0;ready=true;
        }
    }
}
