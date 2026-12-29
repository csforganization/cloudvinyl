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
    private final boolean channel,unsealer;
    private UUID user;
    private String name="";
    private boolean loop,ready,detach;
    private long due,cooldown;
    private int total;
    private View view=View.EMPTY;

    public record View(String title,String artist,String operator,int count,boolean loop,long due,int total,String code,
                       boolean hasStandard,int blanks,int lights,boolean differentSongs,boolean detach,boolean unchanged) {
        static final View EMPTY=new View("","","",0,false,0,0,"",false,0,0,false,false,false);
        public int remaining(long time) {return Math.clamp(due-time,0,total);}
        public float progress(long time) {return total>0?1-remaining(time)/(float)total:0;}
    }
    public StationEntity(BlockPos pos,BlockState state) {
        super(CloudVinyl.STATION_ENTITY,pos,state);
        channel=state.getBlock() instanceof StationBlock b && b.channel();
        unsealer=state.getBlock() instanceof StationBlock b && b.unsealer();
    }
    public View view() {return view;}
    public int count() {return tray.size();}
    private boolean acceptsItem(ItemStack stack) {
        return Disc.read(stack)!=null || unsealer && Receiver.channel(stack)!=null || channel && (stack.getItem()==CloudVinyl.BLANK || stack.getItem()==CloudVinyl.SPOTLIGHT_ITEM);
    }
    public boolean allowed(net.minecraft.world.entity.player.Player player) {
        return user==null || user.equals(player.getUUID()) || player instanceof ServerPlayer sp && Workshop.operator(sp);
    }
    public Phase phase() {
        return tray.isEmpty()?Phase.EMPTY:ready?Phase.READY:due>0?Phase.WORKING:Phase.LOADED;
    }
    public int remaining() {return level==null || due==0?0:Math.clamp(due-level.getGameTime(),0,600);}
    private static void tell(ServerPlayer p,String text) {p.sendOverlayMessage(Component.literal(text));}
    boolean reachable(ServerPlayer player) {
        return level instanceof ServerLevel server && server==player.level() && !player.isSpectator() && player.isAlive()
            && !isRemoved() && player.isWithinBlockInteractionRange(worldPosition,.5)
            && server.hasChunkAt(worldPosition) && player.mayInteract(server,worldPosition)
            && server.getBlockEntity(worldPosition)==this;
    }
    public void use(ServerPlayer player,InteractionHand hand) {
        if (!reachable(player)) return;
        if (!allowed(player)) {tell(player,"正在由 "+name+" 使用");return;}
        if (level.getGameTime()<cooldown) return;
        boolean sneak=player.isShiftKeyDown();
        var held=player.getItemInHand(hand);
        if (!acceptsItem(held) && hand==InteractionHand.MAIN_HAND && acceptsItem(player.getOffhandItem()))
            held=player.getOffhandItem();
        if (phase()==Phase.READY) {tell(player,take(player,-1));return;}
        if (phase()==Phase.WORKING) {
            if (channel && !sneak) TuningPanel.open(player,this);
            else tell(player,(channel?detach?"解除调谐中":"编组中":unsealer?"解印中":"绑定中")+" · 还需 "+((remaining()+19)/20)+" 秒");
            return;
        }
        if (!channel) {
            tell(player,insert(player,held,false,sneak));
            return;
        }
        if (!tray.isEmpty() && held.isEmpty()) {
            if (!sneak && new TuningPlan(tray).unchanged()) TuningPanel.open(player,this);
            else tell(player,sneak?take(player,-1):begin(player,false));
        } else if (sneak || held.getItem()==CloudVinyl.BLANK && Receiver.channel(held)==null
                || held.getItem()==CloudVinyl.SPOTLIGHT_ITEM && SpotlightEntity.channel(held)==null) {
            tell(player,insert(player,held,!sneak,false));
        } else {
            TuningPanel.open(player,this);
        }
    }
    private String insert(ServerPlayer player,ItemStack held,boolean bulk,boolean repeat) {
        var server=(ServerLevel)level;
        var policy=Catalog.current();
        var plan=channel?new TuningPlan(tray):null;
        if (channel && plan.blocked(policy)!=null)
            return plan.blocked(policy)+" · 潜行空手右键退回整组";
        var disc=Disc.read(held);
        if (unsealer) {
            if (!acceptsItem(held)) return "手持带标记的唱片或接收盘右键解印";
            if (disc!=null && !disc.collector() && !policy.allowStandardUnsealer) return "解印台尚未开放标准版唱片";
            if (disc!=null && !disc.stamp().bound() && disc.stamp().channel().isEmpty()) return "这张唱片没有需要清除的标记";
        } else if (disc!=null && !disc.collector() && !policy.allowsStandard(channel))
            return channel?"调谐台仅允许典藏版唱片":"铭刻台仅允许典藏版唱片";
        if (!acceptsItem(held)) return channel?"空手右键空台打开面板 · 潜行右键逐件放入唱片或射灯":
            "手持云胶唱片右键绑定 · 潜行右键同时开启循环";
        if (disc!=null && !disc.stamp().allows(player)) return "这张唱片已绑定给 "+disc.stamp().ownerLabel();
        if (tray.size()>=CAPACITY) return "已放满 "+CAPACITY+" 件 · 空手右键开始";
        if (channel) {
            plan.include(held);
            String error=plan.blocked(policy);
            if (error==null) error=plan.invalid();
            if (error!=null) return error;
        }
        if (tray.isEmpty()) {
            user=player.getUUID();
            name=player.getGameProfile().name();
            loop=!channel && !unsealer && repeat;
        }
        int amount=bulk && disc==null?Math.min(held.getCount(),CAPACITY-count()-(plan.hasKey()?0:1)):1;
        for (int i=0;i<amount;i++) tray.add(held.split(1));
        player.getInventory().setChanged();
        server.playSound(null,worldPosition,SoundEvents.CHISELED_BOOKSHELF_INSERT,SoundSource.BLOCKS,.7f,1f);
        if (!channel) return start(false);
        refresh(server);
        String info=plan.code().isEmpty()?"":" · 频道 "+plan.code();
        String next=plan.unchanged()?"空手右键管理频道":!plan.hasKey()?"请放入有曲目的唱片":
            count()==1?"继续放入唱片或射灯":"空手右键开始";
        return "已放入 "+count()+(plan.lights()>0?" 件":" 张")+info+" · "+next;
    }
    private String begin(ServerPlayer p,boolean unlink) {
        var plan=new TuningPlan(tray);
        String error=plan.blocked(Catalog.current());
        if (error!=null) return error+" · 潜行空手右键退回整组";
        if (unlink) {
            if (!plan.detachable()) return "请只放入同一频道的已调谐物品";
        } else {
            error=plan.cannotStart();
            if (error!=null) return error+" · 潜行空手右键退回";
        }
        for (var stack:tray) {
            var disc=Disc.read(stack);
            if (disc!=null && !disc.stamp().allows(p)) return "这张唱片已绑定给 "+disc.stamp().ownerLabel();
        }
        return start(unlink);
    }
    private String start(boolean unlink) {
        var server=(ServerLevel)level;
        detach=unlink;
        total=(15+server.getRandom().nextInt(16))*20;
        due=server.getGameTime()+total;
        refresh(server);
        server.playSound(null,worldPosition,SoundEvents.COPPER_BULB_TURN_ON,SoundSource.BLOCKS,.6f,1.2f);
        return (channel?"正在为 "+count()+" 件物品"+(detach?"解除调谐":"编组"):unsealer?"正在解除绑定、循环和调谐":loop?"正在绑定并开启循环":"正在绑定")
            +" · "+total/20+" 秒后右键取回";
    }

    /** Only called through a server-owned, revision checked tuning view. */
    String edit(ServerPlayer player,String action,int slot) {
        if (!channel || phase()==Phase.WORKING) return "调谐台正在工作";
        if (action.equals("take")) return tray.isEmpty()?"托盘是空的":take(player,-1);
        if (ready) return "请先取回成品";
        return switch(action) {
            case "one","stack" -> {
                var inventory=player.getInventory().getNonEquipmentItems();
                if (slot<0 || slot>=inventory.size()) yield "背包格无效";
                int before=count();
                String result=insert(player,inventory.get(slot),action.equals("stack"),false);
                yield before==count()?result:"已放入 "+(count()-before)+" 件 · 托盘共 "+count()+" 件";
            }
            case "back","first" -> {
                if (slot<0 || slot>=tray.size()) yield "托盘已变化";
                if (action.equals("back")) yield take(player,slot);
                if (Disc.read(tray.get(slot))==null) yield "只有有曲目的唱片可以成为主控";
                tray.addFirst(tray.remove(slot));
                refresh((ServerLevel)level);
                yield "已移到第一格";
            }
            case "start","detach" -> begin(player,action.equals("detach"));
            default -> "未知操作";
        };
    }
    TuningPanel.State panel(long session,long revision,String message) {
        var plan=new TuningPlan(tray);
        var roles=plan.roles(tray);
        var slots=new ArrayList<TuningPanel.Slot>(tray.size());
        for (int i=0;i<tray.size();i++) {
            var stack=tray.get(i);
            var disc=Disc.read(stack);
            var stamp=disc==null?Stamp.NONE:disc.stamp();
            boolean lamp=stack.getItem()==CloudVinyl.SPOTLIGHT_ITEM;
            boolean tuned=SpotlightEntity.channel(stack)!=null || stamp.channel().isPresent() || Receiver.channel(stack)!=null;
            var role=lamp?Stamp.Role.NONE:ready?disc==null?tuned?Stamp.Role.RECEIVER:Stamp.Role.NONE:stamp.role()
                :detach?Stamp.Role.NONE:roles.get(i);
            slots.add(new TuningPanel.Slot(disc==null?null:disc.track(),disc!=null && disc.collector(),
                role,tuned,stamp.ownerLabel(),stamp.loop(),lamp));
        }
        var blocked=plan.blocked(Catalog.current());
        return new TuningPanel.State(session,revision,worldPosition.asLong(),phase(),due,total,detach,
            plan.detachable() && blocked==null,plan.reorder(),plan.code(),slots,
            blocked!=null?blocked:plan.cannotStart(),message);
    }
    void wake(ServerLevel server) {
        if (isRemoved()) return;
        if (phase()==Phase.WORKING && remaining()==0) {
            if (channel) new TuningPlan(tray).finish(tray,detach);
            else {
                var stack=tray.getFirst();
                var disc=Disc.read(stack);
                if (unsealer && disc==null) Receiver.detach(stack);
                else disc.stamp(stack,unsealer?Stamp.NONE:disc.stamp().bind(user,name,loop));
            }
            due=0;total=0;ready=true;
            server.sendParticles(ParticleTypes.NOTE,worldPosition.getX()+.5,worldPosition.getY()+1.1,
                worldPosition.getZ()+.5,3,.12,.03,.12,0);
            server.playSound(null,worldPosition,SoundEvents.COPPER_BULB_TURN_OFF,SoundSource.BLOCKS,.75f,1.5f);
            refresh(server);
        } else if (getBlockState().getValue(StationBlock.PHASE)!=phase()) refresh(server);
    }
    private String take(ServerPlayer p,int index) {
        var server=(ServerLevel)level;
        var inv=p.getInventory();
        var selected=index<0?tray:List.of(tray.get(index));
        // Simulate the complete withdrawal before touching either inventory.
        // A blank stack loaded one at a time must fit back into the same slots.
        var slots=new ArrayList<>(inv.getNonEquipmentItems());
        int capacity=slots.size();
        for (var stack:selected) {
            int slot=-1;
            for (int i=0;i<slots.size();i++) {
                var old=slots.get(i);
                if (old.isEmpty()) {if (slot<0) slot=i;continue;}
                if (old.getCount()<old.getMaxStackSize() && ItemStack.isSameItemSameComponents(old,stack)) {
                    slot=i;
                    break;
                }
            }
            if (slot<0) slots.add(stack);
            else if (slots.get(slot).isEmpty()) slots.set(slot,stack);
            else slots.set(slot,slots.get(slot).copyWithCount(slots.get(slot).getCount()+1));
        }
        if (slots.size()>capacity) {
            return "请再腾出 "+(slots.size()-capacity)+" 格背包空间，物品仍在机器里";
        }
        int size=selected.size();
        boolean finished=ready,unlinked=detach;
        boolean lights=selected.stream().anyMatch(s->s.getItem()==CloudVinyl.SPOTLIGHT_ITEM);
        for (int i=0;i<capacity;i++) if (slots.get(i)!=inv.getItem(i)) inv.setItem(i,slots.get(i));
        inv.setChanged();
        if (index>=0) tray.remove(index);
        if (index<0 || tray.isEmpty()) {
            clear();
            cooldown=server.getGameTime()+6;
        }
        refresh(server);
        server.playSound(null,worldPosition,SoundEvents.CHISELED_BOOKSHELF_PICKUP,SoundSource.BLOCKS,.8f,1.1f);
        return (finished?"已取回 ":index<0?"已取消并退回 ":"已退回 ")+size+(lights?" 件物品":" 张唱片")
            +(finished && unsealer?" · 已清除全部标记":finished && channel?unlinked?" · 已解除调谐":lights?" · 射灯跟随主控":" · 金冠为主控":"");
    }
    private void clear() {
        tray.clear();user=null;name="";loop=false;ready=false;detach=false;total=0;due=0;
    }
    private void refresh(ServerLevel server) {
        setChanged();
        var old=getBlockState();
        if (old.getValue(StationBlock.PHASE)!=phase())
            server.setBlockAndUpdate(worldPosition,old.setValue(StationBlock.PHASE,phase()));
        else server.sendBlockUpdated(worldPosition,old,old,Block.UPDATE_CLIENTS);
        if (channel) TuningPanel.changed(this);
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
            var plan=new TuningPlan(tray);
            var disc=plan.first();
            if (disc!=null) {
                tag.putString("title",disc.track().title());
                tag.putString("artist",disc.track().artist());
            }
            tag.putString("operator",name);
            tag.putInt("size",count());
            if (unsealer && plan.blanks()>0) tag.putInt("blanks",plan.blanks());
            if (unsealer && !plan.code().isEmpty()) tag.putString("code",plan.code());
            if (channel) {
                // Send contents, never policy. A policy toggle needs no chunk updates.
                if (phase()==Phase.LOADED && plan.standard()) tag.putBoolean("standard",true);
                if (plan.lights()>0) tag.putInt("lights",plan.lights());
                if (plan.blanks()>0) tag.putInt("blanks",plan.blanks());
                if (plan.differentSongs()) tag.putBoolean("multiple",true);
                if (phase()==Phase.LOADED && plan.unchanged()) tag.putBoolean("unchanged",true);
                if (!plan.code().isEmpty()) tag.putString("code",plan.code());
            }
            if (detach) tag.putBoolean("detach",true);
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
        if (detach) output.putBoolean("detach",true);
        output.putLong("due",due);
        output.putInt("total",total);
    }
    @Override protected void loadAdditional(ValueInput input) {
        super.loadAdditional(input);
        if (level!=null && level.isClientSide()) {
            view=new View(input.getStringOr("title",""),input.getStringOr("artist",""),input.getStringOr("operator",""),
                Math.clamp(input.getIntOr("size",0),0,CAPACITY),input.getBooleanOr("repeat",false),input.getLongOr("due",0),
                Math.clamp(input.getIntOr("total",0),0,600),input.getStringOr("code",""),input.getBooleanOr("standard",false),
                Math.clamp(input.getIntOr("blanks",0),0,CAPACITY),Math.clamp(input.getIntOr("lights",0),0,CAPACITY),input.getBooleanOr("multiple",false),
                input.getBooleanOr("detach",false),input.getBooleanOr("unchanged",false));
            return;
        }
        clear();
        for (var stack:input.listOrEmpty("records",ItemStack.CODEC)) {
            if (tray.size()==(channel?CAPACITY:1)) break;
            if (acceptsItem(stack) || unsealer && stack.getItem()==CloudVinyl.BLANK) tray.add(stack.copyWithCount(1));
        }
        if (tray.isEmpty()) return;
        user=input.read("user",UUIDUtil.CODEC).orElse(null);
        name=input.getStringOr("operator","");
        loop=!channel && !unsealer && input.getBooleanOr("repeat",false);
        ready=input.getBooleanOr("ready",false);
        due=ready?0:input.getLongOr("due",0);
        total=Math.clamp(input.getIntOr("total",0),0,600);
        detach=channel && (due>0 || ready) && input.getBooleanOr("detach",false);
        var plan=channel?new TuningPlan(tray):null;
        if (user==null || !channel && due<=0 || unsealer && !acceptsItem(tray.getFirst()) ||
                channel && due>0 && (detach?!plan.detachable():plan.cannotStart()!=null)) {
            // Malformed or edited jobs can be reclaimed, never used to create an invalid group.
            due=0;total=0;ready=true;
        }
    }
}
