package dev.limao.cloudvinyl;

import com.mojang.serialization.JsonOps;
import dev.limao.cloudvinyl.music.Track;
import net.fabricmc.fabric.api.attachment.v1.AttachmentTarget;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.JukeboxPlayable;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.UUID;

import static dev.limao.cloudvinyl.Stamp.Role.*;
import static dev.limao.cloudvinyl.StationBlock.Phase.*;

public final class TuningTests {
    private static final Track A=new Track(76101,"A","Fixture",1500);
    private static final Track B=new Track(76102,"B","Fixture",3000);
    private static final BlockPos POS=new BlockPos(1,1,1);
    private static ItemStack blank() {return new ItemStack(CloudVinyl.BLANK);}
    private static ItemStack receiver(UUID id) {
        var stack=blank();
        Receiver.tune(stack,id);
        return stack;
    }
    private static ItemStack master(Track t,UUID group,boolean gold) {
        return new Disc(t,gold,Stamp.NONE.tune(group,MASTER)).stack();
    }
    private static JukeboxBlockEntity box(GameTestHelper h,BlockPos pos) {
        h.setBlock(pos,Blocks.JUKEBOX);
        return h.getBlockEntity(pos,JukeboxBlockEntity.class);
    }
    @SuppressWarnings("removal")
    private static ServerPlayer user(GameTestHelper h) {
        var player=h.makeMockServerPlayerInLevel();
        player.setPos(Vec3.atCenterOf(h.absolutePos(POS)).add(0,0,1.8));
        return player;
    }
    private static StationEntity tuner(GameTestHelper h) {
        h.setBlock(POS,CloudVinyl.CHANNEL);
        return h.getBlockEntity(POS,StationEntity.class);
    }
    @GameTest public void receiverComponents(GameTestHelper h) {
        var id=UUID.randomUUID();
        var ops=h.getLevel().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        var plain=blank();
        h.assertFalse(plain.has(DataComponents.JUKEBOX_PLAYABLE),"untuned blank is inert");
        var stack=receiver(id);
        stack.set(DataComponents.CUSTOM_NAME,Component.literal("Hall"));
        var data=ItemStack.CODEC.encodeStart(ops,stack).getOrThrow();
        var read=ItemStack.CODEC.parse(ops,data).getOrThrow();
        h.assertTrue(read.getItem()==CloudVinyl.BLANK && read.getMaxStackSize()==16 &&
            id.equals(Receiver.channel(read)) && read.has(DataComponents.JUKEBOX_PLAYABLE) &&
            !read.has(CloudVinyl.DISC) && !data.toString().contains("duration_ms"),"durable channel only");
        h.assertFalse(ItemStack.isSameItemSameComponents(stack,receiver(UUID.randomUUID())),"do not mix receiver stacks");
        h.setBlock(POS,CloudVinyl.PRESS);
        var press=h.getBlockEntity(POS,EngraverBlockEntity.class);
        h.assertTrue(press.bind(A) && !press.start(read) && read.getCount()==1,"never burn a tuned receiver");
        var cfg=new Catalog();
        cfg.collection.put(A.id(),A);
        cfg.recipes.put(A.id(),List.of("cloudvinyl:blank_record","","","","","","","",""));
        h.assertTrue(VinylRecipe.INSTANCE.result(CraftingInput.of(1,1,List.of(read)),cfg).isEmpty(),"recipe cannot consume receiver");
        Receiver.detach(read);
        plain.set(DataComponents.CUSTOM_NAME,Component.literal("Hall"));
        h.assertTrue(ItemStack.matches(plain,read),"detuning restores exact blank, including anvil name");
        h.assertFalse(VinylRecipe.INSTANCE.result(CraftingInput.of(1,1,List.of(read)),cfg).isEmpty(),"blank usable again");
        h.succeed();
    }
    @GameTest public void tuneAndExtend(GameTestHelper h) {
        var id=new UUID(101,1);
        var anchor=receiver(id);
        var cases=List.of(List.of(anchor,new Disc(B,true).stack()),List.of(new Disc(B,true).stack(),anchor),
            List.of(master(A,id,true),new Disc(B,true).stack()),List.of(new Disc(B,true).stack(),master(A,id,true)));
        for (var batch:cases) {
            var original=batch.stream().map(ItemStack::copy).toList();
            var plan=new TuningPlan(batch);
            h.assertTrue(plan.cannotStart()==null,"anchor may appear first or last");
            plan.finish(batch,false);
            for (int i=0;i<batch.size();i++) {
                var old=Disc.read(original.get(i));
                var disc=Disc.read(batch.get(i));
                if (old!=null && old.track().equals(B))
                    h.assertTrue(disc.stamp().master() && disc.stamp().channel().orElseThrow().equals(id),"new master inherits channel");
                else h.assertTrue(ItemStack.matches(original.get(i),batch.get(i)),"anchor unchanged");
            }
        }
        var mixed=List.of(blank(),new Disc(A,true).stack(),new Disc(A,false).stack(),new Disc(B,true).stack(),blank());
        var groups=new TuningPlan(mixed);
        h.assertTrue(groups.roles(mixed).equals(List.of(RECEIVER,MASTER,FOLLOWER,MASTER,RECEIVER)),"one master per song");
        groups.finish(mixed,false);
        var first=Receiver.channel(mixed.getFirst());
        h.assertTrue(first.equals(Receiver.channel(mixed.getLast())) && mixed.stream().map(Disc::read)
            .filter(java.util.Objects::nonNull).allMatch(d->d.stamp().channel().orElseThrow().equals(first)),"one new UUID");
        var conflict=new TuningPlan(List.of(master(A,id,true),receiver(new UUID(101,2))));
        h.assertTrue(conflict.invalid()!=null && !conflict.detachable(),"compare full UUID even for equal display codes");
        h.assertTrue(new TuningPlan(List.of(anchor,blank())).cannotStart()!=null,"no new receiver without a music disc");
        h.assertTrue(new TuningPlan(List.of(new Disc(A,true).stack(),new Disc(B,true).stack())).invalid()!=null,
            "fresh music-only channel still requires matching songs");
        h.succeed();
    }
    @GameTest public void bulkAndPolicy(GameTestHelper h) {
        var player=user(h);
        var table=tuner(h);
        var hand=InteractionHand.MAIN_HAND;
        var cfg=Catalog.current();
        boolean before=cfg.allowBlankTuner;
        try {
            cfg.allowBlankTuner=true;
            player.setItemInHand(hand,new ItemStack(CloudVinyl.BLANK,16));
            player.setShiftKeyDown(true);
            table.use(player,hand);
            h.assertTrue(table.count()==1 && player.getItemInHand(hand).getCount()==15,"sneak inserts one");
            player.setShiftKeyDown(false);
            table.use(player,hand);
            player.setItemInHand(hand,new ItemStack(CloudVinyl.BLANK,16));
            table.use(player,hand);
            h.assertTrue(table.count()==31 && player.getItemInHand(hand).getCount()==1,"bulk reserves a slot for music");
            table.use(player,hand);
            h.assertTrue(table.count()==31 && player.getItemInHand(hand).getCount()==1,"last slot protected");
            var inv=player.getInventory();
            inv.setItem(1,player.getMainHandItem());
            player.setItemInHand(hand,ItemStack.EMPTY);
            table.use(player,hand);
            h.assertTrue(table.phase()==LOADED,"all blank cannot start");
            player.setShiftKeyDown(true);
            player.setItemInHand(hand,new Disc(A,true).stack());
            table.use(player,hand);
            h.assertTrue(table.count()==32,"one music disc fits");
            cfg.allowBlankTuner=false;
            player.setShiftKeyDown(false);
            table.use(player,hand);
            h.assertTrue(table.phase()==LOADED,"recheck policy on start");
            for (int i=2;i<36;i++) inv.setItem(i,new ItemStack(Items.APPLE));
            player.setShiftKeyDown(true);
            table.use(player,hand);
            h.assertTrue(table.count()==32 && inv.getItem(1).getCount()==1,"no partial cancellation or stack mutation");
            inv.setItem(2,ItemStack.EMPTY);
            table.use(player,hand);
            h.assertTrue(table.count()==0 && inv.getItem(1).getCount()==16 && inv.getItem(0).getCount()==16
                && Disc.read(inv.getItem(2)).track().equals(A),"merge back with no loss after disable");
            var blocked=table.edit(player,"stack",0);
            h.assertTrue(table.count()==0 && blocked.contains("已禁用") && inv.getItem(0).getCount()==16,"panel respects toggle");
        } finally {cfg.allowBlankTuner=before;}
        h.succeed();
    }
    @GameTest(maxTicks=660) public void mixedTrayRestart(GameTestHelper h) {
        var p=user(h);
        var table=tuner(h);
        var id=UUID.randomUUID();
        var inv=p.getInventory();
        inv.setItem(0,receiver(id));
        inv.setItem(1,new Disc(B,true,Stamp.NONE.bind(p.getUUID(),"Hall",true)).stack());
        inv.setItem(2,new ItemStack(CloudVinyl.BLANK,15));
        inv.setItem(3,receiver(UUID.randomUUID()));
        table.edit(p,"one",0);
        table.edit(p,"one",3);
        h.assertTrue(table.count()==1 && inv.getItem(3).getCount()==1,"conflict before split");
        table.edit(p,"one",1);
        table.edit(p,"stack",2);
        table.edit(p,"start",0);
        var level=h.getLevel();
        var expected=table.panel(1,1,"");
        h.assertTrue(expected.phase()==WORKING && expected.slots().size()==17 && expected.total()>=300 && expected.total()<=600
            && expected.slots().get(1).role()==MASTER,"time and preview");
        var tag=table.getUpdateTag(level.registryAccess());
        h.assertTrue(tag.getIntOr("blanks",0)==16 && tag.getStringOr("title","").equals(B.title()) &&
            !tag.contains("records") && !tag.contains("user"),"blank-first Jade preview without stacks");
        var saved=table.saveWithFullMetadata(level.registryAccess());
        var copy=(StationEntity)BlockEntity.loadStatic(table.getBlockPos(),table.getBlockState(),saved,level.registryAccess());
        copy.setLevel(level);
        h.assertTrue(copy.panel(1,1,"").equals(expected),"same roles and clock after reload");
        h.runAtTickTime(610,()->{
            h.assertTrue(table.phase()==READY,"job complete");
            table.edit(p,"take",0);
            table.edit(p,"take",0);
            var master=Disc.read(inv.getItem(1));
            h.assertTrue(inv.getItem(0).getCount()==16 && id.equals(Receiver.channel(inv.getItem(0)))
                && master.stamp().master() && master.stamp().channel().orElseThrow().equals(id)
                && master.stamp().bound() && master.stamp().loop(),"one merged stack, original owner and inherited UUID");
            h.succeed();
        });
    }
    @GameTest(maxTicks=660) public void detachAndRetune(GameTestHelper h) {
        var p=user(h);
        var table=tuner(h);
        var id=UUID.randomUUID();
        var owner=Stamp.NONE.bind(p.getUUID(),"Owner",true);
        var stamp=owner.tune(id,MASTER);
        var inv=p.getInventory();
        inv.setItem(0,new Disc(A,true,stamp).stack());
        inv.setItem(1,receiver(id));
        table.edit(p,"one",0);
        table.edit(p,"one",1);
        var view=table.panel(1,1,"");
        h.assertTrue(view.detachable() && view.code().equals(Stamp.shortId(id)),"explicit detune option");
        table.edit(p,"detach",0);
        var level=h.getLevel();
        var copy=(StationEntity)BlockEntity.loadStatic(table.getBlockPos(),table.getBlockState(),
            table.saveWithFullMetadata(level.registryAccess()),level.registryAccess());
        copy.setLevel(level);
        h.assertTrue(copy.panel(1,1,"").detach() && copy.remaining()==table.remaining(),"detune persists");
        h.runAtTickTime(610,()->{
            table.edit(p,"take",0);
            h.assertTrue(new Disc(A,true,owner).equals(Disc.read(inv.getItem(0))) &&
                inv.getItem(0).get(DataComponents.ITEM_MODEL).equals(CloudVinyl.id("collector")) &&
                ItemStack.matches(blank(),inv.getItem(1)),"remove only channel and role");
            h.succeed();
        });
    }
    @GameTest(maxTicks=135) public void masterTakeover(GameTestHelper h) {
        var group=UUID.randomUUID();
        var rx=box(h,POS);
        var a=box(h,POS.east());
        var b=box(h,POS.south());
        var fixed=box(h,POS.east().south());
        var receivers=receiver(group).copyWithCount(5);
        JukeboxPlayable.tryInsertIntoJukebox(h.getLevel(),h.absolutePos(POS),receivers,h.makeMockPlayer(GameType.SURVIVAL));
        h.assertTrue(receivers.getCount()==4 && rx.getTheItem().getCount()==1 && rx.getComparatorOutput()==12
            && !rx.getSongPlayer().isPlaying(),"stack insertion consumes exactly one and waits silently");
        var target=(AttachmentTarget)rx;
        h.assertTrue(target.getAttached(CollectorJukebox.STAMP).receiver() && !target.hasAttached(CollectorJukebox.STOPPED),
            "waiting receiver has channel only");
        h.assertRedstoneSignal(POS,Direction.NORTH,v->v==0,()->Component.literal("waiting"));
        fixed.setTheItem(new Disc(A,false,Stamp.NONE.tune(group,FOLLOWER)).stack());
        a.setTheItem(master(A,group,true));
        h.runAtTickTime(10,()->{
            h.assertTrue(rx.getSongPlayer().isPlaying() && fixed.getSongPlayer().isPlaying() &&
                rx.getSongPlayer().getTicksSinceSongStarted()==a.getSongPlayer().getTicksSinceSongStarted()
                && target.hasAttached(CollectorJukebox.GOLD),"A in sync at collector quality");
            h.assertRedstoneSignal(POS,Direction.NORTH,v->v==15,()->Component.literal("receiver playback"));
            b.setTheItem(master(B,group,false));
            h.assertTrue(!a.getSongPlayer().isPlaying() && a.getComparatorOutput()==12 && Disc.read(a.getTheItem()).stamp().master(),
                "insertion of B immediately stops A without ejecting it");
        });
        h.runAtTickTime(15,()->{
            h.assertTrue(b.getSongPlayer().isPlaying() && !fixed.getSongPlayer().isPlaying() &&
                rx.getSongPlayer().getTicksSinceSongStarted()==b.getSongPlayer().getTicksSinceSongStarted() &&
                !target.hasAttached(CollectorJukebox.GOLD),"only the receiver switches to B at standard quality");
            a.removeTheItem();
        });
        h.runAtTickTime(52,()->h.assertTrue(rx.getSongPlayer().isPlaying() && b.getSongPlayer().isPlaying()
            && !fixed.getSongPlayer().isPlaying(),"old withdrawal and old duration cannot stop new run"));
        h.runAtTickTime(76,()->{
            h.assertFalse(rx.getSongPlayer().isPlaying() || b.getSongPlayer().isPlaying(),"B ends naturally");
            h.assertTrue(ItemStack.matches(rx.getTheItem(),receiver(group)),"no copied title or edition on ejection");
            h.assertRedstoneSignal(POS,Direction.NORTH,v->v==0,()->Component.literal("ended"));
            h.succeed();
        });
    }
    @GameTest(maxTicks=125) public void latestInsertionWins(GameTestHelper h) {
        var group=UUID.randomUUID();
        var rx=box(h,POS);
        var a=box(h,POS.east());
        var b=box(h,POS.south());
        var looping=new Disc(A,true,Stamp.NONE.bind(UUID.randomUUID(),"Source",true).tune(group,MASTER));
        rx.setTheItem(receiver(group));
        b.setTheItem(master(B,group,false));
        a.setTheItem(looping.stack());
        h.assertTrue(!b.getSongPlayer().isPlaying() && a.getSongPlayer().isPlaying(),"same-tick insertion order is authoritative");
        h.runAtTickTime(68,()->{
            h.assertTrue(rx.getSongPlayer().isPlaying() && rx.getSongPlayer().getTicksSinceSongStarted()<15 &&
                rx.getSongPlayer().getTicksSinceSongStarted()==a.getSongPlayer().getTicksSinceSongStarted(),"two aligned master loops");
            h.assertTrue(DiscProtection.locked(rx) && DiscProtection.effective(rx).owner().equals(looping.stamp().owner()),
                "source lock persists across loop boundaries");
            b.setTheItem(b.removeTheItem());
            h.assertFalse(DiscProtection.locked(rx),"unbound takeover unlocks in the same tick");
        });
        h.runAtTickTime(73,()->{
            h.assertTrue(!a.getSongPlayer().isPlaying() && DiscProtection.locked(a) && rx.getSongPlayer().isPlaying()
                && !DiscProtection.locked(rx),"unbound takeover retains the old master’s own lock only");
            b.removeTheItem();
        });
        h.runAtTickTime(77,()->{
            h.assertFalse(a.getSongPlayer().isPlaying() || rx.getSongPlayer().isPlaying(),"no failback to a looping master");
            h.assertFalse(MasterSessions.of(h.getLevel()).claimed(group),"no active token after stop");
            h.succeed();
        });
    }

