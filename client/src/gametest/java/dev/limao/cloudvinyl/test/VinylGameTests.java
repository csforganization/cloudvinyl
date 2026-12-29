package dev.limao.cloudvinyl.test;

import com.mojang.serialization.JsonOps;
import dev.limao.cloudvinyl.*;
import dev.limao.cloudvinyl.music.AudioRef;
import dev.limao.cloudvinyl.music.PlaybackPlan;
import dev.limao.cloudvinyl.music.Track;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.attachment.v1.AttachmentTarget;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.item.*;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.world.level.storage.loot.*;
import net.minecraft.world.level.storage.loot.parameters.*;
import net.minecraft.world.phys.Vec3;
import java.util.*;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.core.Direction;
import net.minecraft.world.level.GameType;
import java.nio.file.Files;
import java.io.IOException;
import static net.minecraft.world.level.storage.loot.BuiltInLootTables.*;

public final class VinylGameTests {
    private static final Track TRACK = new Track(991201, "测试信号", "CloudVinyl", 1500);
    private static final BlockPos POS = new BlockPos(1,1,1);

    @GameTest public void components(GameTestHelper h) {
        var ops = h.getLevel().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        for (boolean gold : new boolean[]{false,true}) {
            var disc = new Disc(TRACK, gold);
            var item = disc.stack();
            var data = ItemStack.CODEC.encodeStart(ops,item).getOrThrow();
            var restored = ItemStack.CODEC.parse(ops,data).getOrThrow();
            h.assertTrue(disc.equals(Disc.read(restored)), "disc codec");
            h.assertTrue(restored.has(DataComponents.JUKEBOX_PLAYABLE), "playable");
            h.assertTrue(Disc.rewardAllowed(restored)==gold, "quest policy");
            h.assertTrue(restored.getMaxStackSize()==1, "unstackable");
        }
        h.succeed();
    }
    @GameTest(maxTicks = 85) public void jukebox(GameTestHelper h) {
        h.setBlock(POS, Blocks.JUKEBOX);
        var box = h.getBlockEntity(POS, JukeboxBlockEntity.class);
        var disc = new Disc(TRACK, false).stack();
        h.assertTrue(box.canPlaceItem(0, disc), "hopper insertion");
        JukeboxPlayable.tryInsertIntoJukebox(h.getLevel(),h.absolutePos(POS),disc,h.makeMockPlayer(GameType.SURVIVAL));
        h.assertTrue(disc.isEmpty() && Disc.read(box.getTheItem())!=null,"survival insertion");
        h.assertFalse(((AttachmentTarget)box).hasAttached(CollectorJukebox.GOLD),"ordinary cabinet");
        h.assertFalse(((AttachmentTarget)box).hasAttached(CollectorJukebox.STOPPED),"no duplicate playing metadata");
        h.assertRedstoneSignal(POS,Direction.NORTH,v->v==15,()->net.minecraft.network.chat.Component.literal("playing output"));
        h.assertTrue(box.getSongPlayer().isPlaying() && box.getComparatorOutput()==12, "signal");
        h.runAtTickTime(22, () -> h.assertTrue(box.getSongPlayer().getTicksSinceSongStarted() > 0, "ticks"));
        h.runAtTickTime(55, () -> {
            h.assertTrue(!box.getSongPlayer().isPlaying(), "dynamic duration");
            h.assertTrue(new Disc(TRACK,false).equals(((AttachmentTarget)box).getAttached(CollectorJukebox.STOPPED)), "stopped disc snapshot");
            h.assertRedstoneSignal(POS,Direction.NORTH,v->v==0,()->net.minecraft.network.chat.Component.literal("stopped output"));
            h.assertTrue(Disc.read(box.splitTheItem(1)).track().equals(TRACK), "eject");
            h.assertFalse(((AttachmentTarget)box).hasAttached(CollectorJukebox.STOPPED),"eject clears snapshot");
            h.assertTrue(box.getComparatorOutput()==0, "comparator reset");
            box.setTheItem(new Disc(TRACK,true).stack());
            h.assertTrue(box.getSongPlayer().isPlaying(), "collector");
            h.assertTrue(((AttachmentTarget)box).hasAttached(CollectorJukebox.GOLD),"collector cabinet");
            box.popOutTheItem();
            h.assertFalse(((AttachmentTarget)box).hasAttached(CollectorJukebox.GOLD),"ejected cabinet");
            h.assertTrue(box.getTheItem().isEmpty() && !box.getSongPlayer().isPlaying(), "pop out");
            h.succeed();
        });
    }
    @GameTest public void craftingAndDrops(GameTestHelper h) {
        var level = h.getLevel();
        var c = Catalog.current();
        var blank = grid(Items.RESIN_CLUMP,Items.OBSIDIAN,Items.RESIN_CLUMP,Items.OBSIDIAN,Items.AMETHYST_SHARD,Items.OBSIDIAN,
            Items.RESIN_CLUMP,Items.OBSIDIAN,Items.RESIN_CLUMP);
        var machine = grid(Items.IRON_BLOCK, Items.DIAMOND, Items.IRON_BLOCK, net.minecraft.core.registries.BuiltInRegistries.ITEM.getValue(net.minecraft.resources.Identifier.withDefaultNamespace("copper_block")), Items.JUKEBOX,
            net.minecraft.core.registries.BuiltInRegistries.ITEM.getValue(net.minecraft.resources.Identifier.withDefaultNamespace("copper_block")), Items.REDSTONE, Items.COMPARATOR, Items.REDSTONE);
        h.assertTrue(!c.crafting && !VinylRecipe.INSTANCE.matches(blank,level) && !VinylRecipe.INSTANCE.matches(machine,level), "off by default");
        Catalog.change(c.revision, next -> {
            next.blankCrafting=next.engraverCrafting=true;
            next.collection.put(TRACK.id(), TRACK);
            next.natural.put(TRACK.id(), TRACK);
            next.recipes.put(TRACK.id(), List.of("diamond","","","","cloudvinyl:blank_record","","","","gold_block"));
            Arrays.fill(next.chances,100);
        });
        var manager = level.getServer().getRecipeManager();
        var recipe = manager.getRecipeFor(RecipeType.CRAFTING, blank, level).orElseThrow().value();
        h.assertTrue(recipe.assemble(blank).getItem()==CloudVinyl.BLANK && recipe.assemble(machine).getItem()==CloudVinyl.PRESS_ITEM,"recipes");
        var special = grid(Items.DIAMOND,Items.AIR,Items.AIR,Items.AIR,CloudVinyl.BLANK,Items.AIR,Items.AIR,Items.AIR,Items.GOLD_BLOCK);
        var result = recipe.assemble(special);
        h.assertTrue(Disc.read(result).collector(), "collector recipe");
        var chest = level.getServer().reloadableRegistries().getLootTable(BuiltInLootTables.SIMPLE_DUNGEON);
        var loot = chest.getRandomItems(new LootParams.Builder(level).withParameter(LootContextParams.ORIGIN, Vec3.ZERO).create(LootContextParamSets.CHEST));
        h.assertTrue(loot.stream().filter(s->Disc.read(s)!=null && !Disc.read(s).collector()).count()==1, "one ordinary bonus drop");
        var librarian = h.spawn(EntityTypes.VILLAGER, POS);
        librarian.setVillagerData(librarian.getVillagerData().withProfession(level.registryAccess(),VillagerProfession.LIBRARIAN).withLevel(5));
        h.assertTrue(librarian.getOffers().stream().anyMatch(o -> Disc.read(o.getResult())!=null &&
            !Disc.read(o.getResult()).collector() && o.getMaxUses()==1 && o.getCostA().getCount()==32), "trade");
        var sale=librarian.getOffers().stream().filter(o->Disc.read(o.getResult())!=null).findFirst().orElseThrow();
        sale.increaseUses();
        h.assertTrue(sale.isOutOfStock(),"one per restock");
        librarian.restock();
        h.assertTrue(!sale.isOutOfStock() && sale.getUses()==0,"librarian restock");
        h.assertTrue(Catalog.load() && Catalog.current().collection.containsKey(TRACK.id()), "persistence");
        Catalog.change(Catalog.current().revision, next -> {
            next.blankCrafting=next.engraverCrafting=false; next.recipes.clear(); next.collection.clear(); next.natural.clear();
            next.chances = new Catalog().chances;
        });
        h.assertTrue(Disc.read(result).track().equals(TRACK) && recipe.assemble(special).isEmpty(),"delisted stack");
        h.succeed();
    }
    @GameTest(maxTicks=95) public void vanillaHoppers(GameTestHelper h) {
        var center=new BlockPos(2,2,2);
        h.setBlock(center,Blocks.JUKEBOX);
        h.setBlock(center.below(),Blocks.HOPPER);
        h.setBlock(center.above(),Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING,Direction.DOWN));
        var upper=h.getBlockEntity(center.above(),HopperBlockEntity.class);
        var lower=h.getBlockEntity(center.below(),HopperBlockEntity.class);
        var box=h.getBlockEntity(center,JukeboxBlockEntity.class);
        var expected=new Disc(TRACK,true);
        upper.setItem(0,expected.stack());
        h.runAtTickTime(18,()->{
            h.assertTrue(upper.isEmpty() && expected.equals(Disc.read(box.getTheItem())) && lower.isEmpty(),"insert and lock");
            h.assertTrue(((AttachmentTarget)box).hasAttached(CollectorJukebox.GOLD),"hopper inserted collector");
            h.assertTrue(box.getSongPlayer().isPlaying() && box.getComparatorOutput()==12,"playing comparator");
        });
        h.runAtTickTime(79,()->{
            h.assertTrue(!box.getSongPlayer().isPlaying() && box.getTheItem().isEmpty(),"empty after end");
            h.assertFalse(((AttachmentTarget)box).hasAttached(CollectorJukebox.GOLD),"hopper removed collector");
            h.assertTrue(expected.equals(Disc.read(lower.getItem(0))),"lower hopper received disc");
            h.succeed();
        });
    }

    @GameTest(maxTicks=330) public void engraverCycle(GameTestHelper h) {
        h.setBlock(POS,CloudVinyl.PRESS);
        var machine=h.getBlockEntity(POS,EngraverBlockEntity.class);
        var blank=new ItemStack(CloudVinyl.BLANK,3);
        h.assertTrue(!machine.start(blank) && blank.getCount()==3,"unbound cannot take a disc");
        h.assertTrue(machine.bind(TRACK) && machine.phase()==EngraverBlock.Phase.BOUND,"persistent binding");
        h.assertTrue(machine.start(blank) && blank.getCount()==2,"take one");
        int duration=machine.remaining();
        h.assertTrue(duration>=100 && duration<=300 && duration%20==0,"5 to 15 seconds");
        var publicData=machine.getUpdatePacket().getTag();
        h.assertTrue(publicData.keySet().equals(Set.of("title","artist","due","length"))
            && publicData.getStringOr("title","").equals(TRACK.title())
            && publicData.getStringOr("artist","").equals(TRACK.artist())
            && publicData.getLongOr("due",0)==h.getLevel().getGameTime()+duration
            && publicData.getIntOr("length",0)==duration,"only public engraving status is sent");
        h.assertTrue(!machine.start(blank) && !machine.bind(null) && !machine.eject() && blank.getCount()==2,"input lock");
        h.assertTrue(h.getBlockState(POS).getValue(EngraverBlock.PHASE)==EngraverBlock.Phase.WORKING,"working state");
        var level=h.getLevel();
        var pos=h.absolutePos(POS);
        var saved=machine.saveWithFullMetadata(level.registryAccess());
        var loaded=(EngraverBlockEntity)net.minecraft.world.level.block.entity.BlockEntity.loadStatic(
            pos,machine.getBlockState(),saved,level.registryAccess());
        loaded.setLevel(level);
        h.assertTrue(loaded.bound().equals(TRACK) && loaded.remaining()==duration && loaded.phase()==machine.phase(),"save mid-run");
        h.assertTrue(publicData.equals(loaded.getUpdateTag(level.registryAccess())),"rejoin keeps exact progress");
        h.runAtTickTime(duration-3,()->h.assertTrue(machine.phase()==EngraverBlock.Phase.WORKING,"not ready early"));
        h.runAtTickTime(duration+3,()->{
            h.assertTrue(h.getBlockState(POS).getValue(EngraverBlock.PHASE)==EngraverBlock.Phase.READY,"ready state");
            h.assertTrue(machine.getUpdateTag(level.registryAccess()).keySet().equals(Set.of("title","artist")),"no stale timer");
            h.assertTrue(!machine.start(blank) && !machine.bind(null) && machine.eject() && !machine.eject(),"exactly one ejection");
            var drops=level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                new net.minecraft.world.phys.AABB(pos.above()));
            h.assertTrue(drops.size()==1 && new Disc(TRACK,false).equals(Disc.read(drops.getFirst().getItem())),"standard disc entity");
            h.assertTrue(machine.phase()==EngraverBlock.Phase.BOUND && TRACK.equals(machine.bound()) && !machine.start(blank),"binding retained and debounce");
            h.succeed();
        });
    }

    @GameTest public void tableConsumption(GameTestHelper h) {
        var level=h.getLevel();
        h.setBlock(POS,Blocks.CRAFTING_TABLE);
        var player=h.makeMockServerPlayerInLevel();
        var menu=new CraftingMenu(1,player.getInventory(),ContainerLevelAccess.create(level,h.absolutePos(POS)));
        var materials=List.of(Items.RESIN_CLUMP,Items.OBSIDIAN,Items.RESIN_CLUMP,Items.OBSIDIAN,Items.AMETHYST_SHARD,
            Items.OBSIDIAN,Items.RESIN_CLUMP,Items.OBSIDIAN,Items.RESIN_CLUMP);
        var c=Catalog.current();
        try {
            c.blankCrafting=c.engraverCrafting=false;
            for(int i=0;i<9;i++) menu.getInputGridSlots().get(i).set(new ItemStack(materials.get(i),2));
            h.assertTrue(menu.getResultSlot().getItem().isEmpty(),"no preview while disabled");
            c.blankCrafting=c.engraverCrafting=true;
            menu.slotsChanged(player.getInventory());
            var slot=menu.getResultSlot();
            var crafted=slot.remove(1);
            h.assertTrue(crafted.getCount()==1 && crafted.getItem()==CloudVinyl.BLANK,"workbench result");
            slot.onTake(player,crafted);
            h.assertTrue(menu.getInputGridSlots().stream().allMatch(i->i.getItem().getCount()==1),"consumes one in each slot");
        } finally {c.blankCrafting=c.engraverCrafting=false;}
        h.succeed();
    }

    @GameTest public void basicRecipes(GameTestHelper h) throws IOException {
        var level=h.getLevel();
        var original=Files.readString(Catalog.file());
        var blank=List.of("diamond","","gold_ingot","","","","","","");
        var machine=List.of("","","","jukebox","emerald","","","redstone","");
        var stamp=grid(Items.AIR,Items.AIR,Items.AIR,Items.DIAMOND,Items.AIR,Items.GOLD_INGOT,Items.AIR,Items.AIR,Items.AIR);
        var press=grid(Items.AIR,Items.JUKEBOX,Items.EMERALD,Items.AIR,Items.AIR,Items.REDSTONE,Items.AIR,Items.AIR,Items.AIR);
        try {
            Catalog.change(Catalog.current().revision,c->{ c.blankRecipe=blank; c.engraverRecipe=machine; });
            h.assertTrue(!Catalog.current().crafting && !VinylRecipe.INSTANCE.matches(stamp,level)
                && !VinylRecipe.INSTANCE.matches(press,level),"editing leaves both recipes disabled");
            h.assertTrue(Catalog.load() && Catalog.current().blankRecipe.get(0).equals("minecraft:diamond")
                && Catalog.current().engraverRecipe.get(4).equals("minecraft:emerald"),"canonical IDs survive reload");
            long rev=Catalog.current().revision;
            var before=Files.readString(Catalog.file());
            reject(h,()->Catalog.change(rev,c->c.blankRecipe=null),"null basic recipe");
            reject(h,()->Catalog.change(rev,c->c.engraverRecipe=List.of("diamond")),"wrong grid size");
            reject(h,()->Catalog.change(rev,c->c.engraverRecipe=Collections.nCopies(9,"")),"empty machine recipe");
            reject(h,()->Catalog.change(rev,c->c.blankRecipe=Collections.nCopies(9,"missing:bad")),"unknown basic ingredient");
            reject(h,()->Catalog.change(rev,c->c.engraverRecipe=List.of("","","","","","","diamond","","gold_ingot")),"translated duplicate");
            reject(h,()->Catalog.change(rev,c->{c.collection.put(TRACK.id(),TRACK);c.recipes.put(TRACK.id(),machine);}),"collector overlap while off");
            h.assertTrue(Catalog.current().revision==rev && Files.readString(Catalog.file()).equals(before),"rejected edits leave file and revision intact");
            Catalog.change(rev,c->c.blankCrafting=c.engraverCrafting=true);
            var oldBlank=grid(Items.RESIN_CLUMP,Items.OBSIDIAN,Items.RESIN_CLUMP,Items.OBSIDIAN,Items.AMETHYST_SHARD,
                Items.OBSIDIAN,Items.RESIN_CLUMP,Items.OBSIDIAN,Items.RESIN_CLUMP);
            h.assertTrue(!VinylRecipe.INSTANCE.matches(oldBlank,level),"default shape retired");
            var mirror=grid(Items.GOLD_INGOT,Items.AIR,Items.DIAMOND,Items.AIR,Items.AIR,Items.AIR,Items.AIR,Items.AIR,Items.AIR);
            h.assertTrue(!VinylRecipe.INSTANCE.matches(mirror,level),"ordered materials");
            h.assertTrue(VinylRecipe.INSTANCE.assemble(stamp).getItem()==CloudVinyl.BLANK &&
                VinylRecipe.INSTANCE.assemble(press).getItem()==CloudVinyl.PRESS_ITEM,"both custom shapes translate correctly");
            h.setBlock(POS,Blocks.CRAFTING_TABLE);
            var player=h.makeMockServerPlayerInLevel();
            for (boolean isPress:new boolean[]{false,true}) {
                var menu=new CraftingMenu(1,player.getInventory(),ContainerLevelAccess.create(level,h.absolutePos(POS)));
                var cells=isPress?machine:blank;
                for (int i=0;i<9;i++) if (!cells.get(i).isEmpty()) {
                    var item=net.minecraft.core.registries.BuiltInRegistries.ITEM.getValue(net.minecraft.resources.Identifier.parse(cells.get(i)));
                    menu.getInputGridSlots().get(i).set(new ItemStack(item,2));
                }
                var result=menu.getResultSlot();
                var out=result.remove(1);
                h.assertTrue(out.getItem()==(isPress?CloudVinyl.PRESS_ITEM:CloudVinyl.BLANK) && out.getCount()==1,"one output");
                result.onTake(player,out);
                for (int i=0;i<9;i++)
                    h.assertTrue(menu.getInputGridSlots().get(i).getItem().getCount()==(cells.get(i).isEmpty()?0:1),"cost per slot");
            }
            Catalog.change(Catalog.current().revision,c->c.blankRecipe=VinylRecipe.BLANK);
            h.assertTrue(VinylRecipe.INSTANCE.matches(oldBlank,level) && !VinylRecipe.INSTANCE.matches(stamp,level)
                && VinylRecipe.INSTANCE.matches(press,level),"reset of one pattern leaves the other untouched");
        } finally {
            Files.writeString(Catalog.file(),original);
            h.assertTrue(Catalog.load(),"restore config after crafting");
        }
        h.succeed();
    }

    @GameTest public void lootSources(GameTestHelper h) {
        var level=h.getLevel();
        var c=Catalog.current();
        var old=c.chances;
        var natural=c.natural;
        try {
            c.chances=new double[]{100,100,100,100,100};
            c.natural=new LinkedHashMap<>();
            for (int i=1;i<=100;i++) c.natural.put((long)i,new Track(i,"Test "+i,"Fixture",3000));
            var params=new LootParams.Builder(level).withParameter(LootContextParams.ORIGIN,Vec3.ZERO).create(LootContextParamSets.CHEST);
            var tables=level.getServer().reloadableRegistries();
            for (var key:List.of(SIMPLE_DUNGEON,ABANDONED_MINESHAFT,STRONGHOLD_LIBRARY,STRONGHOLD_CROSSING,STRONGHOLD_CORRIDOR,
                     WOODLAND_MANSION,ANCIENT_CITY,BASTION_TREASURE,BASTION_OTHER,BASTION_BRIDGE,BASTION_HOGLIN_STABLE,
                     TRIAL_CHAMBERS_REWARD_UNIQUE,TRIAL_CHAMBERS_REWARD_OMINOUS_UNIQUE,VILLAGE_PLAINS_HOUSE,VILLAGE_ARMORER)) {
                var loot=tables.getLootTable(key).getRandomItems(params);
                h.assertTrue(loot.stream().filter(i->Disc.read(i)!=null && !Disc.read(i).collector()).count()==1,"one bonus "+key);
            }
            var creeper=h.spawn(EntityTypes.CREEPER,POS);
            var creeperTable=tables.getLootTable(EntityTypes.CREEPER.getDefaultLootTable().orElseThrow());
            for (var type:List.of(EntityTypes.ZOMBIE,EntityTypes.SKELETON)) {
                var mob=h.spawn(type,POS);
                var entity=new LootParams.Builder(level).withParameter(LootContextParams.ORIGIN,Vec3.ZERO)
                    .withParameter(LootContextParams.THIS_ENTITY,creeper)
                    .withParameter(LootContextParams.ATTACKING_ENTITY,mob)
                    .withParameter(LootContextParams.DAMAGE_SOURCE,level.damageSources().mobAttack(mob))
                    .create(LootContextParamSets.ENTITY);
                h.assertTrue(creeperTable.getRandomItems(entity).stream().filter(i->Disc.read(i)!=null).count()==
                    (mob.getType()==EntityTypes.SKELETON?1:0),"skeleton killer");
            }
            Arrays.fill(c.chances,0);
            h.assertTrue(tables.getLootTable(SIMPLE_DUNGEON).getRandomItems(params).stream().noneMatch(i->Disc.read(i)!=null),"zero");
        } finally {c.natural=natural;c.chances=old;}
        h.succeed();
    }

    private static void reject(GameTestHelper h, Runnable action, String message) {
        boolean stopped=false;
        try { action.run(); } catch (IllegalArgumentException ignored) { stopped=true; }
        h.assertTrue(stopped, message);
    }

    @GameTest public void configurationRecovery(GameTestHelper h) throws IOException {
        var saved=Files.readString(Catalog.file());
        var original=Catalog.current();
        try {
            Files.writeString(Catalog.file(),"{\"chances\":[-1]}");
            h.assertTrue(!Catalog.load() && Catalog.current()==original,"keep previous configuration");
            reject(h,()->Catalog.change(original.revision,c->c.blankCrafting=c.engraverCrafting=true),"block accidental overwrite");
            h.assertTrue(Files.readString(Catalog.file()).equals("{\"chances\":[-1]}"),"bad source intact");
        } finally {
            Files.writeString(Catalog.file(),saved);
            h.assertTrue(Catalog.load(),"recover after repair");
        }
        reject(h,()->Catalog.change(original.revision,c->c.blankCrafting=c.engraverCrafting=true),"reject stale editor");
        h.assertTrue(Files.readString(Catalog.file()).equals(saved),"disk intact");
        h.succeed();
    }

    @GameTest public void recipeShapes(GameTestHelper h) {
        var c=new Catalog();
        var other=new Track(119,"Other","Fixture",6000);
        c.collection.put(TRACK.id(),TRACK);
        c.collection.put(other.id(),other);
        c.recipes.put(TRACK.id(),List.of("diamond","","gold_ingot","","","","","",""));
        c.validate();
        var line=grid(Items.AIR,Items.AIR,Items.AIR,Items.DIAMOND,Items.AIR,Items.GOLD_INGOT,Items.AIR,Items.AIR,Items.AIR);
        var mirror=grid(Items.AIR,Items.AIR,Items.AIR,Items.GOLD_INGOT,Items.AIR,Items.DIAMOND,Items.AIR,Items.AIR,Items.AIR);
        var column=grid(Items.DIAMOND,Items.AIR,Items.AIR,Items.AIR,Items.AIR,Items.AIR,Items.GOLD_INGOT,Items.AIR,Items.AIR);
        h.assertTrue(new Disc(TRACK,true).equals(Disc.read(VinylRecipe.INSTANCE.result(line,c))),"translate grid and retain center gap");
        h.assertTrue(VinylRecipe.INSTANCE.result(mirror,c).isEmpty() && VinylRecipe.INSTANCE.result(column,c).isEmpty(),"order and orientation");
        c.recipes.put(other.id(),List.of("","","","","","","diamond","","gold_ingot"));
        reject(h,c::validate,"reject duplicate after trimming");
        c.recipes.put(other.id(),List.of("resin_clump","obsidian","resin_clump","obsidian","amethyst_shard","obsidian","resin_clump","obsidian","resin_clump"));
        reject(h,c::validate,"cannot shadow blank recipe");
        c.recipes.put(other.id(),List.of("minecraft:air","","","","","","","",""));
        reject(h,c::validate,"air not a material");
        c.recipes.put(other.id(),List.of("missing:bad","","","","","","","",""));
        reject(h,c::validate,"reject missing item");
        h.succeed();
    }

    @GameTest(maxTicks=25) public void vanillaAndUnbound(GameTestHelper h) {
        h.setBlock(POS,Blocks.JUKEBOX);
        var box=h.getBlockEntity(POS,JukeboxBlockEntity.class);
        var bare=new ItemStack(CloudVinyl.RECORD);
        h.assertTrue(!Disc.rewardAllowed(bare),"unbound is not a reward");
        box.setTheItem(bare);
        h.runAtTickTime(5,()->{
            h.assertTrue(!box.getSongPlayer().isPlaying(),"unbound record does not lock hopper");
            box.removeTheItem();
            var vanilla=new ItemStack(Items.MUSIC_DISC_CAT);
            h.assertTrue(Disc.rewardAllowed(vanilla),"unrelated reward");
            box.setTheItem(vanilla);
        });
        h.runAtTickTime(12,()->{
            h.assertTrue(box.getSongPlayer().isPlaying() && box.getComparatorOutput()==2,"vanilla disc unaffected");
            box.removeTheItem(); h.succeed();
        });
    }

    private static CraftingInput grid(Item... items) {
        return CraftingInput.of(3,3,Arrays.stream(items).map(i -> i==Items.AIR ? ItemStack.EMPTY : new ItemStack(i)).toList());
    }

    @GameTest public void stampCodecAndRecipes(GameTestHelper h) {
        var ops=h.getLevel().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        var owner=UUID.randomUUID();
        var group=UUID.randomUUID();
        var d=new Disc(TRACK,true);
        var data=Disc.CODEC.encodeStart(ops,d).getOrThrow().getAsJsonObject();
        h.assertFalse(data.has("stamp"),"no new fields on old records");
        var stack=d.stack();
        stack.set(DataComponents.CUSTOM_NAME,net.minecraft.network.chat.Component.literal("Alias"));
        var stamp=Stamp.NONE.bind(owner,"Test",true).tune(group);
        d.stamp(stack,stamp);
        var restored=ItemStack.CODEC.parse(ops,ItemStack.CODEC.encodeStart(ops,stack).getOrThrow()).getOrThrow();
        h.assertTrue(Disc.read(restored).stamp().equals(stamp) && restored.getHoverName().getString().equals("Alias"),
            "owner, group, loop and anvil name survive save");
        var c=new Catalog();
        c.validate();
        for (var base:BaseRecipe.ALL) {
            var input=grid(base.pattern(c).stream().map(name->net.minecraft.core.registries.BuiltInRegistries.ITEM
                .getValue(net.minecraft.resources.Identifier.parse(name))).toArray(Item[]::new));
            for (var other:BaseRecipe.ALL) {
                other.enable(c,true);
                var result=VinylRecipe.INSTANCE.result(input,c);
                h.assertTrue(base==other?result.getItem()==base.item():result.isEmpty(),"independent "+base+" / "+other);
                other.enable(c,false);
            }
        }
        h.succeed();
    }
    @GameTest(maxTicks=110) public void channelJoinAndStop(GameTestHelper h) {
        var pos=POS.east();
        var stamp=Stamp.NONE.tune(UUID.randomUUID());
        h.setBlock(POS,Blocks.JUKEBOX);h.setBlock(pos,Blocks.JUKEBOX);
        var a=h.getBlockEntity(POS,JukeboxBlockEntity.class);
        var b=h.getBlockEntity(pos,JukeboxBlockEntity.class);
        a.setTheItem(new Disc(TRACK,true,stamp).stack());
        h.runAtTickTime(13,()->{
            h.assertTrue(a.getSongPlayer().getTicksSinceSongStarted()>5,"first plays immediately");
            b.setTheItem(new Disc(TRACK,false,stamp).stack());
        });
        h.runAtTickTime(21,()->h.assertTrue(a.getSongPlayer().getTicksSinceSongStarted()==b.getSongPlayer().getTicksSinceSongStarted()
            && b.getSongPlayer().getTicksSinceSongStarted()>15,"different editions join on same tick"));
        h.runAtTickTime(35,()->{
            h.assertFalse(a.getSongPlayer().isPlaying() || b.getSongPlayer().isPlaying(),"same end tick");
            h.assertTrue(a.getComparatorOutput()==12 && b.getComparatorOutput()==12,"tracks remain inserted");
            h.succeed();
        });
    }
    @GameTest(maxTicks=120) public void restoredChannelOrder(GameTestHelper h) {
        var group=UUID.randomUUID();
        var lone=UUID.randomUUID();
        var owner=h.makeMockServerPlayerInLevel();
        for (var pos:List.of(POS,POS.east(),POS.south())) h.setBlock(pos,Blocks.JUKEBOX);
        var a=h.getBlockEntity(POS,JukeboxBlockEntity.class);
        var b=h.getBlockEntity(POS.east(),JukeboxBlockEntity.class);
        var c=h.getBlockEntity(POS.south(),JukeboxBlockEntity.class);
        h.runAtTickTime(65,()->{
            long anchor=h.getLevel().getServer().overworld().getGameTime()-62;
            a.setTheItem(new Disc(TRACK,false,Stamp.NONE.tune(group)).stack());
            b.setTheItem(new Disc(TRACK,true,Stamp.NONE.bind(owner.getUUID(),"Owner",true).tune(group)).stack());
            c.setTheItem(new Disc(TRACK,true,Stamp.NONE.tune(lone)).stack());
            for (var box:List.of(a,b,c)) ((ChannelClocks.Saved)box).cloudvinyl$start(anchor);
            // Deliberately restore the non-loop member before the looping one.
            Jukeboxes.observe(h.getLevel(),a.getBlockState(),a);
            Jukeboxes.observe(h.getLevel(),b.getBlockState(),b);
            h.assertTrue(a.getSongPlayer().isPlaying(),"hold non-loop until all restored peers are known");
        });
        h.runAtTickTime(78,()->{
            h.assertTrue(a.getSongPlayer().isPlaying() && b.getSongPlayer().isPlaying() &&
                a.getSongPlayer().getTicksSinceSongStarted()==b.getSongPlayer().getTicksSinceSongStarted(),
                "saved channel resumes at one tick after more than two missed loops");
            h.assertFalse(c.getSongPlayer().isPlaying(),"a different expired channel stays stopped");
            ((DiscProtection.Withdrawal)b).cloudvinyl$withdraw(owner);
            h.succeed();
        });
    }
    @GameTest(maxTicks=125) public void boundProtectionAndLoop(GameTestHelper h) {
        var owner=h.makeMockServerPlayerInLevel();
        var level=h.getLevel();
        var at=h.absolutePos(POS);
        var stamp=Stamp.NONE.bind(owner.getUUID(),"Owner",true).tune(UUID.randomUUID());
        h.setBlock(POS,Blocks.JUKEBOX);h.setBlock(POS.east(),Blocks.JUKEBOX);
        h.setBlock(POS.below(),Blocks.HOPPER);
        var a=h.getBlockEntity(POS,JukeboxBlockEntity.class);
        var b=h.getBlockEntity(POS.east(),JukeboxBlockEntity.class);
        var hopper=h.getBlockEntity(POS.below(),HopperBlockEntity.class);
        a.setTheItem(new Disc(TRACK,false,stamp).stack());
        h.assertTrue(a.getBlockState().getValue(net.minecraft.world.level.block.JukeboxBlock.HAS_RECORD),"can insert");
        h.assertTrue(((AttachmentTarget)a).getAttached(CollectorJukebox.STAMP).marks()==7,"three cabinet marks");
        h.assertFalse(a.canTakeItem(hopper,0,a.getTheItem()),"hopper transfer disallowed");
        a.popOutTheItem();
        a.setTheItem(ItemStack.EMPTY);
        h.assertTrue(a.splitTheItem(1).isEmpty() && a.getComparatorOutput()==12,"automation cannot eject");
        h.assertFalse(net.minecraft.world.level.block.piston.PistonBaseBlock.isPushable(a.getBlockState(),level,at,Direction.EAST,true,Direction.EAST),"no piston");
        h.runAtTickTime(11,()->b.setTheItem(new Disc(TRACK,true,Stamp.NONE.tune(stamp.channel().get())).stack()));
        h.runAtTickTime(70,()->{
            h.assertTrue(a.getSongPlayer().isPlaying() && b.getSongPlayer().isPlaying()
                && a.getSongPlayer().getTicksSinceSongStarted()==b.getSongPlayer().getTicksSinceSongStarted()
                && a.getSongPlayer().getTicksSinceSongStarted()<15,"loop sync across two cycles");
            h.assertTrue(hopper.isEmpty(),"hopper below stays empty");
            var out=((DiscProtection.Withdrawal)a).cloudvinyl$withdraw(owner);
            h.assertTrue(Disc.read(out).stamp().equals(stamp) && a.isEmpty(),"owner can eject");
            h.assertTrue(level.destroyBlock(at,false),"break after ejection");
        });
        h.runAtTickTime(97,()->{
            h.assertFalse(b.getSongPlayer().isPlaying(),"remaining disc finishes when loop source removed");
            h.succeed();
        });
    }
    @GameTest(maxTicks=95) public void masterGatesFollowers(GameTestHelper h) {
        var group=UUID.randomUUID();
        var owner=h.makeMockServerPlayerInLevel();
        var master=Stamp.NONE.tune(group,Stamp.Role.MASTER);
        var follower=Stamp.NONE.tune(group,Stamp.Role.FOLLOWER).bind(owner.getUUID(),"Listener",true);
        for (var at:List.of(POS,POS.east(),POS.south())) h.setBlock(at,Blocks.JUKEBOX);
        var b=h.getBlockEntity(POS,JukeboxBlockEntity.class);
        var a=h.getBlockEntity(POS.east(),JukeboxBlockEntity.class);
        var c=h.getBlockEntity(POS.south(),JukeboxBlockEntity.class);
        b.setTheItem(new Disc(TRACK,true,follower).stack());
        h.assertFalse(b.getSongPlayer().isPlaying(),"waiting insertion must not pulse play");
        h.assertTrue(b.getComparatorOutput()==12 && DiscProtection.locked(b),"waiting keeps comparator and lock");
        c.setTheItem(new Disc(new Track(TRACK.id()+1,"Other","Test",1500),false,follower).stack());
        h.runAtTickTime(9,()->{
            h.assertFalse(b.getSongPlayer().isPlaying() || c.getSongPlayer().isPlaying(),"followers alone remain idle");
            h.assertTrue(((AttachmentTarget)b).hasAttached(CollectorJukebox.STOPPED),"waiting disc visible");
            a.setTheItem(new Disc(TRACK,false,master).stack());
        });
        h.runAtTickTime(14,()->{
            h.assertTrue(a.getSongPlayer().isPlaying() && b.getSongPlayer().isPlaying()
                && a.getSongPlayer().getTicksSinceSongStarted()==b.getSongPlayer().getTicksSinceSongStarted(),
                "master starts an already inserted follower");
            h.assertFalse(c.getSongPlayer().isPlaying(),"never follow a different song with a copied channel");
            h.assertFalse(((AttachmentTarget)b).hasAttached(CollectorJukebox.STOPPED),"Jade now sees playback");
        });
        h.runAtTickTime(43,()->{
            h.assertFalse(a.getSongPlayer().isPlaying() || b.getSongPlayer().isPlaying(),"follower loop cannot outlive master");
            h.assertTrue(b.getComparatorOutput()==12 && a.getComparatorOutput()==12,"natural end retains both records");
            a.setTheItem(a.removeTheItem());
        });
        h.runAtTickTime(51,()->{
            h.assertTrue(a.getSongPlayer().isPlaying() && b.getSongPlayer().isPlaying()
                && a.getSongPlayer().getTicksSinceSongStarted()==b.getSongPlayer().getTicksSinceSongStarted(),"re-arm at zero");
            a.getSongPlayer().stop(h.getLevel(),a.getBlockState());
        });
        h.runAtTickTime(53,()->{
            h.assertFalse(b.getSongPlayer().isPlaying(),"external stop propagated");
            h.assertTrue(Disc.read(((DiscProtection.Withdrawal)b).cloudvinyl$withdraw(owner)).stamp().equals(follower),
                "personal loop and binding still intact");
            ((DiscProtection.Withdrawal)c).cloudvinyl$withdraw(owner);
            h.succeed();
        });
    }
    @GameTest(maxTicks=60) public void fileFollowerKeepsAudioRef(GameTestHelper h) {
        customFollower(h,AudioRef.Origin.FILE,5200);
    }
    @GameTest(maxTicks=60) public void directFollowerKeepsAudioRef(GameTestHelper h) {
        customFollower(h,AudioRef.Origin.DIRECT,500);
    }
    private static void customFollower(GameTestHelper h,AudioRef.Origin origin,int oldDuration) {
        var ref=new AudioRef(origin,"ab".repeat(32),PlaybackPlan.Codec.FLAC,65536,48000,2);
        var group=UUID.randomUUID();
        var track=ref.track("Master","Test",1500);
        var old=new Disc(ref.track("Old pressing","Original",oldDuration),false,
            Stamp.NONE.tune(group,Stamp.Role.FOLLOWER));
        for (var pos:List.of(POS,POS.east())) h.setBlock(pos,Blocks.JUKEBOX);
        var master=h.getBlockEntity(POS,JukeboxBlockEntity.class);
        var follower=h.getBlockEntity(POS.east(),JukeboxBlockEntity.class);
        master.setTheItem(new Disc(track,true,Stamp.NONE.tune(group,Stamp.Role.MASTER)).stack());
        h.runAtTickTime(5,()->follower.setTheItem(old.stack()));
        h.runAtTickTime(18,()->{
            var player=follower.getSongPlayer();
            h.assertTrue(master.getSongPlayer().isPlaying() && player.isPlaying()
                && player.getTicksSinceSongStarted()==master.getSongPlayer().getTicksSinceSongStarted(),
                origin+" follows the master beyond the shorter pressing");
            // The stored item deliberately keeps its old duration. Check the
            // active playback descriptor used to start a nearby listener.
            try {
                var active=Jukeboxes.class.getDeclaredField("ACTIVE");
                active.setAccessible(true);
                var session=((Map<?,?>)active.get(null)).get(follower);
                h.assertTrue(session!=null,origin+" follower has an active playback session");
                var event=session.getClass().getDeclaredMethod("event",long.class,boolean.class);
                event.setAccessible(true);
                var start=(Wire.Playback)event.invoke(session,player.getTicksSinceSongStarted(),true);
                h.assertTrue(ref.track("Old pressing","Original",track.durationMs()).equals(start.track())
                    && !start.collector(),origin+" keeps audio identity and edition while adopting the master duration");
            } catch (ReflectiveOperationException e) {throw new AssertionError(e);}
        });
        h.runAtTickTime(35,()->{
            h.assertFalse(master.getSongPlayer().isPlaying() || follower.getSongPlayer().isPlaying(),
                origin+" stops on the master clock");
            h.assertTrue(old.equals(Disc.read(follower.getTheItem())),origin+" keeps the original pressing");
            h.succeed();
        });
    }
    @GameTest(maxTicks=125) public void masterLoopAndWithdrawal(GameTestHelper h) {
        var group=UUID.randomUUID();
        var owner=h.makeMockServerPlayerInLevel();
        var master=Stamp.NONE.bind(owner.getUUID(),"Owner",true).tune(group,Stamp.Role.MASTER);
        var follower=Stamp.NONE.tune(group,Stamp.Role.FOLLOWER);
        for (var at:List.of(POS,POS.east(),POS.south())) h.setBlock(at,Blocks.JUKEBOX);
        var a=h.getBlockEntity(POS,JukeboxBlockEntity.class);
        var b=h.getBlockEntity(POS.east(),JukeboxBlockEntity.class);
        var c=h.getBlockEntity(POS.south(),JukeboxBlockEntity.class);
        a.setTheItem(new Disc(TRACK,true,master).stack());
        // Stale metadata on a follower must not set the channel duration.
        b.setTheItem(new Disc(new Track(TRACK.id(),"Other title","Test",5200),false,follower).stack());
        h.runAtTickTime(12,()->c.setTheItem(new Disc(TRACK,true,follower).stack()));
        h.runAtTickTime(18,()->{
            h.assertTrue(List.of(b,c).stream().allMatch(x->x.getSongPlayer().isPlaying() &&
                x.getSongPlayer().getTicksSinceSongStarted()==a.getSongPlayer().getTicksSinceSongStarted()),"late join");
            c.removeTheItem();
        });
        h.runAtTickTime(68,()->{
            h.assertTrue(a.getSongPlayer().isPlaying() && b.getSongPlayer().isPlaying()
                && a.getSongPlayer().getTicksSinceSongStarted()==b.getSongPlayer().getTicksSinceSongStarted()
                && a.getSongPlayer().getTicksSinceSongStarted()<12,"two master loops after a follower leaves");
            var out=((DiscProtection.Withdrawal)a).cloudvinyl$withdraw(owner);
            h.assertTrue(Disc.read(out).stamp().master(),"original master ejected");
        });
        h.runAtTickTime(69,()->{
            h.assertFalse(b.getSongPlayer().isPlaying(),"stop on the same server tick as master withdrawal");
            h.assertTrue(!b.isEmpty() && ((AttachmentTarget)b).hasAttached(CollectorJukebox.STOPPED),"wait in place");
            h.succeed();
        });
    }
    @GameTest(maxTicks=80) public void masterIsolationAndBreak(GameTestHelper h) {
        var group=UUID.randomUUID();
        var master=new Disc(TRACK,true,Stamp.NONE.tune(group,Stamp.Role.MASTER));
        var follower=new Disc(TRACK,true,Stamp.NONE.tune(group,Stamp.Role.FOLLOWER));
        for (var at:List.of(POS,POS.east(),POS.south(),POS.east().south())) h.setBlock(at,Blocks.JUKEBOX);
        var a=h.getBlockEntity(POS,JukeboxBlockEntity.class);
        var b=h.getBlockEntity(POS.east(),JukeboxBlockEntity.class);
        var c=h.getBlockEntity(POS.south(),JukeboxBlockEntity.class);
        var d=h.getBlockEntity(POS.east().south(),JukeboxBlockEntity.class);
        a.setTheItem(master.stack());
        b.setTheItem(follower.stack());
        c.setTheItem(new Disc(TRACK,true,Stamp.NONE.tune(UUID.randomUUID(),Stamp.Role.FOLLOWER)).stack());
        h.runAtTickTime(6,()->d.setTheItem(master.stack()));
        h.runAtTickTime(10,()->{
            h.assertTrue(a.getSongPlayer().isPlaying() && b.getSongPlayer().isPlaying(),"channel active");
            h.assertFalse(c.getSongPlayer().isPlaying() || d.getSongPlayer().isPlaying(),"other channel and duplicate master idle");
            h.assertTrue(h.getLevel().destroyBlock(h.absolutePos(POS),false),"unbound master cabinet removed");
        });
        h.runAtTickTime(12,()->{
            h.assertFalse(b.getSongPlayer().isPlaying() || d.getSongPlayer().isPlaying(),"break stops group without failover");
            d.setTheItem(d.removeTheItem());
        });
        h.runAtTickTime(16,()->{
            h.assertTrue(b.getSongPlayer().isPlaying() && d.getSongPlayer().isPlaying(),"master can move to a new cabinet");
            h.assertFalse(c.getSongPlayer().isPlaying(),"other same-song channel stays asleep");
            h.succeed();
        });
    }
    @GameTest public void channelRoleCodec(GameTestHelper h) {
        var ops=h.getLevel().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        var group=UUID.randomUUID();
        var old=Stamp.NONE.tune(group);
        var data=Stamp.CODEC.encodeStart(ops,old).getOrThrow().getAsJsonObject();
        h.assertFalse(data.has("role"),"legacy stamp stays byte-compatible");
        h.assertTrue(Stamp.CODEC.parse(ops,data).getOrThrow().role()==Stamp.Role.NONE,"old channels do not invent a master");
        for (boolean gold:List.of(false,true)) {
            var base=CloudVinyl.id(gold?"collector":"record");
            var item=new Disc(TRACK,gold).stack();
            var master=old.tune(group,Stamp.Role.MASTER).bind(UUID.randomUUID(),"A",true);
            Disc.read(item).stamp(item,master);
            var restored=ItemStack.CODEC.parse(ops,ItemStack.CODEC.encodeStart(ops,item).getOrThrow()).getOrThrow();
            h.assertTrue(Disc.read(restored).stamp().equals(master) && master.marks()==23
                && item.get(DataComponents.ITEM_MODEL).getPath().endsWith("_master"),"master badge survives a restart");
            var follower=master.tune(UUID.randomUUID(),Stamp.Role.FOLLOWER);
            Disc.read(restored).stamp(restored,follower);
            h.assertTrue(Disc.read(restored).stamp().follows() && follower.loop() && follower.marks()==5
                && base.equals(restored.get(DataComponents.ITEM_MODEL)),"retune demotes master and preserves stored loop");
            var custom=CloudVinyl.id("some_pack_item");
            restored.set(DataComponents.ITEM_MODEL,custom);
            Disc.read(restored).stamp(restored,master);
            h.assertTrue(custom.equals(restored.get(DataComponents.ITEM_MODEL)),"preserve non-default model");
        }
        h.succeed();
    }
    @GameTest public void standardStationPolicy(GameTestHelper h) {
        var user=h.makeMockServerPlayerInLevel();
        user.setPos(Vec3.atCenterOf(h.absolutePos(POS)).add(0,0,1.8));
        h.setBlock(POS,CloudVinyl.BINDER);h.setBlock(POS.east(),CloudVinyl.CHANNEL);
        var binder=h.getBlockEntity(POS,StationEntity.class);
        var tuner=h.getBlockEntity(POS.east(),StationEntity.class);
        var hand=net.minecraft.world.InteractionHand.MAIN_HAND;
        var input=new Disc(TRACK,false,Stamp.NONE.tune(UUID.randomUUID()));
        var original=input.stack();
        user.setItemInHand(hand,original);
        var config=Catalog.current();
        h.assertFalse(config.allowStandardBinder || config.allowStandardTuner,"both off without opt-in");
        try {
            for (boolean sneak:new boolean[]{false,true}) {
                user.setShiftKeyDown(sneak);
                binder.use(user,hand);
                tuner.use(user,hand);
                h.assertTrue(binder.count()==0 && tuner.count()==0 && original.getCount()==1
                    && input.equals(Disc.read(user.getMainHandItem())),"denial must preserve the entire stack");
            }
            config.allowStandardTuner=true;
            binder.use(user,hand);
            h.assertTrue(binder.count()==0 && original.getCount()==1,"tuner opt-in does not enable binding");
            tuner.use(user,hand);
            user.setItemInHand(hand,new Disc(TRACK,true).stack());
            tuner.use(user,hand);
            h.assertTrue(tuner.count()==2 && user.getMainHandItem().isEmpty(),"both editions accepted");
            h.assertTrue(tuner.getUpdateTag(h.getLevel().registryAccess()).getBooleanOr("standard",false),
                "a mixed tray must report the standard edition for the live Jade hint");
            config.allowStandardTuner=false;
            config.allowStandardBinder=true;
            user.setShiftKeyDown(false);
            tuner.use(user,hand);
            h.assertTrue(tuner.phase()==StationBlock.Phase.LOADED && tuner.count()==2,"recheck at start");
            user.setShiftKeyDown(true);
            user.setItemInHand(hand,new Disc(TRACK,true).stack());
            tuner.use(user,hand);
            h.assertTrue(tuner.count()==2 && !user.getMainHandItem().isEmpty(),"no additions to a disabled mixed tray");
            user.setItemInHand(hand,ItemStack.EMPTY);
            tuner.use(user,hand);
            var returned=user.getInventory().getNonEquipmentItems().stream().map(Disc::read).filter(Objects::nonNull).toList();
            h.assertTrue(tuner.count()==0 && returned.size()==2 && returned.contains(input)
                && returned.contains(new Disc(TRACK,true)),"disabled tray can still return the entire original batch");
            binder.use(user,hand);
            h.assertTrue(binder.phase()==StationBlock.Phase.WORKING && user.getMainHandItem().isEmpty()
                && binder.getUpdateTag(h.getLevel().registryAccess()).getBooleanOr("repeat",false),"binder only permits loop");
        } finally {
            config.allowStandardBinder=config.allowStandardTuner=false;
        }
        h.succeed();
    }
    @GameTest(maxTicks=660) public void bindAndTune(GameTestHelper h) {
        var owner=h.makeMockServerPlayerInLevel();
        var level=h.getLevel();
        owner.setPos(Vec3.atCenterOf(h.absolutePos(POS)).add(0,0,1.8));
        h.setBlock(POS,CloudVinyl.BINDER);h.setBlock(POS.east(),CloudVinyl.CHANNEL);
        var bind=h.getBlockEntity(POS,StationEntity.class);
        var tune=h.getBlockEntity(POS.east(),StationEntity.class);
        var hand=net.minecraft.world.InteractionHand.MAIN_HAND;
        owner.setShiftKeyDown(true);
        owner.setItemInHand(hand,new Disc(TRACK,true).stack());
        bind.use(owner,hand);
        h.assertTrue(owner.getMainHandItem().isEmpty() && bind.count()==1,"binder holds a real stack");
        owner.setItemInHand(hand,new Disc(TRACK,true).stack());
        tune.use(owner,hand);
        h.assertFalse(tune.getUpdateTag(level.registryAccess()).contains("standard"),"collector-only tray");
        owner.setItemInHand(hand,new Disc(new Track(101,"Other","x",5000),true).stack());
        tune.use(owner,hand);
        h.assertTrue(tune.count()==1 && !owner.getMainHandItem().isEmpty(),"wrong song rejected with input intact");
        owner.setItemInHand(hand,ItemStack.EMPTY);
        owner.setItemInHand(net.minecraft.world.InteractionHand.OFF_HAND,new Disc(TRACK,false).stack());
        tune.use(owner,hand);
        h.assertTrue(tune.count()==1 && !owner.getOffhandItem().isEmpty(),"disabled offhand cannot insert or cancel");
        var config=Catalog.current();
        config.allowStandardTuner=true;
        try {
            tune.use(owner,hand);
            h.assertTrue(owner.getOffhandItem().isEmpty(),"sneak-use inserts the offhand record instead of cancelling");
            h.assertTrue(tune.count()==2 && tune.phase()==StationBlock.Phase.LOADED,"wait for explicit start");
            owner.setShiftKeyDown(false);
            tune.use(owner,hand);
        } finally {
            config.allowStandardTuner=false;
        }
        for (var m:List.of(bind,tune)) {
            int duration=m.remaining();
            h.assertTrue(duration>=300 && duration<=600 && duration%20==0,"15–30 seconds");
            var tag=m.getUpdateTag(level.registryAccess());
            h.assertFalse(tag.contains("records") || tag.contains("user"),"no private tray stacks in sync");
            var copy=(StationEntity)net.minecraft.world.level.block.entity.BlockEntity.loadStatic(
                m.getBlockPos(),m.getBlockState(),m.saveWithFullMetadata(level.registryAccess()),level.registryAccess());
            copy.setLevel(level);
            h.assertTrue(copy.count()==m.count() && copy.remaining()==duration && copy.phase()==m.phase(),"save mid-job");
            h.runAtTickTime(duration-3,()->h.assertTrue(m.phase()==StationBlock.Phase.WORKING,"not early"));
        }
        h.runAtTickTime(609,()->{
            owner.setPos(Vec3.atCenterOf(h.absolutePos(POS)).add(0,0,1.8));
            var slots=owner.getInventory().getNonEquipmentItems();
            for (int i=0;i<slots.size();i++) owner.getInventory().setItem(i,new ItemStack(Items.APPLE));
            owner.getInventory().setItem(0,ItemStack.EMPTY);
            tune.use(owner,hand);
            h.assertTrue(tune.count()==2 && owner.getInventory().getItem(0).isEmpty(),"no partial pickup with one free slot");
            owner.getInventory().clearContent();
            for (var m:List.of(bind,tune)) {
                h.assertTrue(m.phase()==StationBlock.Phase.READY,"finished");
                var snapshot=(StationEntity)net.minecraft.world.level.block.entity.BlockEntity.loadStatic(
                    m.getBlockPos(),m.getBlockState(),m.saveWithFullMetadata(level.registryAccess()),level.registryAccess());
                snapshot.setLevel(level);
                h.assertTrue(snapshot.count()==m.count() && snapshot.phase()==StationBlock.Phase.READY &&
                    snapshot.getUpdateTag(level.registryAccess()).equals(m.getUpdateTag(level.registryAccess())),"ready after restart");
                m.use(owner,hand);m.use(owner,hand);
                h.assertTrue(m.count()==0,"single withdrawal");
            }
            var records=owner.getInventory().getNonEquipmentItems().stream().map(Disc::read).filter(Objects::nonNull).toList();
            var synced=records.stream().filter(r->r.stamp().channel().isPresent()).toList();
            h.assertTrue(records.size()==3 && records.stream().filter(r->r.stamp().loop() && r.stamp().allows(owner)).count()==1,"all three returned");
            h.assertTrue(synced.size()==2 && synced.get(0).stamp().channel().equals(synced.get(1).stamp().channel())
                && synced.get(0).collector()!=synced.get(1).collector(),"same channel, editions preserved");
            h.assertTrue(synced.get(0).collector() && synced.get(0).stamp().master() && synced.get(1).stamp().follows(),
                "first inserted, not last or last hand, is the only master");
            h.succeed();
        });
    }
}
