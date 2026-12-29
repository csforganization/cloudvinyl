package dev.limao.cloudvinyl;

import dev.limao.cloudvinyl.music.Track;
import net.minecraft.util.RandomSource;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CatalogTest {
    @Test void spotlightRangeDefaultsTo32AndKeepsExplicitServerSettings() {
        assertEquals(32,new Catalog().spotlightRange);
        assertEquals(32,Catalog.JSON.fromJson("{}",Catalog.class).publicView().spotlightRange);
        var saved=Catalog.JSON.fromJson("{\"spotlightRange\":64}",Catalog.class);
        assertEquals(64,saved.publicView().spotlightRange);
        for (int range:List.of(1,32,80,128)) {
            Workshop.update(saved,new Wire.Request("spotlightRange",0,0,Integer.toString(range)));
            assertEquals(range,Catalog.JSON.fromJson(Catalog.JSON.toJson(saved),Catalog.class).publicView().spotlightRange);
        }
        for (int invalid:List.of(0,129)) {
            var c=new Catalog();
            c.spotlightRange=invalid;
            assertThrows(IllegalArgumentException.class,c::validate);
        }
    }
    @Test void oldAndNewStagesSwayWithPlayersAndBroadcastIndependentOperatorChanges() {
        for (var c:List.of(new Catalog(),Catalog.JSON.fromJson("{\"dancing\":true}",Catalog.class))) {
            assertTrue(c.dancing && c.playerMotion && c.publicView().playerMotion);
            assertFalse(c.spinDancers || c.publicView().spinDancers);
            Workshop.update(c,new Wire.Request("spinDancers",0,0,""));
            assertTrue(c.publicView().spinDancers && c.publicView().playerMotion);
            Workshop.update(c,new Wire.Request("playerMotion",0,0,""));
            var guest=Catalog.JSON.fromJson(Catalog.JSON.toJson(c),Catalog.class).publicView();
            assertTrue(guest.dancing && guest.spinDancers && guest.spotlights);
            assertFalse(guest.playerMotion || guest.hasRecipes());
        }
    }
    @Test void blankTuningIsOptOutWithSeparateStandardAndRecipeSwitches() {
        var toggle=new Wire.Request("allowBlankTuner",0,0,"");
        for (var c:List.of(new Catalog(),Catalog.JSON.fromJson("{\"allowStandardBinder\":true}",Catalog.class))) {
            assertTrue(c.allowBlankTuner && c.publicView().allowBlankTuner);
            var before=c.allowStandardBinder;
            Workshop.update(c,toggle);
            var loaded=Catalog.JSON.fromJson(Catalog.JSON.toJson(c),Catalog.class);
            assertFalse(loaded.allowBlankTuner || loaded.publicView().allowBlankTuner);
            assertEquals(before,loaded.allowStandardBinder);
            assertFalse(loaded.allowStandardTuner || loaded.channelCrafting || loaded.crafting);
            Workshop.update(loaded,toggle);
            assertTrue(loaded.allowBlankTuner);
        }
    }
    @Test void oldAndNewServersRequireSeparateOptInsForStandardDiscs() {
        for (var c:List.of(new Catalog(),Catalog.JSON.fromJson(
                "{\"crafting\":true,\"binderCrafting\":true,\"channelCrafting\":true}",Catalog.class))) {
            c.explicitRecipes();
            assertFalse(c.allowsStandard(false));
            assertFalse(c.allowsStandard(true));
            Workshop.update(c,new Wire.Request("crafting",4,0,""));
            Workshop.update(c,new Wire.Request("engraving",0,0,""));
            assertFalse(c.allowStandardBinder || c.allowStandardTuner);
            assertFalse(c.publicView().allowStandardBinder || c.publicView().allowStandardTuner);
        }
    }
    @Test void standardStationChangesPersistAndReachGuestsWithoutChangingRecipes() {
        var c=new Catalog();
        var original=new Catalog();
        var binder=new Wire.Request("allowStandardBinder",0,0,"");
        var tuner=new Wire.Request("allowStandardTuner",0,0,"");
        int i=0;
        for (var action:List.of(binder,tuner,binder,tuner)) {
            Workshop.update(c,action);
            c=Catalog.JSON.fromJson(Catalog.JSON.toJson(c),Catalog.class);
            var guest=Catalog.JSON.fromJson(Catalog.JSON.toJson(c.publicView()),Catalog.class);
            assertEquals(i<2,guest.allowsStandard(false));
            assertEquals(i==1 || i==2,guest.allowsStandard(true));
            assertTrue(c.sameRecipes(original) && c.engraving && !c.hasRecipes());
            i++;
        }
    }
    @Test void reverbDefaultsOnAndServerPolicyIsIndependentOfTheCollectorTexture() {
        var c=Catalog.JSON.fromJson("{\"collectorJukebox\":false}",Catalog.class);
        assertTrue(c.collectorReverb);
        var action=new Wire.Request("collectorReverb",0,0,"");
        Workshop.update(c,action);
        assertFalse(c.publicView().collectorReverb);
        assertFalse(Catalog.JSON.fromJson(Catalog.JSON.toJson(c),Catalog.class).collectorReverb);
        assertFalse(c.collectorJukebox);
        Workshop.update(c,action);
        assertTrue(c.publicView().collectorReverb);
        assertFalse(c.publicView().collectorJukebox);
    }
    @Test void collectorLookIsPublicAndIndependentOfCraftingAndEngraving() {
        var old=Catalog.JSON.fromJson("{\"engraving\":false,\"crafting\":true}",Catalog.class);
        assertTrue(old.collectorJukebox);
        var request=new Wire.Request("collectorJukebox",0,0,"");
        Workshop.update(old,request);
        assertFalse(old.publicView().collectorJukebox);
        assertFalse(Catalog.JSON.fromJson(Catalog.JSON.toJson(old),Catalog.class).collectorJukebox);
        assertTrue(old.crafting);
        assertFalse(old.engraving);
        Workshop.update(old,request);
        assertTrue(old.publicView().collectorJukebox);
    }
    @Test void missingRecipeKeysInOlderFilesPreserveTheOriginalMaterials() {
        var old=Catalog.JSON.fromJson("{\"crafting\":true,\"stock\":4}",Catalog.class);
        assertTrue(old.crafting);
        assertEquals(4,old.stock);
        assertEquals(Catalog.DEFAULT_BLANK,old.blankRecipe);
        assertEquals(Catalog.DEFAULT_ENGRAVER,old.engraverRecipe);
        assertEquals("minecraft:amethyst_shard",old.blankRecipe.get(4));
        assertEquals("minecraft:jukebox",old.engraverRecipe.get(4));
    }
    @Test void recipeActionsPreserveEmptyCellsAndDoNotEnableTheGlobalSwitch() {
        var c=new Catalog();
        for (String value:List.of("", "diamond", ",,,,,,,", ",,,,,,,,,", "diamond,,,,,,,,,bad")) {
            assertThrows(IllegalArgumentException.class,()->Workshop.update(c,new Wire.Request("blankRecipe",0,0,value)));
            assertThrows(IllegalArgumentException.class,()->Workshop.update(c,new Wire.Request("engraverRecipe",0,0,value)));
        }
        Workshop.update(c,new Wire.Request("blankRecipe",0,0,",,diamond,,gold_block,,,,"));
        assertEquals(List.of("","","diamond","","gold_block","","","",""),c.blankRecipe);
        assertEquals(Catalog.DEFAULT_ENGRAVER,c.engraverRecipe);
        Workshop.update(c,new Wire.Request("engraverRecipe",0,0,"jukebox,,,,,,,,"));
        assertEquals("jukebox",c.engraverRecipe.getFirst());
        assertEquals("diamond",c.blankRecipe.get(2));
        assertFalse(c.crafting);
        assertTrue(c.recipes.isEmpty());
    }
    @Test void inactiveChangesStayPrivateUntilEnabledAndTriggerLiveUpdatesAfterwards() {
        var c=new Catalog();
        var d=new Catalog();
        c.blankRecipe=List.of("diamond","","","","","","","","");
        c.engraverRecipe=List.of("jukebox","","","","","","","","");
        assertTrue(c.sameRecipes(d));
        assertEquals(Catalog.DEFAULT_BLANK,c.publicView().blankRecipe);
        assertEquals(Catalog.DEFAULT_ENGRAVER,c.publicView().engraverRecipe);
        c.crafting=true;
        assertFalse(c.sameRecipes(d));
        d.crafting=true;
        assertFalse(c.sameRecipes(d));
        d.blankRecipe=c.blankRecipe;
        assertFalse(c.sameRecipes(d));
        var player=Catalog.JSON.fromJson(Catalog.JSON.toJson(c.publicView()),Catalog.class);
        assertTrue(c.sameRecipes(player));
        assertEquals(c.blankRecipe,player.blankRecipe);
        assertEquals(c.engraverRecipe,player.engraverRecipe);
    }
    @Test void oldRecipeSwitchIsOnlyAFallbackAndEveryTableIsIndependent() {
        var old=Catalog.JSON.fromJson("{\"crafting\":true,\"engraverCrafting\":false}",Catalog.class);
        old.explicitRecipes();
        assertTrue(old.blankCrafting && !old.engraverCrafting && !old.binderCrafting && !old.channelCrafting);
        assertTrue(old.hasRecipes());
        var fresh=new Catalog();
        fresh.explicitRecipes();
        assertFalse(fresh.hasRecipes());
        for (var b:BaseRecipe.ALL) {
            var request=new Wire.Request("toggleRecipe",b.id,0,"");
            Workshop.update(fresh,request);
            fresh.explicitRecipes();
            assertTrue(fresh.hasRecipes());
            assertTrue(b.enabled(fresh.publicView()));
            for (var other:BaseRecipe.ALL) assertEquals(b==other,other.enabled(fresh));
            Workshop.update(fresh,request);
            assertFalse(fresh.hasRecipes());
        }
        assertThrows(IllegalArgumentException.class,()->BaseRecipe.of(Long.MIN_VALUE));
        assertThrows(IllegalArgumentException.class,()->BaseRecipe.of(0x1_0000_0000L));
    }
    @Test void defaultsAndAllowDeny() {
        var c=new Catalog();
        assertFalse(c.crafting);
        assertTrue(c.natural.isEmpty() && c.recipes.isEmpty() && c.collection.isEmpty());
        assertArrayEquals(new double[]{1,1.5,.25,1,2},c.chances);
        assertEquals(32,c.emeralds); assertEquals(1,c.stock);
        assertTrue(c.accepts(2)); assertFalse(c.accepts(0));
        c.allowListOnly=true;
        assertFalse(c.accepts(2)); c.allow.add(2L); assertTrue(c.accepts(2));
        c.deny.add(2L); assertFalse(c.accepts(2)); c.deny.clear();
        c.engraving=false; assertFalse(c.accepts(2));
        var player=c.publicView();
        assertTrue(player.allow.isEmpty() && player.deny.isEmpty() && player.natural.isEmpty());
        assertFalse(player.engraving);
    }
    @Test void invalidConfigurationIsRejected() {
        for(double n:new double[]{Double.NEGATIVE_INFINITY,Double.NaN,100.01,-1}) {
            var c=new Catalog(); c.chances[1]=n;
            assertThrows(IllegalArgumentException.class,c::validate);
        }
        var c=new Catalog(); c.stock=0; assertThrows(IllegalArgumentException.class,c::validate);
        c.stock=1; c.emeralds=65; assertThrows(IllegalArgumentException.class,c::validate);
        c.emeralds=1; c.allow.add(null); assertThrows(IllegalArgumentException.class,c::validate);
        c.allow.clear(); c.collection.put(42L,new Track(4,"a","b",10));
        assertThrows(IllegalArgumentException.class,c::validate);
    }
    @Test void sizeDoesNotMultiplyDropRate() {
        var small=new Catalog(); var large=new Catalog();
        var seed1=RandomSource.create(936); var seed2=RandomSource.create(936);
        for (int i=1;i<=512;i++) {
            var track = new Track(i,"Song "+i,"Fixture",500);
            if (i==1) small.natural.put((long)i,track);
            large.natural.put((long)i,track);
        }
        var selected=new HashSet<Long>(); int positives=0;
        for (int i=0;i<100000;i++) {
            var a=Drops.roll(small,0,seed1);
            var b=Drops.roll(large,0,seed2);
            assertEquals(a==null,b==null);
            if (b!=null) {positives++;selected.add(b.id());}
        }
        assertTrue(positives>850 && positives<1150,"actual="+positives);
        assertTrue(selected.size()>350);
    }
    @Test void categoriesExcludeUnrelatedSources() {
        assertEquals(-1,Drops.category("chests/shipwreck_treasure"));
        assertEquals(-1,Drops.category("entities/zombie"));
        assertEquals(-1,Drops.category("chests/trial_chambers/reward_common"));
        assertEquals(2,Drops.category("chests/village/village_fisher"));
        assertEquals(3,Drops.category("entities/creeper"));
    }
}