    @GameTest(maxTicks=110) public void borrowedLock(GameTestHelper h) {
        var group=UUID.randomUUID();
        var owner=user(h);
        var rx=box(h,POS);
        var a=box(h,POS.east());
        var b=box(h,POS.south());
        var first=Stamp.NONE.bind(UUID.randomUUID(),"First",true).tune(group,MASTER);
        var second=Stamp.NONE.bind(owner.getUUID(),"Second",false).tune(group,MASTER);
        var target=(AttachmentTarget)rx;
        var take=(DiscProtection.Withdrawal)rx;
        rx.setTheItem(receiver(group));
        h.assertFalse(DiscProtection.locked(rx),"no master, no lock");
        a.setTheItem(new Disc(A,true,first).stack());
        h.assertTrue(DiscProtection.locked(rx) && DiscProtection.effective(rx).owner().equals(first.owner())
            && take.cloudvinyl$withdraw(owner).isEmpty(),"no first-tick theft");
        h.setBlock(POS.below(),Blocks.HOPPER);
        var hopper=h.getBlockEntity(POS.below(),HopperBlockEntity.class);
        h.assertFalse(rx.canTakeItem(hopper,0,rx.getTheItem()),"hopper refused");
        rx.popOutTheItem();
        rx.setTheItem(ItemStack.EMPTY);
        h.assertTrue(rx.splitTheItem(1).isEmpty() && ItemStack.matches(rx.getTheItem(),receiver(group)),"no extraction without owner");
        h.runAtTickTime(10,()->{
            var mark=target.getAttached(CollectorJukebox.STAMP);
            h.assertTrue(mark.receiver() && mark.owner().equals(first.owner()) && mark.marks()==5 && !mark.loop()
                && target.hasAttached(CollectorJukebox.GOLD) && hopper.isEmpty(),"receiver view shows lock, never its own loop");
            var save=rx.saveWithFullMetadata(h.getLevel().registryAccess());
            var packet=rx.getUpdateTag(h.getLevel().registryAccess());
            h.assertTrue(!save.toString().contains("First") && !save.toString().contains(first.owner().orElseThrow().toString())
                && packet.toString().contains("First") && !packet.contains("RecordItem"),"borrowed identity only in transient view");
            b.setTheItem(new Disc(B,false,second).stack());
            h.assertTrue(DiscProtection.effective(rx).owner().equals(second.owner()) && DiscProtection.locked(a),
                "same-tick owner switch, old disc still locked");
        });
        h.runAtTickTime(17,()->{
            var mark=target.getAttached(CollectorJukebox.STAMP);
            h.assertTrue(mark.owner().equals(second.owner()) && !target.hasAttached(CollectorJukebox.GOLD) &&
                mark.ownerLabel().equals("Second") && hopper.isEmpty(),"standard master replaces name and edition together");
            var out=take.cloudvinyl$withdraw(owner);
            h.assertTrue(rx.isEmpty() && ItemStack.matches(out,receiver(group)) && !target.hasAttached(CollectorJukebox.STAMP),
                "new owner receives exact receiver with channel only");
            rx.setTheItem(out);
            h.assertTrue(DiscProtection.locked(rx),"late receiver locked at insertion");
            h.setBlock(POS.below(),Blocks.STONE);
        });
        h.runAtTickTime(78,()->{
            var mark=target.getAttached(CollectorJukebox.STAMP);
            h.assertTrue(DiscProtection.locked(b) && !DiscProtection.locked(rx) && !mark.bound() && mark.receiver()
                && !rx.getSongPlayer().isPlaying() && ItemStack.matches(rx.removeTheItem(),receiver(group)),
                "natural end restores ordinary ejection and never clears the original master lock");
            h.succeed();
        });
    }

