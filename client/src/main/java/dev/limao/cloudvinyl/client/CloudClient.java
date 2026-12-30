package dev.limao.cloudvinyl.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.limao.cloudvinyl.*;
import dev.limao.cloudvinyl.compat.QuestSelector;
import dev.limao.cloudvinyl.music.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.*;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import java.lang.ref.WeakReference;
import java.util.UUID;

public final class CloudClient implements ClientModInitializer {
    public static Catalog catalog = new Catalog();
    public static boolean operator;
    public static KeyMapping adminKey;
    // Set only by Jade's optional client registration callback.
    public static java.util.function.Consumer<Screen> jadeSettings;
    private static ClientPacketListener session;
    static long mixPackets,mixEvents;
    private static void mixed(Wire.Mix mix) {
        mixPackets++;
        mixEvents+=mix.events().size();
        Listening.receive(mix);
    }
    private static PersonalLibrary library;
    private static UUID profile;
    private static AbstractContainerScreen<?> inventoryRequest;
    // A sound, Jade or CloudVinyl settings screen may cover the bench while
    // another player changes its binding. Keep the live view's token current.
    private static WeakReference<ShopScreen> benchView=new WeakReference<>(null);
    private static long inventoryDeadline;

    static PersonalLibrary library() {
        UUID current=Minecraft.getInstance().getUser().getProfileId();
        if (library==null || !current.equals(profile)) {
            if (library!=null) library.flush();
            library=new PersonalLibrary(FabricLoader.getInstance().getConfigDir().resolve("cloudvinyl/library"),current);
            profile=current;
        }
        return library;
    }
    static void openFromInventory(AbstractContainerScreen<?> inventory) {
        inventoryRequest=inventory;
        inventoryDeadline=PixelScreen.now()+10_000;
        request("open",0,"");
    }

    public static void marks(Stamp stamp,java.util.function.Consumer<Component> tip) {
        if (stamp.bound()) tip.accept(Component.translatable(stamp.receiver()?"cloudvinyl.receiver_owner":"cloudvinyl.owner",stamp.ownerLabel()).withStyle(net.minecraft.ChatFormatting.GOLD));
        if (stamp.loop()) tip.accept(Component.translatable(stamp.follows()?"cloudvinyl.loop_stored":"cloudvinyl.loop")
            .withStyle(stamp.follows()?net.minecraft.ChatFormatting.GRAY:net.minecraft.ChatFormatting.GREEN));
        if (stamp.channel().isPresent()) {
            String key=switch(stamp.role()) {
                case MASTER -> "cloudvinyl.channel.master";
                case FOLLOWER -> "cloudvinyl.channel.follower";
                case RECEIVER -> "cloudvinyl.channel.receiver";
                case NONE -> "cloudvinyl.channel";
            };
            tip.accept(Component.translatable(key,stamp.code()).withStyle(stamp.master()?
                net.minecraft.ChatFormatting.GOLD:net.minecraft.ChatFormatting.LIGHT_PURPLE));
        }
    }

    public static Component stationEditions(boolean tuner) {
        boolean standard=catalog.allowsStandard(tuner);
        return Component.translatable(standard?"cloudvinyl.station.both":"cloudvinyl.station.collector_only")
            .withStyle(standard?net.minecraft.ChatFormatting.AQUA:net.minecraft.ChatFormatting.GOLD);
    }

    public static Component unsealerEditions() {
        return Component.translatable(catalog.allowStandardUnsealer?"cloudvinyl.unseal.both":"cloudvinyl.unseal.collector")
            .withStyle(net.minecraft.ChatFormatting.GOLD);
    }

