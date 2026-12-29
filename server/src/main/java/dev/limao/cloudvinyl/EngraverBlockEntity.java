package dev.limao.cloudvinyl;

import dev.limao.cloudvinyl.music.Track;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/** Server-owned turntable. The binding outlives a run. The slot holds exactly
 * one real input or output, so a break and an eject cannot duplicate it. */
public final class EngraverBlockEntity extends BlockEntity {
    private Track bound;
    private ItemStack slot=ItemStack.EMPTY;
    private long finishTick,revision,nextInsert;
    private int jobTicks;
    private EngraverReadout readout=EngraverReadout.EMPTY;
    boolean checking;
    public EngraverBlockEntity(BlockPos pos,BlockState state) {
        super(CloudVinyl.PRESS_ENTITY,pos,state);
    }
    public Track bound() { return bound; }
    long revision() { return revision; }
    public EngraverBlock.Phase phase() {
        if (slot.getItem()==CloudVinyl.RECORD) return EngraverBlock.Phase.READY;
        if (!slot.isEmpty()) return EngraverBlock.Phase.WORKING;
        return bound==null?EngraverBlock.Phase.EMPTY:EngraverBlock.Phase.BOUND;
    }
    public int remaining() {
        return level==null || slot.isEmpty() || finishTick==0?0:Math.clamp(finishTick-level.getGameTime(),0,300);
    }
    boolean canChange() { return slot.isEmpty() && !checking; }
    public boolean bind(Track track) {
        if (!(level instanceof ServerLevel server) || isRemoved() || !canChange()) return false;
        bound=track;
        changed(server);
        server.playSound(null,worldPosition,SoundEvents.COPPER_BULB_TURN_ON,SoundSource.BLOCKS,.45f,1.25f);
        return true;
    }
    public boolean start(ItemStack held) {
        if (!(level instanceof ServerLevel server) || isRemoved() || !canChange() || bound==null ||
                !Catalog.current().accepts(bound) || server.getGameTime()<nextInsert ||
                held.isEmpty() || held.getItem()!=CloudVinyl.BLANK || Receiver.channel(held)!=null) return false;
        slot=held.split(1);
        jobTicks=(5+server.getRandom().nextInt(11))*20;
        finishTick=server.getGameTime()+jobTicks;
        changed(server);
        server.playSound(null,worldPosition,SoundEvents.CHISELED_BOOKSHELF_INSERT,SoundSource.BLOCKS,.8f,.9f);
        return true;
    }
    /** Complete on the server deadline, including the first active tick after a long unload. */
    void wake(ServerLevel server) {
        if (isRemoved()) return;
        if (phase()==EngraverBlock.Phase.WORKING) {
            if (remaining()==0) {
                finishTick=0;
                jobTicks=0;
                // A world edit, invalid binding or an administrator changing
                // the rules mid-job must return the input instead of losing it.
                if (bound==null || Receiver.channel(slot)!=null || !Catalog.current().accepts(bound)) {
                    if (!drop(server)) {
                        finishTick=server.getGameTime()+20;
                        changed(server);
                        return;
                    }
                } else {
                    slot=new Disc(bound,false).stack();
                    server.sendParticles(ParticleTypes.NOTE,worldPosition.getX()+.5,worldPosition.getY()+1.12,
                        worldPosition.getZ()+.5,3,.12,.03,.12,0);
                }
                changed(server);
                server.playSound(null,worldPosition,SoundEvents.COPPER_BULB_TURN_OFF,SoundSource.BLOCKS,.75f,1.5f);
            }
        }
        if (getBlockState().getValue(EngraverBlock.PHASE)!=phase()) changed(server);
    }
    public boolean eject() {
        if (!(level instanceof ServerLevel server) || isRemoved() || phase()!=EngraverBlock.Phase.READY) return false;
        if (!drop(server)) return false;
        nextInsert=server.getGameTime()+10;
        changed(server);
        server.playSound(null,worldPosition,SoundEvents.CHISELED_BOOKSHELF_PICKUP,SoundSource.BLOCKS,.8f,1.1f);
        return true;
    }
    private boolean drop(ServerLevel server) {
        if (slot.isEmpty()) return false;
        var item=new ItemEntity(server,worldPosition.getX()+.5,worldPosition.getY()+1.04,
            worldPosition.getZ()+.5,slot,0,.19,0);
        item.setDefaultPickUpDelay();
        if (!server.addFreshEntity(item)) return false;
        slot=ItemStack.EMPTY;
        return true;
    }
    private void changed(ServerLevel server) {
        revision++;
        setChanged();
        var state=getBlockState();
        if (state.getValue(EngraverBlock.PHASE)!=phase())
            server.setBlockAndUpdate(worldPosition,state.setValue(EngraverBlock.PHASE,phase()));
        else // A replacement binding leaves the same block state.
            server.sendBlockUpdated(worldPosition,state,state,Block.UPDATE_CLIENTS);
        Workshop.machineChanged(this);
    }
    public EngraverReadout readout() { return readout; }
    // Chunk load and actual transitions only. Never send the saved disc stack.
    @Override public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        return new EngraverReadout(bound==null?"":bound.title(),bound==null?"":bound.artist(),
            finishTick,jobTicks).toTag();
    }
    @Override public ClientboundBlockEntityDataPacket getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
    @Override public void preRemoveSideEffects(BlockPos pos,BlockState oldState) {
        if (level instanceof ServerLevel server && !slot.isEmpty()) drop(server);
        super.preRemoveSideEffects(pos,oldState);
    }
    @Override protected void saveAdditional(ValueOutput output) {
        super.saveAdditional(output);
        if (bound!=null) output.store("song",Track.CODEC,bound);
        if (!slot.isEmpty()) output.store("disc",ItemStack.CODEC,slot);
        if (finishTick>0) output.putLong("finish_tick",finishTick);
        if (jobTicks>0) output.putInt("job_ticks",jobTicks);
    }
    @Override protected void loadAdditional(ValueInput input) {
        super.loadAdditional(input);
        if (level!=null && level.isClientSide()) {
            readout=EngraverReadout.read(input);
            return;
        }
        bound=input.read("song",Track.CODEC).orElse(null);
        slot=input.read("disc",ItemStack.CODEC).orElse(ItemStack.EMPTY);
        var disc=Disc.read(slot);
        if (!slot.isEmpty() && slot.getItem()!=CloudVinyl.BLANK && (disc==null || disc.collector()))
            slot=ItemStack.EMPTY;
        if (!slot.isEmpty()) slot.setCount(1);
        finishTick=slot.getItem()==CloudVinyl.BLANK?input.getLongOr("finish_tick",0):0;
        jobTicks=finishTick>0?input.getIntOr("job_ticks",0):0;
        checking=false;
        revision++;
    }
}