    private static int dropped(GameTestHelper h,BlockPos pos,net.minecraft.world.item.Item item) {
        return h.getLevel().getEntitiesOfClass(ItemEntity.class,new AABB(h.absolutePos(pos)).expandTowards(0,1.5,0).inflate(.04))
            .stream().map(ItemEntity::getItem).filter(stack->stack.is(item)).mapToInt(ItemStack::getCount).sum();
    }
    @GameTest(maxTicks=85) public void destructiveRemoval(GameTestHelper h) {
        var group=UUID.randomUUID();
        var level=h.getLevel();
        var a=box(h,POS);
        var rx=box(h,POS.east());
        var spare=box(h,POS.south());
        var bound=Stamp.NONE.bind(UUID.randomUUID(),"Owner",true).tune(group,MASTER);
        a.setTheItem(new Disc(A,true,bound).stack());
        rx.setTheItem(receiver(group));
        spare.setTheItem(receiver(group));
        h.runAtTickTime(7,()->{
            h.assertTrue(DiscProtection.locked(rx) && level.destroyBlock(rx.getBlockPos(),true),"allow breaking a locked receiver");
            h.assertTrue(dropped(h,POS.east(),Items.JUKEBOX)==1 && dropped(h,POS.east(),CloudVinyl.BLANK)==0,
                "only the cabinet drops");
            h.assertTrue(DiscProtection.locked(spare) && a.getSongPlayer().isPlaying(),"the rest of the channel still plays");
            h.assertTrue(level.destroyBlock(a.getBlockPos(),true),"allow breaking a locked master");
            h.assertTrue(dropped(h,POS,Items.JUKEBOX)==1 && dropped(h,POS,CloudVinyl.RECORD)==0,"bound master never drops");
            h.assertFalse(DiscProtection.locked(spare) || MasterSessions.of(level).claimed(group),"remove lock and live session together");
        });
        h.runAtTickTime(10,()->{
            h.assertFalse(spare.getSongPlayer().isPlaying(),"no ghost loop after destruction");
            h.assertTrue(level.destroyBlock(spare.getBlockPos(),true) && dropped(h,POS.south(),CloudVinyl.BLANK)==1,
                "unlocked receiver retains vanilla ejection");
            var solo=box(h,POS);
            solo.setTheItem(new Disc(B,true,bound.untune()).stack());
            solo.getSongPlayer().stop(level,solo.getBlockState());
            h.assertTrue(level.setBlockAndUpdate(solo.getBlockPos(),Blocks.STONE.defaultBlockState())
                && dropped(h,POS,CloudVinyl.RECORD)==0,"replacement of stopped bound record yields no record");
            h.succeed();
        });
    }

