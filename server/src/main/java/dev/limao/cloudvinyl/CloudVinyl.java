package dev.limao.cloudvinyl;

import dev.limao.cloudvinyl.compat.QuestRewards;
import dev.limao.cloudvinyl.music.Track;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

public final class CloudVinyl implements ModInitializer {
    public static final String MOD = "cloudvinyl";
    public static final Logger LOG = LoggerFactory.getLogger("CloudVinyl");
    public static Identifier id(String path) { return Identifier.fromNamespaceAndPath(MOD, path); }
    public static final ResourceKey<JukeboxSong> STREAM = ResourceKey.create(Registries.JUKEBOX_SONG, id("stream"));
    public static DataComponentType<Disc> DISC;
    public static Item RECORD, BLANK, PRESS_ITEM;
    public static EngraverBlock PRESS;
    public static StationBlock BINDER, CHANNEL;
    public static Item BINDER_ITEM, CHANNEL_ITEM;
    public static net.minecraft.world.level.block.entity.BlockEntityType<StationEntity> STATION_ENTITY;
    public static net.minecraft.world.level.block.entity.BlockEntityType<EngraverBlockEntity> PRESS_ENTITY;
    public static SoundEvent AUDIO;
    // The creative inventory is rebuilt from the connected server's view, never a local config.
    public static List<Track> creative = List.of();

    private static Item.Properties item(String path) {
        return new Item.Properties().setId(ResourceKey.create(Registries.ITEM, id(path)));
    }
    private static StationBlock station(String name,boolean channel) {
        return Registry.register(BuiltInRegistries.BLOCK,id(name),new StationBlock(BlockBehaviour.Properties.of()
            .setId(ResourceKey.create(Registries.BLOCK,id(name))).strength(3.5f,6).sound(SoundType.COPPER)
            .pushReaction(net.minecraft.world.level.material.PushReaction.BLOCK).requiresCorrectToolForDrops()
            .lightLevel(s->switch(s.getValue(StationBlock.PHASE)) {
                case WORKING -> 7; case READY -> 4; default -> 0;
            }),channel));
    }
    private static Item stationItem(String name,StationBlock block) {
        return Registry.register(BuiltInRegistries.ITEM,id(name),new BlockItem(block,item(name).useBlockDescriptionPrefix()));
    }
    @Override public void onInitialize() {
        DISC = Registry.register(BuiltInRegistries.DATA_COMPONENT_TYPE, id("disc"),
            DataComponentType.<Disc>builder().persistent(Disc.CODEC).build());
        AUDIO = Registry.register(BuiltInRegistries.SOUND_EVENT, id("stream"), SoundEvent.createVariableRangeEvent(id("stream")));
        BLANK = Registry.register(BuiltInRegistries.ITEM, id("blank_record"), new Item(item("blank_record").stacksTo(16)));
        RECORD = Registry.register(BuiltInRegistries.ITEM, id("record"),
            new Item(item("record").stacksTo(1).rarity(Rarity.RARE).jukeboxPlayable(STREAM)));
        PRESS = Registry.register(BuiltInRegistries.BLOCK, id("engraver"), new EngraverBlock(BlockBehaviour.Properties.of()
            .setId(ResourceKey.create(Registries.BLOCK, id("engraver"))).strength(3.5f, 6).sound(SoundType.COPPER)
            .pushReaction(net.minecraft.world.level.material.PushReaction.BLOCK)
            .requiresCorrectToolForDrops().lightLevel(s -> switch (s.getValue(EngraverBlock.PHASE)) {
                case WORKING -> 7; case READY -> 4; default -> 0;
            })));
        PRESS_ENTITY=Registry.register(BuiltInRegistries.BLOCK_ENTITY_TYPE,id("engraver"),
            net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder
                .create(EngraverBlockEntity::new,PRESS).build());
        EngraverBlock.register();
        PRESS_ITEM = Registry.register(BuiltInRegistries.ITEM, id("engraver"),
            new BlockItem(PRESS, item("engraver").useBlockDescriptionPrefix()));
        BINDER=station("binder",false);
        CHANNEL=station("channel_station",true);
        STATION_ENTITY=Registry.register(BuiltInRegistries.BLOCK_ENTITY_TYPE,id("station"),
            net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder
                .create(StationEntity::new,BINDER,CHANNEL).build());
        BINDER_ITEM=stationItem("binder",BINDER);
        CHANNEL_ITEM=stationItem("channel_station",CHANNEL);
        StationBlock.register();
        DiscProtection.register();
        ChannelClocks.register();
        Registry.register(BuiltInRegistries.CREATIVE_MODE_TAB, id("collection"), FabricCreativeModeTab.builder()
            .title(Component.translatable("itemGroup.cloudvinyl")).icon(() -> new ItemStack(PRESS_ITEM))
            .displayItems((ctx, out) -> {
                out.accept(PRESS_ITEM);
                out.accept(BLANK);
                out.accept(BINDER_ITEM);
                out.accept(CHANNEL_ITEM);
                for (Track track : creative) out.accept(new Disc(track, true).stack());
            }).build());
        Registry.register(BuiltInRegistries.RECIPE_SERIALIZER, id("pressing"), VinylRecipe.SERIALIZER);
        Drops.register();
        CollectorJukebox.register();
        Wire.common();
        Workshop.register();
        ServerLifecycleEvents.SERVER_STARTING.register(server -> Catalog.load());
        ServerTickEvents.END_SERVER_TICK.register(Jukeboxes::tick);
        ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player,from,to)->Jukeboxes.changedLevel(player));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            Jukeboxes.clear();
            Workshop.clear();
            dev.limao.cloudvinyl.music.Music.clear();
            Catalog.reset();
        });
        if (hasQuests()) QuestRewards.register();
        LOG.info("云胶唱片已加载 / CloudVinyl ready");
    }
    public static boolean hasQuests() {
        return FabricLoader.getInstance().isModLoaded("ftbquests") && FabricLoader.getInstance().isModLoaded("ftblibrary");
    }
}
