package dev.limao.cloudvinyl;

import com.mojang.brigadier.arguments.LongArgumentType;
import dev.limao.cloudvinyl.music.Music;
import dev.limao.cloudvinyl.music.AudioRef;
import java.util.concurrent.CompletableFuture;
import dev.limao.cloudvinyl.music.Track;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractCraftingMenu;
import net.minecraft.world.InteractionHand;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.function.Consumer;

public final class Workshop {
    private record Bench(WeakReference<EngraverBlockEntity> machine,long token) {}
    private static final Map<UUID,Bench> BENCHES = new HashMap<>();
    private static final Map<UUID,ServerPlayer> PENDING = new HashMap<>();
    private static final Map<UUID,Integer> LAST = new HashMap<>();
    private static final Map<UUID,Boolean> ADMINS = new HashMap<>();
    private static final Map<UUID,Long> SENT = new HashMap<>();
    private static long sequence;
    public static boolean operator(ServerPlayer player) { return Commands.LEVEL_GAMEMASTERS.check(player.permissions()); }
    private static void state(ServerPlayer player, String action, long token, String message) {
        boolean admin = operator(player);
        var id=player.getUUID();
        boolean sameRole=Objects.equals(ADMINS.put(id,admin),admin);
        boolean current=Objects.equals(SENT.put(id,Catalog.current().revision),Catalog.current().revision);
        // A panel open or completed engraving usually needs only a fresh token and notice.
        boolean known=sameRole && current && !action.equals("sync") && compact(player);
        var view = known ? null : admin ? Catalog.current() : Catalog.current().publicView();
        Wire.BenchInfo info=null;
        var open=BENCHES.get(id);
        var machine=token!=0 && open!=null?open.machine().get():null;
        if (machine!=null) info=new Wire.BenchInfo(machine.bound(),machine.phase(),machine.remaining());
        Wire.send(player, action, new Wire.State(view, admin, token, message, info));
    }
    private static EngraverBlockEntity nearby(ServerPlayer p,BlockPos pos) {
        if (!p.isAlive() || p.isSpectator() || !p.isWithinBlockInteractionRange(pos,.5)
                || !p.level().hasChunkAt(pos) || !p.mayInteract(p.level(),pos)) return null;
        var state=p.level().getBlockState(pos);
        if (!state.is(CloudVinyl.PRESS)) return null;
        var existing=p.level().getBlockEntity(pos);
        // Before the machine had an inventory it was a plain block. Some
        // migrated chunks may contain the old block without a BE tag.
        if (existing==null) {
            existing=CloudVinyl.PRESS.newBlockEntity(pos,state);
            p.level().setBlockEntity(existing);
            existing.setChanged();
        }
        return existing instanceof EngraverBlockEntity machine && !machine.isRemoved()?machine:null;
    }
    public static void openBench(ServerPlayer player,BlockPos pos) {
        var machine=nearby(player,pos);
        if (machine==null) return;
        var bench=new Bench(new WeakReference<>(machine),++sequence);
        BENCHES.put(player.getUUID(),bench);
        state(player,"bench",bench.token(),"");
    }
    static void machineChanged(EngraverBlockEntity machine) {
        if (!(machine.getLevel() instanceof ServerLevel level)) return;
        for (var pair:BENCHES.entrySet()) {
            var old=pair.getValue();
            if (old.machine().get()!=machine) continue;
            var player=level.getServer().getPlayerList().getPlayer(pair.getKey());
            if (player==null || player.level()!=level || !player.isWithinBlockInteractionRange(machine.getBlockPos(),.5)) continue;
            // Rotate the token on every change. A pending request made against
            // an older binding cannot overwrite the next player's choice.
            var next=new Bench(old.machine(),++sequence);
            pair.setValue(next);
            state(player,"machine",next.token(),"");
        }
    }
    private static void engravingAllowed(long song) {
        ensure(Catalog.current().engraving,"服务器已暂停玩家刻录");
        if (AudioRef.reserved(song)) {
            var t=Catalog.current().custom.get(song);
            ensure(t!=null,"此曲已移出自定义音乐列表，请重新绑定");
            ensure(t.audio().direct()?Catalog.current().allowDirectEngraving:Catalog.current().allowFileEngraving,
                "服务器未开启"+t.sourceLabel()+"刻录");
        }
        ensure(Catalog.current().accepts(song),"服务器未允许刻录此曲目");
    }
    public static void useBench(ServerPlayer player,BlockPos pos,InteractionHand hand) {
        var machine=nearby(player,pos);
        if (machine==null) return;
        switch (machine.phase()) {
            case EMPTY -> { reply(player,"潜行右键打开刻录机，先绑定歌曲"); return; }
            case WORKING -> { reply(player,"刻录中 · 还需 "+((machine.remaining()+19)/20)+" 秒"); return; }
            case READY -> {
                if (!machine.eject()) reply(player,"唱片暂时无法弹出，请重试");
                return;
            }
            case BOUND -> { }
        }
        if (machine.checking) { reply(player,"正在确认歌曲授权");return; }
        var use=player.getItemInHand(hand).getItem()==CloudVinyl.BLANK?hand:InteractionHand.OFF_HAND;
        var stack=player.getItemInHand(use);
        var song=machine.bound();
        if (stack.getItem()!=CloudVinyl.BLANK || stack.isEmpty()) {
            reply(player,"已绑定「"+song.title()+"」· 手持空白唱片右键刻录");
            return;
        }
        if (Receiver.channel(stack)!=null) { reply(player,"这是调谐接收盘，请换用未调谐的空白唱片");return; }
        try { engravingAllowed(song.id()); }
        catch (IllegalArgumentException ex) { reply(player,ex.getMessage());return; }
        var server=player.level().getServer();
        machine.checking=true;
        long revision=machine.revision();
        // Only the server touches the hand, after a successful (usually cached)
        // permission lookup. No material is reserved by an outstanding HTTP call.
        full(song.id()).whenComplete((track,error)->server.execute(()->{
            machine.checking=false;
            if (!online(player)) return;
            if (error!=null) { reply(player,Music.error(error));return; }
            try {
                ensure(nearby(player,pos)==machine && machine.revision()==revision,"请靠近原刻录机重试");
                engravingAllowed(track.id());
                ensure(player.getItemInHand(use)==stack && !stack.isEmpty() && stack.getItem()==CloudVinyl.BLANK,
                    "请保持手持空白唱片");
                ensure(machine.start(stack),"刻录机状态已变化，请稍后重试");
                player.getInventory().setChanged();
                reply(player,"开始刻录「"+song.title()+"」· "+machine.remaining()/20+" 秒后右键取碟");
            } catch (IllegalArgumentException ex) { reply(player,ex.getMessage()); }
        }));
    }
    public static void register() {
        ServerPlayConnectionEvents.JOIN.register((connection, sender, server) -> state(connection.getPlayer(), "sync", 0, ""));
        ServerPlayConnectionEvents.DISCONNECT.register((connection, server) -> {
            var id = connection.getPlayer().getUUID();
            BENCHES.remove(id);
            TuningPanel.disconnect(id);
            LAST.remove(id);
            ADMINS.remove(id);
            SENT.remove(id);
            PENDING.remove(id);
        });
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getTickCount()%20!=0) return;
            TuningPanel.refresh(server,null,false);
            for (var player:server.getPlayerList().getPlayers()) {
                if (!Objects.equals(ADMINS.get(player.getUUID()),operator(player))) state(player,"sync",0,"");
            }
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, access, env) ->
            dispatcher.register(Commands.literal("cloudvinyl").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .executes(ctx -> {
                    state(ctx.getSource().getPlayerOrException(), "admin", 0, "");
                    return 1;
                })
                .then(Commands.literal("network").executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> Component.literal(Jukeboxes.networkStatus()+"\n"+
                        dev.limao.cloudvinyl.compat.ZstdNetLink.serverStatus()),false);
                    return 1;
                }))
                .then(Commands.literal("reload").executes(ctx -> {
                    if (!Catalog.load()) {
                        ctx.getSource().sendFailure(Component.literal("配置读取失败，已保留上次有效配置"));
                        return 0;
                    }
                    sync(ctx.getSource().getServer(),false);
                    ctx.getSource().sendSuccess(() -> Component.literal("云胶配置已更新"), false);
                    return 1;
                }))
                .then(Commands.literal("give").then(Commands.argument("player", EntityArgument.player())
                    .then(Commands.argument("id", LongArgumentType.longArg(1)).executes(ctx -> {
                        var source = ctx.getSource();
                        var target = EntityArgument.getPlayer(ctx, "player");
                        var server = source.getServer();
                        var who = source.getPlayer();
                        long id = LongArgumentType.getLong(ctx, "id");
                        full(id).whenComplete((track, failure) -> server.execute(() -> {
                            if (who != null && (!online(who) || !operator(who))) return;
                            if (failure != null || !online(target)) {
                                source.sendFailure(Component.literal(failure == null ? "玩家已离线" : Music.error(failure)));
                                return;
                            }
                            grant(target, track);
                            source.sendSuccess(() -> Component.literal("已发放典藏唱片 · " + track.title()), true);
                        }));
                        return 1;
                    }))))));
    }
    public static void clear() { TuningPanel.clear(); BENCHES.clear(); PENDING.clear(); LAST.clear(); ADMINS.clear(); SENT.clear(); }
    static boolean online(ServerPlayer player) {
        return !player.hasDisconnected() && player.level().getServer().getPlayerList().getPlayer(player.getUUID()) == player;
    }
    private static boolean compact(ServerPlayer player) {
        return net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.canSend(player,Wire.Mix.TYPE)
            || net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.canSend(player,Wire.LegacyMix.TYPE);
    }
    private static void sync(MinecraftServer server, boolean privateChange) {
        if (!privateChange) TuningPanel.refresh(server,null,true);
        // Serialize each view at most once, even on a busy dedicated server.
        var packets = new HashMap<Boolean,Wire.Reply>();
        for (var p : server.getPlayerList().getPlayers()) {
            boolean admin=operator(p);
            boolean sameRole=Objects.equals(ADMINS.put(p.getUUID(),admin),admin);
            var prev=SENT.put(p.getUUID(),Catalog.current().revision);
            if (!admin && privateChange && sameRole && Objects.equals(prev,Catalog.current().revision-1) && compact(p)) {
                Wire.send(p,"revision",Catalog.current().revision);
                continue;
            }
            Wire.send(p,packets.computeIfAbsent(admin,privileged -> new Wire.Reply("sync",Catalog.JSON.toJson(
                new Wire.State(privileged ? Catalog.current() : Catalog.current().publicView(),privileged,0,"")))));
            if (p.containerMenu instanceof AbstractCraftingMenu menu) menu.slotsChanged(p.getInventory());
        }
    }
    private static void grant(ServerPlayer p, Track track) {
        p.getInventory().placeItemBackInInventory(new Disc(track, true).stack());
    }
    private static java.util.concurrent.CompletableFuture<Track> full(long id) {
        if (AudioRef.reserved(id)) {
            var track=Catalog.current().findCustom(id);
            if (track==null) return CompletableFuture.failedFuture(new IllegalArgumentException("本服没有这首自定义音乐"));
            return AudioStore.available(track);
        }
        return Music.lookup(id).thenApply(result -> {
            if (result.track().id() != id || result.access() != Music.Access.FULL)
                throw new IllegalArgumentException("仅能制作获完整播放授权的曲目");
            return result.track();
        });
    }
    private static void ensure(boolean valid, String message) {
        if (!valid) throw new IllegalArgumentException(message);
    }
    private static void reply(ServerPlayer p, String message) {
        Wire.send(p, "message", message);
    }
    static void edit(ServerPlayer p, long revision, Consumer<Catalog> change) {
        edit(p,revision,change,()->{});
    }
    static void edit(ServerPlayer p,long revision,Consumer<Catalog> change,Runnable saved) {
        ensure(operator(p), "需要 OP 等级 2");
        var previous=Catalog.current();
        Catalog.change(revision, change);
        saved.run();
        var next=Catalog.current();
        boolean samePublic=previous.engraving==next.engraving && previous.collectorJukebox==next.collectorJukebox
            && previous.allowStandardBinder==next.allowStandardBinder && previous.allowStandardTuner==next.allowStandardTuner
            && previous.allowBlankTuner==next.allowBlankTuner
            && previous.allowStandardUnsealer==next.allowStandardUnsealer && previous.allowDirectEngraving==next.allowDirectEngraving
            && previous.allowFileEngraving==next.allowFileEngraving
            && previous.spotlights==next.spotlights && previous.dancing==next.dancing
            && previous.spinDancers==next.spinDancers && previous.playerMotion==next.playerMotion
            && previous.spotlightRange==next.spotlightRange && previous.spotlightBrightness==next.spotlightBrightness
            && previous.collectorReverb==next.collectorReverb && previous.collection.equals(next.collection)
            && previous.custom.equals(next.custom) && previous.sameRecipes(next);
        sync(p.level().getServer(),samePublic);
        reply(p, "配置已保存");
    }

    /** Client passes an ID, never a trusted song, inventory stack or playback URL. */
    public static void handle(ServerPlayer p, Wire.Request r) {
        UUID uuid = p.getUUID();
        var server = p.level().getServer();
        if (r.action().equals("tune") || r.action().equals("closeTuner")) {
            TuningPanel.handle(p,r);
            return;
        }
        if (r.action().equals("closeBench")) {
            var active=BENCHES.get(uuid);
            if (active!=null && active.token()==r.revision()) BENCHES.remove(uuid);
            return;
        }
        int now = server.getTickCount();
        if (now - LAST.getOrDefault(uuid,-100) < 2) { reply(p,"操作过快，请重试"); return; }
        LAST.put(uuid, now);
        try {
            boolean bind = r.action().equals("bind");
            if (!bind && !r.action().equals("unbind")) ensure(operator(p), "需要 OP 等级 2");
            switch (r.action()) {
                case "open" -> state(p, "admin", 0, "");
                case "unbind" -> {
                    var machine=ready(p,r);
                    ensure(machine.bound()!=null && machine.bind(null),"歌曲绑定已变化");
                    reply(p,"已清除绑定");
                }
                case "bind", "give", "collect", "natural" -> {
                    ensure(r.id() > 0, "歌曲 ID 无效");
                    if (bind) ready(p,r);
                    ensure(PENDING.putIfAbsent(uuid, p) == null, "正在处理前一首歌");
                    full(r.id()).whenComplete((track, failure) -> server.execute(() -> {
                        if (!PENDING.remove(uuid, p) || !online(p)) return;
                        if (failure != null) { reply(p, Music.error(failure)); return; }
                        try {
                            if (!bind) ensure(operator(p), "权限已变更");
                            switch (r.action()) {
                                case "bind" -> {
                                    ensure(Catalog.current().accepts(track),"歌曲或刻录权限已变化，请重试");
                                    ensure(ready(p,r).bind(track),"刻录机正在使用");
                                    reply(p,"已绑定「"+track.title()+"」· 手持空白唱片右键刻录");
                                }
                                case "give" -> { grant(p, track); reply(p, "已领取典藏唱片 · " + track.title()); }
                                case "collect" -> edit(p,r.revision(),c -> c.collection.put(track.id(), track));
                                case "natural" -> edit(p,r.revision(),c -> c.natural.put(track.id(), track));
                            }
                        } catch (IllegalArgumentException ex) { state(p, "sync", 0, ex.getMessage()); }
                    }));
                }
                case "removeCustom", "remove", "unlist", "recipe", "blankRecipe", "engraverRecipe", "binderRecipe", "channelRecipe", "unsealerRecipe", "allowStandardUnsealer", "allowDirectEngraving", "allowFileEngraving", "spotlightRecipe", "spotlights", "dancing", "spotlightBrightness", "spotlightRange", "toggleRecipe",
                     "spinDancers", "playerMotion", "crafting", "engraving", "allowStandardBinder", "allowStandardTuner", "allowBlankTuner",
                     "collectorJukebox", "collectorReverb", "allowOnly", "allow", "deny", "chances" ->
                    edit(p, r.revision(), c -> update(c, r));
                default -> reply(p,"未知操作");
            }
        } catch (IllegalArgumentException ex) {
            if (operator(p)) state(p, "sync", 0, ex.getMessage());
            else reply(p, ex.getMessage());
        }
    }
    static void update(Catalog c, Wire.Request r) {
        switch (r.action()) {
            case "crafting" -> {
                if (r.id()==BaseRecipe.ALL.size()) {
                    boolean enable=!BaseRecipe.ALL.stream().allMatch(b->b.enabled(c));
                    for (var base:BaseRecipe.ALL) base.enable(c,enable);
                    c.crafting=enable;
                } else {
                    // Old four-recipe panels must never enable newer items.
                    if (r.id()==4) {
                        var original=BaseRecipe.ALL.subList(0,4);
                        boolean enable=!original.stream().allMatch(b->b.enabled(c));
                        for (var base:original) base.enable(c,enable);
                        return;
                    }
                    // Older management clients only know blank discs and engravers.
                    c.crafting=!c.crafting;
                    c.blankCrafting=c.engraverCrafting=null;
                }
            }
            case "toggleRecipe" -> {
                var target=BaseRecipe.of(r.id());
                target.enable(c,!target.enabled(c));
            }
            case "binderRecipe" -> c.binderRecipe=parseGrid(r.value());
            case "unsealerRecipe" -> c.unsealerRecipe=parseGrid(r.value());
            case "allowStandardUnsealer" -> c.allowStandardUnsealer=!c.allowStandardUnsealer;
            case "allowFileEngraving" -> c.allowFileEngraving=!c.allowFileEngraving;
            case "allowDirectEngraving" -> c.allowDirectEngraving=!c.allowDirectEngraving;
            case "spotlightRecipe" -> c.spotlightRecipe=parseGrid(r.value());
            case "spotlights" -> c.spotlights=!c.spotlights;
            case "dancing" -> c.dancing=!c.dancing;
            case "spinDancers" -> c.spinDancers=!c.spinDancers;
            case "playerMotion" -> c.playerMotion=!c.playerMotion;
            case "spotlightBrightness" -> {
                try { c.spotlightBrightness=Integer.parseInt(r.value().trim()); }
                catch (NumberFormatException ex) { throw new IllegalArgumentException("请输入 0–15 的整数亮度"); }
            }
            case "spotlightRange" -> {
                try { c.spotlightRange=Integer.parseInt(r.value().trim()); }
                catch (NumberFormatException ex) { throw new IllegalArgumentException("请输入 1–128 格的整数半径"); }
            }
            case "channelRecipe" -> c.channelRecipe=parseGrid(r.value());
            case "blankRecipe" -> c.blankRecipe = parseGrid(r.value());
            case "engraverRecipe" -> c.engraverRecipe = parseGrid(r.value());
            case "engraving" -> c.engraving = !c.engraving;
            case "allowStandardBinder" -> c.allowStandardBinder = !c.allowStandardBinder;
            case "allowStandardTuner" -> c.allowStandardTuner = !c.allowStandardTuner;
            case "allowBlankTuner" -> c.allowBlankTuner = !c.allowBlankTuner;
            case "collectorJukebox" -> c.collectorJukebox = !c.collectorJukebox;
            case "collectorReverb" -> c.collectorReverb = !c.collectorReverb;
            case "allowOnly" -> c.allowListOnly = !c.allowListOnly;
            case "allow", "deny" -> {
                ensure(r.id() > 0, "歌曲 ID 无效");
                var list = r.action().equals("allow") ? c.allow : c.deny;
                if (!list.remove(r.id())) {
                    c.allow.remove(r.id()); c.deny.remove(r.id());
                    list.add(r.id());
                }
            }
            case "removeCustom" -> ensure(c.custom.remove(r.id())!=null,"曲目已移出自定义音乐");
            case "remove" -> { c.collection.remove(r.id()); c.recipes.remove(r.id()); }
            case "unlist" -> c.natural.remove(r.id());
            case "recipe" -> {
                if (r.value().isEmpty()) c.recipes.remove(r.id());
                else c.recipes.put(r.id(), parseGrid(r.value()));
            }
            case "chances" -> {
                try {
                    String[] parts = r.value().split(",", -1);
                    ensure(parts.length == 7, "请填写全部参数");
                    for (int i = 0; i < 5; i++) c.chances[i] = Double.parseDouble(parts[i]);
                    c.emeralds = Integer.parseInt(parts[5]);
                    c.stock = Integer.parseInt(parts[6]);
                } catch (NumberFormatException e) { throw new IllegalArgumentException("请输入数字，价格和库存为整数"); }
            }
        }
    }
    private static List<String> parseGrid(String value) {
        String[] cells = value.split(",", 10);
        ensure(cells.length == 9, "配方需要九个格子");
        return List.of(cells);
    }
    private static EngraverBlockEntity ready(ServerPlayer p,Wire.Request r) {
        var bench=BENCHES.get(p.getUUID());
        var machine=bench==null?null:bench.machine().get();
        ensure(machine!=null && machine.getLevel()==p.level() && nearby(p,machine.getBlockPos())==machine,
            "请靠近刻录机并重新打开面板");
        ensure(bench.token()==r.revision(),"刻录机状态已变化，请确认后重试");
        ensure(machine.canChange(),"请等待刻录完成并取走唱片");
        if (r.action().equals("bind")) engravingAllowed(r.id());
        return machine;
    }
}