    public static Component blankHint() {
        return Component.translatable("cloudvinyl.tune_bulk").withStyle(net.minecraft.ChatFormatting.LIGHT_PURPLE);
    }
    @Override public void onInitializeClient() {
        net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback.EVENT.register((stack,context,flags,lines)->{
            var disc=Disc.read(stack);
            if (disc!=null) {
                marks(disc.stamp(),lines::add);
                if (disc.stamp().bound())
                    lines.add(Component.translatable("cloudvinyl.break_warning").withStyle(net.minecraft.ChatFormatting.RED));
            }
            else if (stack.getItem()==CloudVinyl.BLANK) {
                var group=Receiver.channel(stack);
                if (group!=null) {
                    marks(Receiver.mark(group),lines::add);
                    lines.add(Component.translatable("cloudvinyl.receiver_hint").withStyle(net.minecraft.ChatFormatting.GRAY));
                    lines.add(Component.translatable("cloudvinyl.receiver_binding").withStyle(net.minecraft.ChatFormatting.GRAY));
                } else if (catalog.allowBlankTuner) lines.add(blankHint());
            } else if (stack.getItem()==CloudVinyl.SPOTLIGHT_ITEM) {
                var channel=SpotlightEntity.channel(stack);
                if (channel!=null) marks(Stamp.NONE.tune(channel),lines::add);
                lines.add(Component.translatable(channel!=null?"cloudvinyl.lamp.use":"cloudvinyl.lamp.tune").withStyle(net.minecraft.ChatFormatting.AQUA));
                lines.add(Component.translatable("cloudvinyl.lamp.place").withStyle(net.minecraft.ChatFormatting.GRAY));
            } else if (stack.getItem()==CloudVinyl.UNSEALER_ITEM) {
                lines.add(unsealerEditions());
                lines.add(Component.translatable("cloudvinyl.unseal.info").withStyle(net.minecraft.ChatFormatting.AQUA));
                lines.add(Component.translatable("cloudvinyl.unseal.owner").withStyle(net.minecraft.ChatFormatting.GRAY));
            } else if (stack.getItem()==CloudVinyl.BINDER_ITEM || stack.getItem()==CloudVinyl.CHANNEL_ITEM) {
                boolean tune=stack.getItem()==CloudVinyl.CHANNEL_ITEM;
                lines.add(stationEditions(tune));
                if (tune) {
                    lines.add(Component.translatable("cloudvinyl.tune_master").withStyle(net.minecraft.ChatFormatting.GOLD));
                    if (catalog.allowBlankTuner) lines.add(blankHint());
                    lines.add(Component.translatable(catalog.allowBlankTuner?"cloudvinyl.tune_extend":"cloudvinyl.tune_fixed").withStyle(net.minecraft.ChatFormatting.AQUA));
                }
                lines.add(Component.translatable(tune?"cloudvinyl.jade.channel_empty":"cloudvinyl.jade.binder_empty").withStyle(net.minecraft.ChatFormatting.GRAY));
                lines.add(Component.translatable(tune?"cloudvinyl.tune_hint":"cloudvinyl.bind_hint").withStyle(net.minecraft.ChatFormatting.DARK_AQUA));
            }
        });
        if (Music.source.getClass()==NetEaseMetadata.class) Music.source=new NetEase();
        Preferences.load();
        AudioClient.register();
        DirectionalBass.enabled(Preferences.data.bassCompensation);
        NativeReverb.enable(Preferences.data.nativeAcceleration);
        InventoryLauncher.register();
        CollectorModel.register();
        DanceStage.register();
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents.CHUNK_LOAD.register((level,chunk)->SpotlightRenderer.changed());
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents.CHUNK_UNLOAD.register((level,chunk)->SpotlightRenderer.changed());
        net.minecraft.client.renderer.blockentity.BlockEntityRenderers.register(CloudVinyl.SPOTLIGHT_ENTITY,ctx->new SpotlightRenderer());
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((mc,level)->
            Listening.enterLevel(level.dimension().identifier().toString()));
        adminKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.cloudvinyl.open", InputConstants.Type.KEYSYM,
            InputConstants.UNKNOWN.getValue(), KeyMapping.Category.register(CloudVinyl.id("main"))));
        ClientPlayConnectionEvents.JOIN.register((connection, sender, mc) -> {
            if (session != null && session != connection) clearSession();
            session = connection;
        });
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            // DISCONNECT can run on Netty, and vanilla drops pending tasks while leaving
            // a world. Observe the session from the render thread instead of queuing GL work.
            if (session != null && (mc.getConnection() != session || !session.getConnection().isConnected()))
                clearSession();
            while (adminKey.consumeClick()) {
                if (mc.player != null && mc.gui.screen() == null) request("open", 0, "");
            }
            AudioClient.tick();
            CollectionView.tick(mc);
            Listening.tick();
            DanceStage.tick(mc);
            RecordCaptions.tick(mc);
            if (library!=null) library.tick();
            if (inventoryRequest!=null && PixelScreen.now()>inventoryDeadline) inventoryRequest=null;
        });
        ClientPlayNetworking.registerGlobalReceiver(Wire.Reply.TYPE, (reply, ctx) -> receive(reply));
        ClientPlayNetworking.registerGlobalReceiver(Wire.Mix.TYPE, (mix,ctx) -> mixed(mix));
        ClientPlayNetworking.registerGlobalReceiver(Wire.CustomMix.TYPE, (packet,ctx) -> mixed(packet.mix()));
        ClientPlayNetworking.registerGlobalReceiver(Wire.TunedMix.TYPE, (packet,ctx) -> mixed(packet.mix()));
        ClientPlayNetworking.registerGlobalReceiver(Wire.LegacyMix.TYPE, (old,ctx) -> mixed(old.mix()));
        // When exiting directly the normal client queue may no longer be drained.
        ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> clearSession());
        if (CloudVinyl.hasQuests()) QuestSelector.register();
    }
    private static void clearSession() {
        session = null;
        benchView.clear();
        mixPackets=mixEvents=0;
        inventoryRequest=null;
        Listening.clear();
        AudioClient.clear();
        DanceStage.clear();
        if (library!=null) library.flush();
        Covers.clear();
        dev.limao.cloudvinyl.music.Music.clear();
        operator = false;
        catalog = new Catalog();
        CollectorModel.clear();
        CollectionView.disconnect();
    }
    public static void request(String action, long id, String value) {
        send(new Wire.Request(action, id, catalog.revision, value));
    }
    public static void send(Wire.Request req) {
        if (Minecraft.getInstance().getConnection() == null || !ClientPlayNetworking.canSend(Wire.Request.TYPE)) {
            reply("服务器没有安装云胶唱片"); return;
        }
        ClientPlayNetworking.send(req);
    }
    private static void receive(Wire.Reply reply) {
        var mc = Minecraft.getInstance();
        switch (reply.action()) {
            case "play" -> Listening.receive(new Wire.Mix(java.util.List.of(
                Catalog.JSON.fromJson(reply.json(), Wire.Playback.class)),reply.arrivalNanos()));
            case "tunerOpen","tunerState" -> {
                var state=Catalog.JSON.fromJson(reply.json(),TuningPanel.State.class);
                if (reply.action().equals("tunerOpen")) mc.gui.setScreen(new TunerScreen(state));
                else if (mc.gui.screen() instanceof TunerScreen tuner) tuner.update(state);
            }
            case "tunerClosed" -> {
                if (mc.gui.screen() instanceof TunerScreen tuner && tuner.session()==Catalog.JSON.fromJson(reply.json(),Long.class)) {
                    mc.gui.setScreen(null);
                    message("已离开调谐台或使用权限已变化");
                }
            }
            case "message" -> reply(Catalog.JSON.fromJson(reply.json(), String.class));
            case "revision" -> catalog.revision=Catalog.JSON.fromJson(reply.json(),Long.class);
            case "admin", "bench", "sync", "machine" -> {
                var state = Catalog.JSON.fromJson(reply.json(), Wire.State.class);
                var previous = catalog;
                if (state.catalog()!=null) catalog = state.catalog();
                operator = state.operator();
                if (previous!=catalog) {
                    CollectionView.update(previous,catalog);
                    CollectorModel.settingsChanged();
                }
                if ("admin".equals(reply.action()) && operator) {
                    var parent=inventoryRequest;
                    inventoryRequest=null;
                    if (parent!=null && (mc.gui.screen()!=parent || !parent.getMenu().getCarried().isEmpty())) return;
                    mc.gui.setScreen(new ShopScreen(true,0,parent));
                }
                else if ("bench".equals(reply.action())) {
                    var shop=new ShopScreen(false,state.bench());
                    benchView=new WeakReference<>(shop);
                    mc.gui.setScreen(shop);
                    shop.updated(state);
                } else if ("machine".equals(reply.action())) {
                    var bench=benchView.get();
                    if (bench!=null) bench.updated(state);
                } else if (mc.gui.screen() instanceof ShopScreen shop) shop.updated(state);
                else if (mc.gui.screen() instanceof PlaybackPage page) page.playback().machineUpdated(state);
                else if (!operator && (mc.gui.screen() instanceof RecipeScreen || mc.gui.screen() instanceof PolicyScreen || mc.gui.screen() instanceof EquipmentScreen || mc.gui.screen() instanceof CustomMusicScreen || mc.gui.screen() instanceof RemoveCustomScreen))
                    mc.gui.setScreen(null);
                if (state.message() != null && !state.message().isBlank()) reply(state.message());
            }
        }
    }
    private static void reply(String text) {
        if (Minecraft.getInstance().gui.screen() instanceof PixelScreen panel) panel.reply(text);
        else message(text);
    }
    public static void message(String text) {
        var mc = Minecraft.getInstance();
        if (mc.gui.screen() instanceof PixelScreen panel) panel.notice(text);
        else if (mc.player != null) mc.player.sendOverlayMessage(Component.literal(RecordText.fit("云胶唱片 · " + text,RecordText.width())));
    }
}
