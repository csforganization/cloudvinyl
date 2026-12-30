package dev.limao.cloudvinyl.test;

import com.mojang.blaze3d.platform.InputConstants;
import dev.limao.cloudvinyl.*;
import dev.limao.cloudvinyl.client.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.*;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.*;
import net.minecraft.core.*;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.phys.*;
import org.lwjgl.glfw.GLFW;
import java.util.*;
import static dev.limao.cloudvinyl.test.Fixture.*;

public final class Probe implements ClientModInitializer {
    private static long otherWindow;
    private String before="";
    private static AutoCloseable proxy;

    /** Only the QA client creates an isolated loopback proxy. Production only observes. */
    private static void join(Minecraft mc,int port,boolean compressed) throws Exception {
        check(mc.getConnection()==null && mc.level==null && port>1024 && port!=25566,"isolated test connection");
        if (proxy!=null) {proxy.close();proxy=null;}
        if (compressed) {
            var local=Class.forName("cn.tohsaka.factory.zstdnet.proxy.LocalZstdNet");
            var mode=Class.forName(local.getName()+"$Mode");
            local.getMethod("configureClientCache",boolean.class,boolean.class,long.class).invoke(null,true,false,0L);
            proxy=(AutoCloseable)local.getMethod("start",String.class,int.class,int.class,mode)
                .invoke(null,"127.0.0.1",port,3,mode.getField("ZSTD").get(null));
            port=(int)proxy.getClass().getMethod("localPort").invoke(proxy);
        }
        var address=new net.minecraft.client.multiplayer.resolver.ServerAddress("127.0.0.1",port);
        var server=new net.minecraft.client.multiplayer.ServerData("Loopback","127.0.0.1:"+port,
            net.minecraft.client.multiplayer.ServerData.Type.OTHER);
        net.minecraft.client.gui.screens.ConnectScreen.startConnecting(mc.gui.screen(),mc,address,server,false,null);
    }
    private static void network(Screen screen) throws Exception {
        var packets=CloudClient.class.getDeclaredField("mixPackets");
        var events=CloudClient.class.getDeclaredField("mixEvents");
        packets.setAccessible(true); events.setAccessible(true);
        String metrics="";
        if (proxy!=null) {
            var stats=proxy.getClass().getMethod("statsSnapshot").invoke(proxy);
            for (var key:List.of("mode","rawUpBytes","rawDownBytes","wireUpBytes","wireDownBytes"))
                metrics+=" "+key+"="+stats.getClass().getMethod(key).invoke(stats);
        }
        log("network route="+read(screen,"route")+" packets="+packets.getLong(null)+" events="+events.getLong(null)+metrics);
    }
    @Override public void onInitializeClient() {
        if (STAGE.isEmpty()) return;
        if (STAGE.equals("duo")) {
            try {
                clientAudio=dev.limao.cloudvinyl.music.LoopbackAudio.start(dev.limao.cloudvinyl.music.Music.source);
            } catch (java.io.IOException ex) { throw new IllegalStateException(ex); }
        }
        if (STAGE.equals("duo")) ClientTickEvents.START_CLIENT_TICK.register(AudioProbe::roomTick);
        ClientTickEvents.END_CLIENT_TICK.register(mc->{
            var screen=mc.gui.screen();
            String now=(screen==null?"none":screen.getClass().getSimpleName())+" world="+(mc.level!=null)+" loaded="+mc.isGameLoadFinished();
            if(!now.equals(before)){log("screen "+now);before=now;}
            if(mc.isGameLoadFinished()) dispatch(line->handle(mc,line));
        });
    }
    private static Screen menu(Screen parent) {
        if(FabricLoader.getInstance().isModLoaded("modmenu")) {
            var screen=com.terraformersmc.modmenu.ModMenu.getConfigScreen(CloudVinyl.MOD,parent);
            check(screen instanceof SettingsScreen,"Mod Menu entry point");
            return screen;
        }
        return new SettingsScreen(parent);
    }
    private static void move(Minecraft mc,double x,double y) throws Exception {
        // Windows on the same virtual display may not receive native cursor events.
        var event=MouseHandler.class.getDeclaredMethod("onMove",long.class,double.class,double.class);
        event.setAccessible(true);
        event.invoke(mc.mouseHandler,mc.getWindow().handle(),x,y);
        log("pointer "+mc.mouseHandler.xpos()+","+mc.mouseHandler.ypos());
    }
    private static Object read(Object target,String field) throws ReflectiveOperationException {
        for (Class<?> type=target.getClass(); type!=null; type=type.getSuperclass()) {
            try {
                var f=type.getDeclaredField(field);f.setAccessible(true);return f.get(target);
            } catch(NoSuchFieldException ignored) {}
        }
        throw new NoSuchFieldException(field);
    }
    // Read actual 26.2 HUD activity independently from the mod's caption logic.
    private static void captions(Minecraft mc) throws ReflectiveOperationException {
        Object overlay=read(mc.gui.hud,"subtitleOverlay");
        var all=(List<?>)read(overlay,"subtitles");
        var visible=(List<?>)read(overlay,"audibleSubtitles");
        var listener=mc.getSoundManager().getListenerTransform();
        int ours=0,shown=0,other=0;
        for (Object row:all) {
            var value=(net.minecraft.network.chat.Component)read(row,"text");
            if (!(value.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents t)
                    || !t.getKey().startsWith("subtitles.cloudvinyl.")) {
                if (visible.contains(row)) {other++;log("vanilla="+value.getString());}
                continue;
            }
            ours++;
            if (!visible.contains(row)) continue;
            shown++;
            var closest=row.getClass().getDeclaredMethod("getClosest",Vec3.class);
            closest.setAccessible(true);
            Object hit=closest.invoke(row,listener.position());
            Vec3 at=(Vec3)read(hit,"location");
            var vector=at.subtract(listener.position()).normalize();
            double side=listener.right().dot(vector);
            String arrow=listener.forward().dot(vector)>.5 || side==0?"-":side<0?"<":">";
            log("caption="+value.getString()+" instances="+((List<?>)read(row,"playedAt")).size()
                +" range="+read(row,"range")+" closest="+at.x+" arrow="+arrow
                +" width="+mc.font.width(value)+" age="+(net.minecraft.util.Util.getMillis()-(long)read(hit,"time")));
        }
        log("captions enabled="+mc.options.showSubtitles().get()+" listening="+read(overlay,"isListening")
            +" rows="+ours+" visible="+shown+" other="+other+" lifetime="+mc.options.notificationDisplayTime().get());
    }
    /** Inspect the displayed hit rectangles, then send actual pointer input to the screen. */
    private static void target(Screen screen,String[] args) throws Exception {
        List<?> hits=(List<?>)read(screen,"hits");
        List<String> keys=new ArrayList<>();
        for (Object hit:hits) {
            String key=(String)read(hit,"key");keys.add(key);
            if (args.length<=1 || !key.equals(args[1])) continue;
            int w=(int)read(hit,"w"),h=(int)read(hit,"h");
            int x=(int)read(hit,"x")+w/2, y=(int)read(hit,"y")+h/2;
            var info=new MouseButtonInfo(args[0].equals("righttap")?1:0,
                args[0].equals("shifttap")?GLFW.GLFW_MOD_SHIFT:0);
            var start=new MouseButtonEvent(x,y,info);
            boolean dbl=args[0].equals("twice");
            check(screen.mouseClicked(start,dbl),"pointer "+key+" at "+x+","+y);
            if (args.length>2) {
                boolean vertical=key.equals("bar.scroll");
                float f=Float.parseFloat(args[2]);
                var end=new MouseButtonEvent(vertical?x:x-w/2+(int)((w-1)*f),vertical?y-h/2+(int)((h-1)*f):y,info);
                check(screen.mouseDragged(end,end.x()-x,end.y()-y) && screen.mouseReleased(end),"scrub "+key+" to "+f);
            } else screen.mouseReleased(start);
            return;
        }
        if (args.length==1) log("buttons="+keys);
        else throw new AssertionError("No hit for "+args[1]+" in "+keys);
    }
    private static void paint(Screen screen,String[] args) throws Exception {
        int cell=(int)read(screen,"cell");
        int gx=(int)read(screen,"gx"),gy=(int)read(screen,"gy");
        var info=new MouseButtonInfo(args[0].equals("pickgrid")?2:args[0].equals("erase")?1:0,0);
        MouseButtonEvent last=null;
        for (int i=1;i<args.length;i++) {
            int slot=Integer.parseInt(args[i]);
            var point=new MouseButtonEvent(gx+cell*(slot%3)+cell/2,gy+cell*(slot/3)+cell/2,info);
            if (last==null) check(screen.mouseClicked(point,false),"paint begins");
            else check(screen.mouseDragged(point,point.x()-last.x(),point.y()-last.y()),"paint motion");
            last=point;
        }
        boolean released=screen.mouseReleased(last);
        if (!args[0].equals("pickgrid")) check(released,"paint ends");
    }
    private static void handle(Minecraft mc,String line) throws Exception {
        var screen=mc.gui.screen();
        var args=line.split(" ");
        switch(args[0]) {
            case "tap","twice","buttons","scrub","righttap","shifttap" -> target(screen,args);
            case "acoustics" -> {
                var settings=read(Preferences.data,"acoustics");
                log("acoustics auto="+read(settings,"automatic")+" quality="+read(settings,"quality")
                    +" values="+Arrays.toString((int[])read(settings,"values"))
                    +" key="+(screen!=null && screen.getClass().getName().startsWith("dev.limao.cloudvinyl.client.")
                        ?read(screen,"keyboard"):""));
            }
            case "settingsBounds" -> {
                var bounds=new LinkedHashMap<String,int[]>();
                for (Object hit:(List<?>)read(screen,"hits")) {
                    String key=(String)read(hit,"key");
                    if (key.isEmpty()) continue;
                    if (bounds.put(key,new int[]{(int)read(hit,"x"),(int)read(hit,"y"),
                        (int)read(hit,"w"),(int)read(hit,"h")})!=null) throw new AssertionError(key);
                }
                log("bounds="+new com.google.gson.Gson().toJson(bounds));
            }
            case "local" -> {
                var field=CloudClient.class.getDeclaredField("library");
                field.setAccessible(true);
                var lib=field.get(null);
                Object likes=lib==null?List.of():((Map<?,?>)read(lib,"favorites")).keySet();
                Object recent=lib==null?List.of():((Map<?,?>)read(lib,"history")).keySet();
                var preview=Listening.class.getDeclaredField("preview");
                preview.setAccessible(true);
                Object p=preview.get(null);
                long playing=p==null?0:((dev.limao.cloudvinyl.music.Track)read(p,"track")).id();
                log("local likes="+likes+" recent="+recent+" playing="+playing+
                    " recording="+Preferences.data.recordHistory+" profile="+mc.getUser().getProfileId());
            }
            case "launcher","launchadmin","hoverlaunch" -> {
                var entries=net.fabricmc.fabric.api.client.screen.v1.Screens.getWidgets(screen).stream()
                    .filter(w->w.getClass().getName().equals("dev.limao.cloudvinyl.client.InventoryLauncher")).toList();
                check(entries.size()==1,"one inventory launcher");
                var widget=entries.getFirst();
                int x=widget.getX()+10,y=widget.getY()+10;
                var view=(net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?>)screen;
                int left=(Integer)read(screen,"leftPos"),top=(Integer)read(screen,"topPos");
                check(view.getMenu().slots.stream().filter(slot->slot.isActive()).noneMatch(slot->
                    Math.abs(x-(left+slot.x+8))<18 && Math.abs(y-(top+slot.y+8))<18),"launcher clear of active slots");
                log("launcher visible="+widget.visible+" active="+widget.active+" x="+x+" y="+y+
                    " left="+left+" top="+top+" carried="+!view.getMenu().getCarried().isEmpty());
                if (args[0].equals("hoverlaunch")) {
                    double scale=mc.getWindow().getGuiScale();
                    move(mc,x*scale,y*scale);
                } else if (args[0].equals("launchadmin")) {
                    check(widget.visible && widget.active,"visible OP entry");
                    var event=new MouseButtonEvent(x,y,new MouseButtonInfo(0,0));
                    check(screen.mouseClicked(event,false),"inventory launch via real press");
                    screen.mouseReleased(event);
                }
            }
            case "book" -> {
                var view=(net.minecraft.client.gui.screens.inventory.InventoryScreen)screen;
                var book=net.fabricmc.fabric.api.client.screen.v1.Screens.getWidgets(view).stream()
                    .filter(b->b.getClass().getSimpleName().contains("ImageButton")).findFirst().orElseThrow();
                var event=new MouseButtonEvent(book.getX()+10,book.getY()+9,new MouseButtonInfo(0,0));
                check(view.mouseClicked(event,false),"recipe book via button");
                view.mouseReleased(event);
            }
            case "pickslot" -> {
                var view=(net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?>)screen;
                var slot=view.getMenu().slots.get(Integer.parseInt(args[1]));
                int left=(Integer)read(screen,"leftPos"),top=(Integer)read(screen,"topPos");
                var event=new MouseButtonEvent(left+slot.x+8,top+slot.y+8,new MouseButtonInfo(0,0));
                check(view.mouseClicked(event,false),"pick slot");
                view.mouseReleased(event);
            }
            case "paint","erase","pickgrid" -> paint(screen,args);
            case "grid" -> log("grid="+String.join(",",(String[])read(screen,"grid")));
            case "details" -> AudioProbe.details();
            case "heads" -> AudioProbe.heads(mc);
            case "pathKey" -> {
                var m=KeyboardHandler.class.getDeclaredMethod("keyPress",long.class,int.class,KeyEvent.class);
                m.setAccessible(true);
                int f=GLFW.GLFW_KEY_F3,e=GLFW.GLFW_KEY_8;
                var steps=new int[][]{{f,1},{e,1},{e,2},{e,2},{e,2},{e,0},{f,0}};
                for (int[] step:steps) m.invoke(mc.keyboardHandler,mc.getWindow().handle(),step[1],new KeyEvent(step[0],0,0));
            }
            case "pathView" -> {
                var f=Listening.class.getDeclaredField("scene");f.setAccessible(true);
                var gizmos=mc.getPerTickGizmos();
                log("debug="+read(f.get(null),"debug")+" slot="+mc.player.getInventory().getSelectedSlot()+
                    " lines="+gizmos.stream().filter(g->g.gizmo() instanceof net.minecraft.gizmos.LineGizmo).count()+
                    " labels="+gizmos.stream().filter(g->g.gizmo() instanceof net.minecraft.gizmos.TextGizmo).count()+
                    " overlay="+mc.getDebugOverlay().showDebugScreen());
            }
            case "irisToggle" -> {
                var iris=Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                var api=iris.getMethod("getInstance").invoke(null);
                var config=iris.getMethod("getConfig").invoke(api);
                var configApi=Class.forName("net.irisshaders.iris.api.v0.IrisApiConfig");
                configApi.getMethod("setShadersEnabledAndApply",boolean.class).invoke(config,Boolean.parseBoolean(args[1]));
            }
            case "stagePack" -> {
                var packs=mc.getResourcePackRepository();
                packs.reload();
                String id="file/StageError";
                boolean enable=args[1].equals("bad");
                if (enable) packs.addPack(id);else packs.removePack(id);
                check(packs.getSelectedIds().contains(id)==enable,"isolated shader test pack "+enable);
                mc.reloadResourcePacks().whenComplete((v,error)->log("stageReload="+enable+" ok="+(error==null)));
            }
            case "stageModel" -> {
                var cap=Class.forName("org.openysm.showcase.capability.PlayerCapability");
                var type=Class.forName("org.openysm.showcase.client.ClientModelManager");
                var player=(Optional<?>)cap.getMethod("get",net.minecraft.world.entity.player.Player.class).invoke(null,mc.player);
                String id=player.isEmpty()?"none":(String)cap.getMethod("getModelId").invoke(player.get());
                var ready=id!=null && type.getMethod("peekLoadedModel",String.class).invoke(null,id)!=null;
                log("avatar="+String.valueOf(id).replace((char)0,'@')+" ready="+ready);
            }
            case "stageTransparency" -> {
                if (args.length>1) mc.options.improvedTransparency().set(Boolean.parseBoolean(args[1]));
                log("improved="+mc.options.improvedTransparency().get()+" active="+mc.gameRenderer.gameRenderState().useShaderTransparency());
            }
            case "anchorWalk" -> {
                if (args.length>1) {
                    String move=args[1];
                    mc.options.keyLeft.setDown(move.equals("left"));
                    mc.options.keyRight.setDown(move.equals("right"));
                    mc.options.keyUp.setDown(move.equals("forward") || move.equals("sprint"));
                    mc.options.keySprint.setDown(move.equals("sprint"));
                    mc.options.keyDown.setDown(move.equals("back"));
                }
                if (args.length>2) mc.options.bobView().set(Boolean.parseBoolean(args[2]));
                if (args.length>3) Preferences.data.danceCamera=Boolean.parseBoolean(args[3]);
                log("bob="+mc.options.bobView().get()+" camera="+Preferences.data.danceCamera+
                    " x="+mc.player.getX()+" y="+mc.player.getY()+" z="+mc.player.getZ()+
                    " sprint="+mc.player.isSprinting());
            }
            case "freezeLights" -> StageBenchmark.clock(mc,Double.parseDouble(args[1]));
            case "measureLights" -> log("stageCPU "+StageBenchmark.run(mc,args[1]));
            case "lightsView" -> {
                if (args.length>1) {
                    Preferences.data.stageLights=Boolean.parseBoolean(args[1]);
                    Preferences.data.calmLights=Boolean.parseBoolean(args[2]);
                    Preferences.data.danceCamera=false;
                    if (args.length>3) Preferences.data.beamShader=Boolean.parseBoolean(args[3]);
                }
                var renderer=Class.forName("dev.limao.cloudvinyl.client.SpotlightRenderer");
                var field=renderer.getDeclaredField("cache");field.setAccessible(true);
                var cache=(java.util.Map<?,?>)field.get(null);
                var time=renderer.getDeclaredField("now");time.setAccessible(true);
                long now=time.getLong(null),age=0;
                double depth=0;
                int visible=0,faces=0,patches=0;
                for (var value:cache.values()) {
                    var cone=read(value,"cone");
                    if (cone==null) continue;
                    visible++;
                    var mesh=read(cone,"footprint");
                    if (mesh!=null) patches+=(int)read(mesh,"size")/24;
                    age=Math.max(age,now-(long)read(value,"at"));
                    depth=((float[])read(cone,"depth"))[0];
                    for(int hit:(int[])read(cone,"faces")) if (hit!=0) faces++;
                }
                var shader=Class.forName("dev.limao.cloudvinyl.client.BeamShader");
                var status=shader.getDeclaredMethod("status");status.setAccessible(true);
                log("lights="+cache.size()+" visible="+visible+" age="+age+" faces="+faces+" depth="+depth+
                    " tiles="+patches+" fps="+mc.getFps()+" frameNs="+mc.getFrameTimeNs()+" position="+mc.player.position()+" "+status.invoke(null));
            }
            case "dance" -> {
                var type=DanceStage.class;
                var shows=type.getDeclaredField("active");shows.setAccessible(true);
                var groups=(List<?>)shows.get(null);
                int lamps=0,driven=0;
                for (var show:groups) {
                    lamps+=((List<?>)read(show,"lamps")).size();
                    if (Boolean.TRUE.equals(read(show,"analyzed"))) driven++;
                }
                var dy=type.getDeclaredField("cameraOffset");dy.setAccessible(true);
                var pose=DanceStage.pose(mc.player);
                int actors=0;
                DanceStage.Move mob=null;
                for (var e:mc.level.entitiesForRendering()) {
                    var move=DanceStage.pose(e);
                    if (move!=null) actors++;
                    if (e instanceof net.minecraft.world.entity.animal.sheep.Sheep) mob=move;
                }
                log("groups="+groups.size()+" lamps="+lamps+" audio="+driven+" actors="+actors+" camera="+dy.get(null)+" pose="+pose+
                    " ground="+mc.player.onGround()+" pulse="+(groups.isEmpty()?"none":read(groups.getFirst(),"pulse"))+
                    " position="+(groups.isEmpty()?-1:read(groups.getFirst(),"position"))+
                    " mobYaw="+(mob==null?0:mob.yaw())+" playerYaw="+(pose==null?0:pose.yaw())+
                    " mobHeight="+(mob==null?1:mob.height())+" stageMotion="+Preferences.data.danceMotion+
                    " spin="+Preferences.data.danceMotion.spins(CloudClient.catalog.spinDancers)+
                    " playerMotion="+(CloudClient.catalog.playerMotion && Preferences.data.playerMotion)+
                    " offset="+Preferences.data.stageOffsetMs+" viewYaw="+mc.player.getYRot());
            }
            case "third" -> mc.options.setCameraType(args[1].equals("true")?CameraType.THIRD_PERSON_BACK:CameraType.FIRST_PERSON);
            case "traceBegin" -> AudioProbe.traceTicks(true);
            case "traceEnd" -> AudioProbe.traceTicks(false);
            case "preview" -> log("preview="+Listening.status()+" control="+Listening.control()+" volume="+Preferences.data.previewVolume
                +" duration="+Listening.length()+" seek="+Listening.canSeek()+" playing="+Listening.playing()+" failed="+Listening.failed());
            case "fieldvalue" -> {
                var input=screen.children().stream().filter(w->w instanceof EditBox).map(w->(EditBox)w).toList().get(Integer.parseInt(args[1]));
                log("field="+input.getValue()+" focused="+input.isFocused());
            }
            case "ui" -> log("page="+read(screen,"page")+" start="+read(screen,"start")+" cursor="+read(screen,"cursor")
                +" pending="+read(screen,"pending")+" machine="+read(screen,"machine")+" detail="+read(screen,"detailError"));
            case "type" -> {
                for (int cp:line.substring(5).codePoints().toArray()) screen.charTyped(new CharacterEvent(cp));
            }
            case "stopaudio" -> mc.getSoundManager().stop();
            case "losevoice" -> AudioProbe.drop(mc,Long.parseLong(args[1]),args.length>2 && args[2].equals("empty"));
            case "single" -> {
                var integrated=mc.getSingleplayerServer();
                check(integrated!=null && !integrated.isPublished() && !mc.isPaused(),"local singleplayer");
                integrated.execute(()->{
                    try { Fixture.server(integrated,line.substring(7)); }
                    catch (Throwable err) { CloudVinyl.LOG.error("CV_FAIL integrated setup",err); }
                });
            }
            case "pausegame" -> mc.pauseGame(false);
            case "clocks" -> AudioProbe.clocks(mc);
            case "captions" -> captions(mc);
            case "subtitles" -> mc.options.showSubtitles().set(Boolean.parseBoolean(args[1]));
            case "lifetime" -> mc.options.notificationDisplayTime().set(Double.parseDouble(args[1]));
            case "chime" -> mc.getSoundManager().play(net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(
                net.minecraft.sounds.SoundEvents.ANVIL_LAND,1f));
            case "slowframe" -> Thread.sleep(390);
            case "longframe" -> Thread.sleep(1750);
            case "pulseframe" -> {
                log("stallBegin="+System.nanoTime()/1_000_000L);
                Thread.sleep(2600);
                log("stallEnd="+System.nanoTime()/1_000_000L);
            }
            case "pulseinfo" -> AudioProbe.pulseInfo();
            case "workerframe" -> WorkerFrame.hold(mc,Integer.parseInt(args[1]));
            case "refillcount" -> log("refillThreads="+WorkerFrame.refillCount());
            case "directional" -> {
                if (args.length>1) mc.options.directionalAudio().set(Boolean.parseBoolean(args[1]));
                log("directional="+mc.options.directionalAudio().get());
            }
            case "soundoptions" -> mc.gui.setScreen(new net.minecraft.client.gui.screens.options.SoundOptionsScreen(screen,mc.options));
            case "togglehrtf","togglecaptions" -> {
                var options=(net.minecraft.client.gui.components.OptionsList)read(screen,"list");
                var option=args[0].equals("togglehrtf")?mc.options.directionalAudio():mc.options.showSubtitles();
                var setting=options.findOption(option);
                boolean before=option.get();
                var event=new MouseButtonEvent(setting.getX()+setting.getWidth()/2,setting.getY()+setting.getHeight()/2,new MouseButtonInfo(0,0));
                check(screen.mouseClicked(event,false),"vanilla sound option click");
                screen.mouseReleased(event);
                check(before!=option.get(),"vanilla "+args[0]+" setting changed");
            }
            case "reloadsound" -> mc.getSoundManager().reload();
            case "retirebaritone" -> {
                // Baritone 1.19.0 keeps two cache workers alive after leaving a world.
                // Only dispose its executor in the isolated pack after returning to title.
                check(mc.level==null && mc.getConnection()==null,"disconnected before cache teardown");
                for (var field:Class.forName("baritone.a").getDeclaredFields()) {
                    if (field.getType()!=java.util.concurrent.ThreadPoolExecutor.class ||
                        !java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                    field.setAccessible(true);
                    var executor=(java.util.concurrent.ThreadPoolExecutor)field.get(null);
                    executor.shutdownNow();
                    check(executor.awaitTermination(3,java.util.concurrent.TimeUnit.SECONDS),"pack cache workers stopped");
                }
            }
            case "window" -> {
                if (args.length>1) mc.options.pauseOnLostFocus=Boolean.parseBoolean(args[1]);
                String power=FabricLoader.getInstance().isModLoaded("dynamic_fps")
                    ? Class.forName("dynamic_fps.impl.DynamicFPSMod").getMethod("powerState").invoke(null).toString() : "vanilla";
                log("focused="+mc.isWindowActive()+" pauseOnLostFocus="+mc.options.pauseOnLostFocus
                    +" paused="+mc.isPaused()+" screen="+(screen==null?"none":screen.getClass().getSimpleName())
                    +" power="+power+" hovered="+GLFW.glfwGetWindowAttrib(mc.getWindow().handle(),GLFW.GLFW_HOVERED));
            }
            case "away" -> {
                // Real GLFW focus events, confined to the private test display.
                if (otherWindow==0) {
                    GLFW.glfwDefaultWindowHints();
                    GLFW.glfwWindowHint(GLFW.GLFW_CLIENT_API,GLFW.GLFW_NO_API);
                    otherWindow=GLFW.glfwCreateWindow(64,64,"CloudVinyl focus test",0,0);
                    GLFW.glfwDefaultWindowHints();
                    check(otherWindow!=0,"second window created");
                }
                GLFW.glfwFocusWindow(otherWindow);
                GLFW.glfwSetCursorPos(otherWindow,16,16);
            }
            case "focus" -> {
                GLFW.glfwFocusWindow(mc.getWindow().handle());
                if (otherWindow!=0) {GLFW.glfwDestroyWindow(otherWindow);otherWindow=0;}
            }
            case "overlay" -> log("overlay="+mc.gui.overlay());
            case "session" -> {
                var type=Class.forName("dev.limao.cloudvinyl.client.Covers");
                var cached=type.getDeclaredField("cached");cached.setAccessible(true);
                var pending=type.getDeclaredField("pending");pending.setAccessible(true);
                log("connected="+(mc.getConnection()!=null)+" covers="+((Map<?,?>)cached.get(null)).size()
                    +" pending="+((Set<?>)pending.get(null)).size()+" operator="+CloudClient.operator
                    +" records="+CloudVinyl.creative.size()+" audio="+Listening.active()+" preview="+Listening.playing());
            }
            case "records" -> {
                var records=net.minecraft.sounds.SoundSource.RECORDS;
                mc.options.getSoundSourceOptionInstance(records).set(Double.parseDouble(args[1]));
                log("records="+mc.options.getFinalSoundSourceVolume(records));
            }
            case "hud" -> mc.gui.hud.toggle();
            case "jadeopts" -> log(JadeProbe.Client.options(screen));
            case "jade" -> {
                if (FabricLoader.getInstance().isModLoaded("jade")) log(JadeProbe.Client.sample()+" hit="+mc.hitResult);
                else log("jade absent");
            }
            case "cabinet" -> {
                var index=Class.forName("dev.limao.cloudvinyl.client.CollectorModel").getDeclaredField("GOLD");
                index.setAccessible(true);
                int tracked=((Map<?,?>)index.get(null)).values().stream().mapToInt(group -> ((Set<?>)group).size()).sum();
                log("cabinet server="+CloudClient.catalog.collectorJukebox+" personal="+Preferences.data.collectorJukebox+
                    " tracked="+tracked+" originLoaded="+(mc.level!=null && mc.level.getChunkSource().getChunkNow(0,0)!=null));
                for(int i=1;i<args.length;i++) {
                    var pos=new BlockPos(Integer.parseInt(args[i]),-60,2);
                    var state=mc.level.getBlockState(pos);
                    var entity=mc.level.getBlockEntity(pos);
                    var model=(net.fabricmc.fabric.api.client.renderer.v1.model.FabricBlockStateModel)
                        mc.getModelManager().getBlockStateModelSet().get(state);
                    var sprite=model.particleMaterial(mc.level,pos,state).sprite().contents().name();
                    var atlas=mc.getAtlasManager().getAtlasOrThrow(net.minecraft.data.AtlasIds.BLOCKS);
                    var finder=((net.fabricmc.fabric.api.client.renderer.v1.sprite.FabricTextureAtlas)atlas).spriteFinder();
                    var pieces=new java.util.TreeMap<String,Integer>();
                    var emitter=net.fabricmc.fabric.api.client.renderer.v1.Renderer.get().quadEmitter(quad->
                        pieces.merge(finder.find(quad).contents().name().toString(),1,Integer::sum));
                    model.emitQuads(emitter,mc.level,pos,state,net.minecraft.util.RandomSource.create(42),dir->false);
                    boolean flag=entity!=null && ((net.fabricmc.fabric.api.attachment.v1.AttachmentTarget)entity)
                        .hasAttached(CollectorJukebox.GOLD);
                    log("box x="+pos.getX()+" edition="+flag+" sprite="+sprite+" brass="
                        +pieces.getOrDefault("cloudvinyl:block/collector_inlay",0)+" faces="+pieces);
                }
            }
            case "notice" -> {
                var overlay=net.minecraft.client.gui.Hud.class.getDeclaredField("overlayMessageString");
                overlay.setAccessible(true);
                var value=(net.minecraft.network.chat.Component)overlay.get(mc.gui.hud);
                String text="";
                if (screen!=null && screen.getClass().getName().startsWith("dev.limao.cloudvinyl.client.")) {
                    text=(String)read(screen,"status");
                }
                log("panel="+text+" hud="+(value==null?"":value.getString())+" failed="+Listening.failed()+" duration="+Listening.length());
            }
            case "config" -> log("config="+Catalog.JSON.toJson(CloudClient.catalog));
            case "key" -> {
                var key=CloudClient.adminKey;
                check(key.isDefault() && key.isUnbound(),"unbound default");
                var test=InputConstants.Type.KEYSYM.getOrCreate(86);
                key.setKey(test);KeyMapping.resetMapping();
                check(key.matches(test) && !key.isUnbound(),"bind V");
                if (mc.player!=null) KeyMapping.click(test);
                key.setKey(InputConstants.UNKNOWN);KeyMapping.resetMapping();
                check(key.isUnbound(),"unbind");
                log("key="+key.getCategory().label().getString()+" / "+net.minecraft.network.chat.Component.translatable(key.getName()).getString());
            }
            case "keys" -> {
                var view=new net.minecraft.client.gui.screens.options.controls.KeyBindsScreen(screen,mc.options);
                mc.gui.setScreen(view);
                var f=view.getClass().getDeclaredField("keyBindsList"); f.setAccessible(true);
                var list=(net.minecraft.client.gui.screens.options.controls.KeyBindsList)f.get(view);
                boolean found=false;
                for(int i=0;i<list.children().size();i++) {
                    var row=list.children().get(i);
                    if (!(row instanceof net.minecraft.client.gui.screens.options.controls.KeyBindsList.KeyEntry)) continue;
                    var field=row.getClass().getDeclaredField("key");field.setAccessible(true);
                    if(field.get(row)==CloudClient.adminKey) {list.setScrollAmount(20*i-list.getHeight()/2.0);found=true;break;}
                }
                check(found,"CloudVinyl visible in key list");
            }
            case "inventory" -> mc.gui.setScreen(new net.minecraft.client.gui.screens.inventory.InventoryScreen(mc.player));
            case "hoverdisc" -> {
                var view=(net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?>)screen;
                var base=net.minecraft.client.gui.screens.inventory.AbstractContainerScreen.class;
                var left=base.getDeclaredField("leftPos");
                var top=base.getDeclaredField("topPos");
                left.setAccessible(true);
                top.setAccessible(true);
                var slot=view.getMenu().slots.stream().filter(s -> {
                    var disc=Disc.read(s.getItem());
                    if (args[1].equals("receiver")) return Receiver.channel(s.getItem())!=null;
                    return disc!=null && disc.collector()==Boolean.parseBoolean(args[1]) &&
                        (args.length<3 || disc.stamp().role().name().equals(args[2]));
                }).findFirst().orElseThrow();
                double scale=mc.getWindow().getGuiScale();
                move(mc,scale*(left.getInt(view)+slot.x+8),scale*(top.getInt(view)+slot.y+8));
                log("hover "+Disc.read(slot.getItem()));
            }
            case "creativetab" -> {
                var view=new net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen(mc.player,mc.level.enabledFeatures(),true);
                mc.gui.setScreen(view);
                var tab=net.minecraft.core.registries.BuiltInRegistries.CREATIVE_MODE_TAB.getValue(CloudVinyl.id("collection"));
                var pages=(net.fabricmc.fabric.api.client.creativetab.v1.FabricCreativeModeInventoryScreen)view;
                pages.setSelectedTab(tab);
                check(tab!=null && pages.getSelectedTab()==tab && pages.getCurrentPage()==pages.getPage(tab),"cloudvinyl creative tab selected");
            }
            case "jei" -> ftbTest("JeiProbe").getDeclaredMethod("query",String.class).invoke(null,line.length()>4?line.substring(4):"");
            case "vsearch" -> {
                var pages=(net.fabricmc.fabric.api.client.creativetab.v1.FabricCreativeModeInventoryScreen)screen;
                pages.setSelectedTab(CreativeModeTabs.searchTab());
                var editor=screen.children().stream().filter(w->w instanceof EditBox).map(w->(EditBox)w).findFirst().orElseThrow();
                editor.setValue("");
                for (int cp:line.substring(8).codePoints().toArray()) screen.charTyped(new CharacterEvent(cp));
                log("vanilla search="+editor.getValue());
            }
            case "currenttab" -> {
                var pages=(net.fabricmc.fabric.api.client.creativetab.v1.FabricCreativeModeInventoryScreen)screen;
                var tab=pages.getSelectedTab();
                var view=(net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen)screen;
                var displayed=view.getMenu().slots.stream().limit(45).map(s->s.getItem()).filter(s->!s.isEmpty()).toList();
                var ids=displayed.stream().map(Disc::read).filter(Objects::nonNull).map(d->(d.collector()?"c":"o")+d.track().id()).sorted().toList();
                log("tab="+tab.getDisplayName().getString()+" size="+tab.getDisplayItems().size()+" slots="+ids+" displayed="+displayed.size());
            }
            case "audio" -> AudioProbe.report(mc);
            case "levels" -> AudioProbe.levels(mc);
            case "staticSound" -> AudioProbe.staticSound(mc,args[1],args[2],Boolean.parseBoolean(args[3]));
            case "staticLevel" -> AudioProbe.staticLevel(mc);
            case "loop" -> AudioProbe.loop(mc,args[1],Double.parseDouble(args[2]));
            case "mix" -> AudioProbe.mix(mc);
            case "gap" -> AudioProbe.staleClock();
            case "reserve" -> AudioProbe.reserve(mc,Boolean.parseBoolean(args[1]));
            case "localcatalog" -> {
                if (clientAudio==null) throw new IllegalStateException("Missing HTTP fixture");
                dev.limao.cloudvinyl.music.Music.source=clientAudio;
            }
            case "songs" -> {
                var songs=ShopScreen.class.getDeclaredField("songs");songs.setAccessible(true);
                var lists=ShopScreen.class.getDeclaredField("playlists");lists.setAccessible(true);
                var selected=ShopScreen.class.getDeclaredField("selected");selected.setAccessible(true);
                var entry=(dev.limao.cloudvinyl.music.Music.Entry)selected.get(screen);
                log("songs="+((List<?>)songs.get(screen)).size()+" playlists="+((List<?>)lists.get(screen)).size()
                    +" selection="+(entry==null?0:entry.track().id())+" access="+(entry==null?"-":entry.access()));
            }
            case "filtered" -> {
                List<?> raw=(List<?>)read(screen,"sourceSongs");
                List<?> songs=(List<?>)read(screen,"songs");
                var ids=songs.stream().map(e->((dev.limao.cloudvinyl.music.Music.Entry)e).track().id()).toList();
                var type=Class.forName("dev.limao.cloudvinyl.client.Covers");
                var failed=type.getDeclaredField("failed");failed.setAccessible(true);
                var pending=type.getDeclaredField("pending");pending.setAccessible(true);
                log("filtered="+read(Preferences.data,"songFilter")+" keep="+read(Preferences.data,"keepUnknown")+
                    " raw="+raw.size()+" rows="+ids+" rejectedArt="+((Map<?,?>)failed.get(null)).size()+
                    " pendingArt="+((Set<?>)pending.get(null)).size());
            }
            case "drag" -> {
                int i=Integer.parseInt(args[1]),j=Integer.parseInt(args[2]),end=Integer.parseInt(args[3]);
                var info=new MouseButtonInfo(0,0);
                var from=new MouseButtonEvent(i,j,info); var to=new MouseButtonEvent(end,j,info);
                check(screen.mouseClicked(from,false) && screen.mouseDragged(to,end-i,0) && screen.mouseReleased(to),"drag and release");
            }
            case "mouse" -> move(mc,Double.parseDouble(args[1]),Double.parseDouble(args[2]));
            case "press" -> log("key handled="+screen.keyPressed(new KeyEvent(Integer.parseInt(args[1]),0,args.length>2?Integer.parseInt(args[2]):0)));
            case "double" -> {
                var event=new MouseButtonEvent(Integer.parseInt(args[1]),Integer.parseInt(args[2]),new MouseButtonInfo(0,0));
                check(screen.mouseClicked(event,true),"double click");
                screen.mouseReleased(event);
            }
            case "scroll" -> log("scrolled="+screen.mouseScrolled(Double.parseDouble(args[1]),Double.parseDouble(args[2]),0,Double.parseDouble(args[3])));
            case "scale" -> { mc.options.guiScale().set(Integer.parseInt(args[1]));mc.resizeGui(); }
            case "joinlocal" -> join(mc,Integer.parseInt(args[1]),args[2].equals("zstd"));
            case "network" -> network(screen);
            case "menu" -> mc.gui.setScreen(menu(screen));
            case "shop" -> mc.gui.setScreen(new ShopScreen(true,0));
            case "close" -> { if(screen!=null) screen.onClose(); }
            case "clear" -> mc.gui.setScreen(null);
            case "savequit" -> {
                // With slow pack teardown, disconnecting the local player first
                // can terminate the integrated server before its queued halt runs.
                check(mc.isLocalServer(),"local world before saving");
                mc.disconnectWithSavingScreen();
                mc.gui.setScreen(new net.minecraft.client.gui.screens.TitleScreen());
            }
            case "leave" -> {
                if (mc.level!=null) mc.level.disconnect(net.minecraft.network.chat.Component.literal("Test complete"));
                mc.disconnect(new net.minecraft.client.gui.screens.TitleScreen(),false);
            }
            case "quit" -> { if (proxy!=null) proxy.close();mc.stop(); }
            case "screen" -> log("state="+screen+" op="+CloudClient.operator+" tracks="+CloudVinyl.creative.size()+" active="+Listening.active()+" mixed="+Listening.mixedBytes()+" elapsed="+Listening.position()+" playing="+Listening.playing()+" buffer="+Listening.buffering()+" size="+(screen==null?"-":screen.width+"x"+screen.height));
            case "shot" -> Screenshot.grab(mc.gameDirectory,args[1]+".png",mc.gameRenderer.mainRenderTarget(),1,result->log("shot "+result.getString()));
            case "command" -> mc.getConnection().sendCommand(line.substring(8));
            case "click" -> {
                var event=new MouseButtonEvent(Integer.parseInt(args[1]),Integer.parseInt(args[2]),new MouseButtonInfo(args.length>3?1:0,0));
                check(screen.mouseClicked(event,false),"click at "+args[1]+","+args[2]);
                screen.mouseReleased(event);
            }
            case "customState" -> log("custom ready="+(read(screen,"audio")!=null)+" busy="+(read(screen,"worker")!=null)+
                " uploading="+(read(screen,"sender")!=null)+" error="+read(screen,"error")+" progress="+read(screen,"progress"));
            case "dropSignal" -> screen.onFilesDrop(List.of(java.nio.file.Path.of("signal.mp3").toAbsolutePath()));
            case "field" -> {
                var box=screen.children().stream().filter(w->w instanceof EditBox).map(w->(EditBox)w).toList().get(Integer.parseInt(args[1]));
                box.setValue(line.split(" ",3)[2]);
            }
            case "tab" -> ((ShopScreen)screen).show(ShopScreen.Page.valueOf(args[1]));
            case "selectBlank" -> {
                var inventory=mc.player.getInventory();
                for (int i=0;i<9;i++) if (inventory.getItem(i).getItem()==CloudVinyl.BLANK) {
                    inventory.setSelectedSlot(i);
                    break;
                }
                check(mc.player.getMainHandItem().getItem()==CloudVinyl.BLANK,"holding a blank disc");
            }
            case "slot" -> {
                mc.player.getInventory().setSelectedSlot(Integer.parseInt(args[1]));
                log("hand="+mc.player.getMainHandItem());
            }
            case "captionWidth" -> {
                Object hud=mc.gui.hud;
                var field=java.util.Arrays.stream(hud.getClass().getDeclaredFields()).filter(f->f.getName().endsWith("cloudvinyl$fitted")).findFirst().orElseThrow();
                field.setAccessible(true);
                var value=(net.minecraft.network.chat.Component)field.get(hud);
                var raw=mc.player.getMainHandItem().getHoverName();
                log("selected="+(value==null?"-":value.getString())+" width="+(value==null?0:mc.font.width(value))+
                    " raw="+mc.font.width(raw)+" limit="+dev.limao.cloudvinyl.client.RecordText.width());
            }
            case "attack" -> {
                var pos=new BlockPos(Integer.parseInt(args[1]),-60,2);
                mc.gameMode.startDestroyBlock(pos,Direction.NORTH);
            }
            case "sneakuse","use" -> {
                var pos=new BlockPos(args.length>1?Integer.parseInt(args[1]):1,-60,2);
                var hit=new BlockHitResult(Vec3.atCenterOf(pos),Direction.SOUTH,pos,false);
                var input=mc.player.input;
                var old=input.keyPresses;
                boolean sneak=args[0].equals("sneakuse");
                if (sneak) {
                    input.keyPresses=new net.minecraft.world.entity.player.Input(false,false,false,false,false,true,false);
                    mc.getConnection().send(new net.minecraft.network.protocol.game.ServerboundPlayerInputPacket(input.keyPresses));
                }
                try { mc.gameMode.useItemOn(mc.player,InteractionHand.MAIN_HAND,hit); }
                finally {
                    if (sneak) {
                        input.keyPresses=old;
                        mc.getConnection().send(new net.minecraft.network.protocol.game.ServerboundPlayerInputPacket(old));
                    }
                }
            }
            case "tuner" -> {
                if (screen!=null && screen.getClass().getSimpleName().equals("TunerScreen"))
                    log("tuner="+Catalog.JSON.toJson(read(screen,"state")));
                else log("tuner=closed");
            }
            case "tuneRequest" -> CloudClient.send(new Wire.Request("tune",Long.parseLong(args[2]),Long.parseLong(args[1]),args[3]));
            case "request" -> CloudClient.request(args[1],Long.parseLong(args[2]),args.length>3?args[3]:"");
            case "bind" -> {
                var f=ShopScreen.class.getDeclaredField("token"); f.setAccessible(true);
                var req=new Wire.Request("bind",Long.parseLong(args[1]),f.getLong(screen),"");
                for (int i=0;i<Integer.parseInt(args[2]);i++) CloudClient.send(req);
            }
            case "ftb" -> ftbTest("SelectorProbe").getDeclaredMethod("verify").invoke(null);
            case "creative" -> {
                var items=CreativeModeTabs.searchTab().getDisplayItems().stream().filter(i->i.getItem()==CloudVinyl.RECORD).toList();
                check(items.size()==CloudVinyl.creative.size() && items.stream().allMatch(i->Disc.read(i)!=null && Disc.read(i).collector()),"creative collector count="+items.size());
            }
            default -> throw new AssertionError(line);
        }
    }
}