    @GameTest public void roleChanges(GameTestHelper h) {
        var group=UUID.randomUUID();
        var owner=Stamp.NONE.bind(UUID.randomUUID(),"Player",true);
        var lead=new Disc(A,true,owner.tune(group,MASTER)).stack();
        var peer=new Disc(A,true,Stamp.NONE.tune(group,FOLLOWER)).stack();
        var unchanged=new TuningPlan(List.of(lead,peer));
        h.assertTrue(unchanged.unchanged() && unchanged.cannotStart()!=null,"do not charge time for an identical batch");
        var swapped=List.of(peer,lead);
        var reorder=new TuningPlan(swapped);
        h.assertTrue(reorder.reorder() && !reorder.unchanged(),"same song can be re-ordered");
        reorder.finish(swapped,false);
        h.assertTrue(Disc.read(lead).stamp().equals(owner.tune(group,FOLLOWER)) &&
            Disc.read(peer).stamp().equals(Stamp.NONE.tune(group,MASTER)),"preserve channel and personal marks");
        var expansion=List.of(new Disc(A,true).stack(),peer,receiver(group),new Disc(B,true).stack());
        var plan=new TuningPlan(expansion);
        h.assertTrue(plan.roles(expansion).equals(List.of(FOLLOWER,MASTER,RECEIVER,MASTER)),
            "same song retains its existing master even when it is last");
        var policy=new Catalog();
        policy.allowBlankTuner=false;
        h.assertTrue(plan.blocked(policy)!=null && new TuningPlan(List.of(peer,new Disc(B,true).stack())).blocked(policy)!=null,
            "cannot bypass the multi-song switch with an existing master");
        h.succeed();
    }
    @GameTest public void tuneLights(GameTestHelper h) {
        var song=new Disc(B,true).stack();
        var lamp=new ItemStack(CloudVinyl.SPOTLIGHT_ITEM);
        var batch=List.of(lamp,song,blank());
        var plan=new TuningPlan(batch);
        var cfg=new Catalog();
        h.assertTrue(plan.cannotStart()==null && plan.lights()==1 && plan.blocked(cfg)==null,"light with song");
        cfg.spotlights=false;
        h.assertTrue(plan.blocked(cfg)!=null,"lights disabled");
        plan.finish(batch,false);
        var id=SpotlightEntity.channel(lamp);
        h.assertTrue(id!=null && Disc.read(song).stamp().master() && Receiver.channel(batch.getLast()).equals(id),
            "a light does not steal the first song's role");
        var spare=new ItemStack(CloudVinyl.SPOTLIGHT_ITEM);
        var extension=List.of(spare,batch.getLast());
        new TuningPlan(extension).finish(extension,false);
        h.assertTrue(id.equals(SpotlightEntity.channel(spare)),"add to existing receiver");
        h.assertTrue(new TuningPlan(List.of(lamp,blank())).cannotStart()!=null,"a light is not music");
        h.assertTrue(new TuningPlan(List.of(spare,master(B,UUID.randomUUID(),true))).invalid()!=null,"cannot merge two groups");
        var table=tuner(h);
        var user=user(h);
        var inv=user.getInventory();
        inv.setItem(0,spare.copyWithCount(16));
        inv.setItem(1,new ItemStack(CloudVinyl.BLANK,16));
        table.edit(user,"stack",0);table.edit(user,"stack",1);
        h.assertTrue(table.count()==31 && inv.getItem(1).getCount()==1,"reserve last slot for a song");
        table.edit(user,"take",0);
        h.assertTrue(inv.getItem(0).getCount()==16 && inv.getItem(1).getCount()==16,"stacks returned");
        var detune=List.of(spare);
        new TuningPlan(detune).finish(detune,true);
        h.assertTrue(SpotlightEntity.channel(spare)==null && SpotlightEntity.channel(lamp).equals(id),"detach individual lamp");
        h.succeed();
    }
    @GameTest(maxTicks=100) public void lampFollowsMaster(GameTestHelper h) {
        var id=UUID.randomUUID();
        var item=new ItemStack(CloudVinyl.SPOTLIGHT_ITEM);
        item.set(CloudVinyl.SPOTLIGHT_CHANNEL,id);
        h.setBlock(POS,CloudVinyl.SPOTLIGHT.defaultBlockState().setValue(SpotlightBlock.FACING,Direction.DOWN));
        var lamp=h.getBlockEntity(POS,SpotlightEntity.class);
        lamp.applyComponentsFromItemStack(item);
        var a=box(h,POS.east());var b=box(h,POS.south());
        a.setTheItem(master(A,id,true));
        var run=new int[1];
        h.runAtTickTime(6,()->{
            h.assertTrue(lamp.active() && lamp.getBlockState().getLightEmission()==5,"default booth glow is a dim real light");
            run[0]=lamp.run();
            var level=h.getLevel();
            var saved=lamp.saveWithFullMetadata(level.registryAccess());
            h.assertFalse(saved.contains("run") || saved.contains("start"),"playback run never persists");
            var loaded=(SpotlightEntity)BlockEntity.loadStatic(lamp.getBlockPos(),lamp.getBlockState(),saved,level.registryAccess());
            h.assertTrue(loaded.code().equals(lamp.code()) && loaded.run()==0,"durable channel, no ghost run");
            var drops=net.minecraft.world.level.block.Block.getDrops(lamp.getBlockState(),level,lamp.getBlockPos(),lamp);
            h.assertTrue(drops.size()==1 && ItemStack.matches(item,drops.getFirst()),"channel survives break and replacement");
            b.setTheItem(master(B,id,true));
        });
        h.runAtTickTime(12,()->{
            h.assertTrue(lamp.active() && lamp.run()!=run[0],"new master changes the show");
            b.splitTheItem(1);
        });
        h.runAtTickTime(17,()->{
            h.assertTrue(!lamp.active() && lamp.run()==0 && lamp.getBlockState().getLightEmission()==0,"off after eject");
            h.succeed();
        });
    }
    @GameTest(maxTicks=660) public void unsealOwnerOnly(GameTestHelper h) {
        var p=user(h);var inv=p.getInventory();
        var hand=InteractionHand.MAIN_HAND;
        var level=h.getLevel();
        var id=UUID.randomUUID();
        h.setBlock(POS,CloudVinyl.UNSEALER);
        var table=h.getBlockEntity(POS,StationEntity.class);
        p.setItemInHand(hand,new Disc(A,true,Stamp.NONE.bind(UUID.randomUUID(),"Other",true)).stack());
        table.use(p,hand);
        h.assertTrue(table.phase()==EMPTY && !p.getMainHandItem().isEmpty(),"unrelated owner cannot be erased");
        p.setItemInHand(hand,new Disc(A,true).stack());
        table.use(p,hand);
        h.assertTrue(table.phase()==EMPTY && !p.getMainHandItem().isEmpty(),"ignore plain discs");
        var marked=new Disc(B,true,Stamp.NONE.bind(p.getUUID(),"Own",true).tune(id,MASTER)).stack();
        marked.set(DataComponents.CUSTOM_NAME,Component.literal("Keepsake"));
        p.setItemInHand(hand,marked);
        table.use(p,hand);
        h.assertTrue(table.phase()==WORKING && p.getMainHandItem().isEmpty() && table.remaining()>=300 &&
            table.remaining()<=600,"one physical input, 15 to 30 seconds");
        var copy=(StationEntity)BlockEntity.loadStatic(table.getBlockPos(),table.getBlockState(),
            table.saveWithFullMetadata(level.registryAccess()),level.registryAccess());
        copy.setLevel(level);
        h.assertTrue(copy.phase()==WORKING && copy.remaining()==table.remaining(),"reload deadline and item");
        h.runAtTickTime(612,()->{
            h.assertTrue(table.phase()==READY,"job completed");
            table.use(p,hand);
            var result=inv.getItem(0);
            h.assertTrue(new Disc(B,true).equals(Disc.read(result)) && result.getHoverName().getString().equals("Keepsake")
                && result.get(DataComponents.ITEM_MODEL).equals(CloudVinyl.id("collector")),"all marks gone, song and name intact");
            h.succeed();
        });
    }
    @GameTest(maxTicks=660) public void unsealReceiver(GameTestHelper h) {
        var p=user(h);
        var hand=InteractionHand.MAIN_HAND;
        h.setBlock(POS,CloudVinyl.UNSEALER);
        var table=h.getBlockEntity(POS,StationEntity.class);
        var held=receiver(UUID.randomUUID()).copyWithCount(3);
        p.setItemInHand(hand,held);
        table.use(p,hand);
        h.assertTrue(table.phase()==WORKING && held.getCount()==2,"one receiver at a time");
        h.runAtTickTime(611,()->{
            var level=h.getLevel();
            var copy=(StationEntity)BlockEntity.loadStatic(table.getBlockPos(),table.getBlockState(),
                table.saveWithFullMetadata(level.registryAccess()),level.registryAccess());
            h.assertTrue(copy.phase()==READY && copy.count()==1,"plain output survives restart");
            table.use(p,hand);
            h.assertTrue(ItemStack.matches(p.getInventory().getItem(1),blank()) && held.getCount()==2,"one exact blank");
            h.succeed();
        });
    }
}
