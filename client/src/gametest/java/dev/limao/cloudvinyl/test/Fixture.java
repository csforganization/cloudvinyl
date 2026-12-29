package dev.limao.cloudvinyl.test;

import dev.limao.cloudvinyl.*;
import dev.limao.cloudvinyl.music.*;
import dev.limao.cloudvinyl.music.Music.*;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.world.item.ItemStack;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Offline test mod, deliberately excluded from the shipped JAR. */
public final class Fixture implements ModInitializer, Source {
    static final String STAGE = System.getProperty("cloudvinyl.stage","");
    static final String[] TITLE = {"松林夜航","琥珀色车站","雾岛来信","唱片店的午后","蓝色屋顶","星沙与潮汐","玻璃鸟","留在冬日的光","雨过山谷","河畔明信片","重回雪原","日落留声机"};
    static final String[] ARTIST = {"青苔电台","WINDMILL","松鼠邮局","云胶唱片","小满","北岸实验室"};
    static final long SONG=900001L;
    static final int DURATION=165000;
    static Source clientAudio;
    static Entry sample(int i) {
        return new Entry(new Track(SONG+i,TITLE[i],ARTIST[i%6],DURATION-i*3000),"",i==8?Access.PREVIEW:i==9?Access.NONE:Access.FULL);
    }
    static void check(boolean ok,String label) {
        if (!ok) throw new AssertionError("CV_FAIL "+label);
        log("PASS "+label);
    }
    static void log(String s) {CloudVinyl.LOG.info("CV_TEST {}",s);}
    @Override public Entry detail(long id) {
        if (id==900025) return new Entry(new Track(id,"暮色山道","云胶唱片",DURATION),"",Access.NONE);
        if (id==900013) throw new IllegalStateException("测试音源失效");
        if (id==900014) {
            try { Thread.sleep(22_000); } catch(InterruptedException ex){ Thread.currentThread().interrupt(); }
            throw new IllegalStateException("测试超时");
        }
        if (id==900015) {
            try { Thread.sleep(1500); } catch(InterruptedException ex){ Thread.currentThread().interrupt(); }
            return new Entry(new Track(id,"慢速测试","云胶唱片",DURATION),"",Access.FULL);
        }
        if (id>=900016 && id<=900039)
            return new Entry(new Track(id,"听音测试 "+id,"云胶唱片",DURATION),"",Access.FULL);
        if (id<SONG || id>=SONG+TITLE.length) throw new IllegalArgumentException("无此测试条目");
        return sample((int)(id-SONG));
    }
    @Override public List<Entry> search(String query) {
        var q=NetEaseMetadata.parse(query);
        if (q.playlist()) return playlist(q.id());
        if (q.id()!=0) return List.of(detail(q.id()));
        return playlist(0).stream().filter(e->(e.track().title()+e.track().artist()).contains(q.text())).toList();
    }
    @Override public List<Entry> playlist(long id) {
        List<Entry> out=new ArrayList<>();
        for (int i=0;i<TITLE.length;i++) out.add(sample((i+(id==3778678?0:Math.floorMod(id,12)))%12));
        return out;
    }
    @Override public List<Playlist> featured() {
        var out=new ArrayList<Playlist>();
        for (String s:List.of("黄昏时分的木屋","窗外有山，耳边有风","深夜列车 · 沿海线","挖矿随身听","雨天的图书室","云胶电台 · 旅行特辑","在冬日漂流"))
            out.add(new Playlist(600001+out.size(),s,"",12));
        return out;
    }
    @Override public PlaybackPlan plan(long id,boolean preview) {
        if (STAGE.equals("duo") && clientAudio!=null) return clientAudio.plan(id,preview);
        return Source.super.plan(id,preview);
    }
    @Override public Stream open(long id,boolean preview) throws IOException {
        if (STAGE.equals("duo")) {
            if (clientAudio==null) {
                CloudVinyl.LOG.error("CV_FAIL unexpected server audio request");
                throw new IOException("No media on server");
            }
            return clientAudio.open(id,preview);
        }
        var e=detail(id);
        if (e.access()!=Access.FULL && !(preview && e.access()==Access.PREVIEW)) throw new IOException("no grant");
        if (id==900011) throw new IOException("interrupted connection");
        Path p=Path.of("signal.mp3");
        return new Stream(Files.newInputStream(p),e.access()==Access.PREVIEW?15000:e.track().durationMs(),Files.size(p));
    }
    private static final BlockPos FIRST=new BlockPos(0,-60,2), SECOND=new BlockPos(3,-60,2);
    @Override public void onInitialize() {
        if (STAGE.isBlank()) return;
        if (!STAGE.equals("metadata")) Music.source=this;
        ServerTickEvents.END_SERVER_TICK.register(s->{
            if (s.isDedicatedServer()) dispatch(in->server(s,in));
        });
    }
    @FunctionalInterface interface Request {void run(String input)throws Exception;}
    static void dispatch(Request action) {
        Path p=Path.of("cv.request");
        if (!Files.isRegularFile(p)) return;
        try {
            String cmd=Files.readString(p).strip(); Files.delete(p);
            log("DO "+cmd);
            action.run(cmd);
            log("DONE "+cmd);
        } catch(Throwable e) {CloudVinyl.LOG.error("CV_FAIL command",e);}
    }
    static Class<?> ftbTest(String name) throws ClassNotFoundException {
        return Class.forName(Fixture.class.getPackageName()+"."+name);
    }
    /** Small in-world listening booth, only in a disposable screenshot fixture. */
    private static void display(net.minecraft.server.level.ServerLevel level,boolean play) {
        for (int x=-5;x<=7;x++) {
            for (int z=-3;z<=5;z++) {
                level.setBlockAndUpdate(new BlockPos(x,-61,z),
                    (z==1 ? Blocks.DARK_OAK_PLANKS:Blocks.SPRUCE_PLANKS).defaultBlockState());
            }
            for (int y=-60;y<=-54;y++) {
                var material=x==-2 || x==4 ? Blocks.STRIPPED_DARK_OAK_LOG : y==-60 || y==-57
                    ? Blocks.DARK_OAK_PLANKS : x==0 || x==1 || x==2 ? Blocks.WARPED_PLANKS : Blocks.BOOKSHELF;
                level.setBlockAndUpdate(new BlockPos(x,y,4),material.defaultBlockState());
            }
            if (x<0 || x>2) {
                level.setBlockAndUpdate(new BlockPos(x,-60,2),Blocks.BARREL.defaultBlockState());
                level.setBlockAndUpdate(new BlockPos(x,-59,2),
                    (x==-1||x==3 ? Blocks.LANTERN : Blocks.POTTED_FERN).defaultBlockState());
            }
            if (x>=0 && x<=2) {
                level.setBlockAndUpdate(new BlockPos(x,-60,3),Blocks.BOOKSHELF.defaultBlockState());
            }
        }
        for (int i=0;i<2;i++) {
            var pos=FIRST.offset(2*i,0,0);
            level.setBlockAndUpdate(pos,Blocks.JUKEBOX.defaultBlockState());
            if (play) ((JukeboxBlockEntity)level.getBlockEntity(pos)).setTheItem(new Disc(sample(i).track(),i>0).stack());
        }
        level.setBlockAndUpdate(new BlockPos(1,-60,2),CloudVinyl.PRESS.defaultBlockState());
    }
    static void server(MinecraftServer s,String line) throws ReflectiveOperationException {
        var level=s.overworld();
        var p=s.getPlayerList().getPlayerByName("VinylTest");
        var words=line.split(" ");
        var pos=words.length>1&&words[1].equals("2")?SECOND:FIRST;
        switch(words[0]) {
            case "tray" -> {
                var at=new BlockPos(Integer.parseInt(words[1]),-60,2);
                if (level.getBlockEntity(at) instanceof StationEntity e) {
                    var tag=e.getUpdateTag(level.registryAccess());
                    log("tray "+words[1]+" "+e.phase()+" count="+e.count()+" remaining="+e.remaining()+" total="+tag.getIntOr("total",0)
                        +" loop="+tag.getBooleanOr("repeat",false)+" user="+tag.getStringOr("operator","")+" code="+tag.getStringOr("code",""));
                } else log("no station");
            }
            case "stock" -> {
                var user=s.getPlayerList().getPlayerByName(words[1]);
                var inv=user.getInventory();
                int slot=Integer.parseInt(words[2]);
                int n=Integer.parseInt(words[3]);
                if (n==0) inv.setItem(slot,ItemStack.EMPTY);
                else if (words[4].equals("l")) inv.setItem(slot,new ItemStack(CloudVinyl.SPOTLIGHT_ITEM,n));
                else if (words[4].equals("b")) inv.setItem(slot,new ItemStack(CloudVinyl.BLANK,n));
                else {
                    var t=sample(n-1).track();
                    if (words.length>5) t=new Track(t.id(),t.title(),t.artist(),Integer.parseInt(words[5]));
                    inv.setItem(slot,new Disc(t,words[4].equals("c")).stack());
                }
                inv.setChanged();
            }
            case "stamps" -> {
                var user=s.getPlayerList().getPlayerByName(words[1]);
                var inv=user.getInventory();
                int n=0;
                for (int i=0;i<36;i++) {
                    var disc=Disc.read(inv.getItem(i));
                    if (inv.getItem(i).getItem()==CloudVinyl.BLANK) {
                        var group=Receiver.channel(inv.getItem(i));
                        log("blank slot="+i+" count="+inv.getItem(i).getCount()+" code="+(group==null?"":Receiver.mark(group).code())
                            +" playable="+inv.getItem(i).has(net.minecraft.core.component.DataComponents.JUKEBOX_PLAYABLE));
                    }
                    if (disc==null) continue;
                    n++;
                    log("slot="+i+" id="+disc.track().id()+" edition="+disc.collector()+" owner="+disc.stamp().ownerLabel()+
                        " loop="+disc.stamp().loop()+" code="+disc.stamp().code()+(disc.stamp().channel().isPresent()?" role="+disc.stamp().role():""));
                }
                log("discs="+n+" hand="+inv.getSelectedSlot());
            }
            case "install" -> {
                // Move real receivers one at a time, using vanilla jukebox insertion.
                var inv=p.getInventory();
                for (int i=1;i<words.length;i++) {
                    var at=new BlockPos(Integer.parseInt(words[i]),-60,2);
                    var stack=inv.getNonEquipmentItems().stream().filter(item->Receiver.channel(item)!=null).findFirst().orElseThrow();
                    int before=stack.getCount();
                    net.minecraft.world.item.JukeboxPlayable.tryInsertIntoJukebox(level,at,stack,p);
                    var box=(JukeboxBlockEntity)level.getBlockEntity(at);
                    check(stack.getCount()==before-1 && Receiver.channel(box.getTheItem())!=null && box.getTheItem().getCount()==1,
                        "one tuned blank inserted at "+at);
                }
                inv.setChanged();
            }
            case "boxes" -> {
                for (int i=1;i<words.length;i++) {
                    var at=new BlockPos(Integer.parseInt(words[i]),-60,2);
                    if (level.getBlockEntity(at) instanceof JukeboxBlockEntity box) {
                        var disc=Disc.read(box.getTheItem());
                        var group=Receiver.channel(box.getTheItem());
                        log("deck="+words[i]+" disc="+(group!=null?"blank":disc==null?"empty":disc.track().id())+" playing="+box.getSongPlayer().isPlaying()+
                            " ticks="+box.getSongPlayer().getTicksSinceSongStarted()+(group!=null?" code="+Receiver.mark(group).code()+" role=RECEIVER locked="+DiscProtection.locked(box)+" owner="+DiscProtection.effective(box).ownerLabel():disc==null?"":" loop="+disc.stamp().loop()+
                            " owner="+disc.stamp().ownerLabel()+" code="+disc.stamp().code()+(disc.stamp().channel().isPresent()?" role="+disc.stamp().role():"")));
                    } else log("deck="+words[i]+" missing");
                }
            }
            case "blastbox" -> {
                var at=new BlockPos(Integer.parseInt(words[1]),-60,2);
                check(DiscProtection.locked(level.getBlockEntity(at)),"bound disc inside before explosion");
                var loot=new ArrayList<ItemStack>();
                level.getBlockState(at).onExplosionHit(level,at,new net.minecraft.world.level.ServerExplosion(
                    level,null,null,null,net.minecraft.world.phys.Vec3.atCenterOf(at),3,false,net.minecraft.world.level.Explosion.BlockInteraction.DESTROY),
                    (item,point)->loot.add(item));
                check(level.getBlockState(at).isAir() && loot.stream().allMatch(stack->stack.is(net.minecraft.world.item.Items.JUKEBOX)),
                    "cabinet destroyed without disc in explosion loot");
            }
            case "floor" -> {
                var at=new BlockPos(Integer.parseInt(words[1]),-60,2);
                int box=0,disc=0,blank=0;
                var items=level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                    new net.minecraft.world.phys.AABB(at).expandTowards(0,2,0).inflate(1.5));
                for (var item:items) {
                    var stack=item.getItem();
                    if (stack.is(net.minecraft.world.item.Items.JUKEBOX)) box+=stack.getCount();
                    if (stack.is(CloudVinyl.RECORD)) disc+=stack.getCount();
                    if (stack.is(CloudVinyl.BLANK)) blank+=stack.getCount();
                }
                log("drops cabinets="+box+" discs="+disc+" blanks="+blank);
            }
            case "pulsetick" -> log("ticksToPulse="+(100-s.getTickCount()%100));
            case "stand" -> s.getCommands().performPrefixedCommand(s.createCommandSourceStack(),"tp VinylTest 0.5 -60 -1.5 0 16");
            case "roundtrip" -> {
                for (String command:List.of("execute in minecraft:the_nether run tp VinylTest 0.5 90 0.5",
                        "execute in minecraft:overworld run tp VinylTest 1.5 -60 1.5"))
                    s.getCommands().performPrefixedCommand(s.createCommandSourceStack(),command);
                check(p.level()==level,"returned in a single tick");
            }
            case "slow" -> {
                level.setBlockAndUpdate(FIRST,Blocks.JUKEBOX.defaultBlockState());
                var box=(JukeboxBlockEntity)level.getBlockEntity(FIRST);
                box.setTheItem(new Disc(new Track(900022,"延迟开始","测试信号",DURATION),false).stack());
                check(box.getSongPlayer().isPlaying(),"slow jukebox started");
            }
            case "longtitle" -> {
                level.setBlockAndUpdate(FIRST,Blocks.JUKEBOX.defaultBlockState());
                var box=(JukeboxBlockEntity)level.getBlockEntity(FIRST);
                box.setTheItem(new Disc(new Track(900003,"雾岛来信".repeat(40),"松鼠邮局".repeat(40),DURATION),false).stack());
                check(box.getSongPlayer().isPlaying(),"long title jukebox started");
            }
            case "audience" -> {
                var field=Jukeboxes.class.getDeclaredField("HEARD");
                field.setAccessible(true);
                Object view=((java.util.Map<?,?>)field.get(null)).get(p);
                var getter=view.getClass().getDeclaredMethod("nearby");
                getter.setAccessible(true);
                log("audience snapshot="+System.identityHashCode(view)+" count="+((java.util.Set<?>)getter.invoke(view)).size());
            }
            case "acousticDoor" -> {
                var door=Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.OPEN,Boolean.parseBoolean(words[1]));
                for (int dy=0;dy<2;dy++) {
                    level.setBlock(new BlockPos(0,-60+dy,0),
                        door.setValue(DoorBlock.HALF,dy==0?DoubleBlockHalf.LOWER:DoubleBlockHalf.UPPER),
                        Block.UPDATE_CLIENTS|Block.UPDATE_KNOWN_SHAPE);
                }
                log("acousticDoor="+door.getValue(DoorBlock.OPEN));
            }
            case "lights" -> {
                for (int i=1;i<words.length;i++) {
                    var spec=words[i].split(":");
                    var at=new BlockPos(Integer.parseInt(spec[0]),Integer.parseInt(spec[1]),Integer.parseInt(spec[2]));
                    var mount=net.minecraft.core.Direction.valueOf(spec[3]);
                    var light=new ItemStack(CloudVinyl.SPOTLIGHT_ITEM);
                    light.set(CloudVinyl.SPOTLIGHT_CHANNEL,new UUID(18,Long.parseLong(spec[4])));
                    level.setBlockAndUpdate(at,CloudVinyl.SPOTLIGHT.defaultBlockState().setValue(SpotlightBlock.FACING,mount));
                    ((SpotlightEntity)level.getBlockEntity(at)).applyComponentsFromItemStack(light);
                }
                log("lights="+(words.length-1));
            }
            case "lamp" -> {
                var at=new BlockPos(Integer.parseInt(words[1]),Integer.parseInt(words[2]),Integer.parseInt(words[3]));
                if (level.getBlockEntity(at) instanceof SpotlightEntity lamp)
                    log("lamp="+lamp.code()+" run="+lamp.run()+" mode="+lamp.mode()+" light="+lamp.getBlockState().getLightEmission());
                else log("no spotlight");
            }
            case "customPlay" -> {
                var entry=Catalog.current().findCustom(Long.parseLong(words[1]));
                int copies=Integer.parseInt(words[2]);
                var group=new UUID(18,77);
                for (int i=0;i<copies;i++) {
                    var at=new BlockPos(3+i,-60,2);
                    level.setBlockAndUpdate(at,Blocks.JUKEBOX.defaultBlockState());
                    var box=(JukeboxBlockEntity)level.getBlockEntity(at);
                    var mark=Stamp.NONE.tune(group,i==0?Stamp.Role.MASTER:Stamp.Role.FOLLOWER);
                    box.setTheItem(new Disc(entry,i%2==0,mark).stack());
                }
            }
            case "array" -> {
                // Absolute positions for ceiling mounts and widely spaced, tuned arrays.
                for (int i=1;i<words.length;i++) {
                    var a=words[i].split(":");
                    var at=new BlockPos(Integer.parseInt(a[0]),Integer.parseInt(a[1]),Integer.parseInt(a[2]));
                    if (a.length==3) {
                        level.setBlockAndUpdate(at,Blocks.AIR.defaultBlockState());
                        continue;
                    }
                    int song=Integer.parseInt(a[3]),group=Integer.parseInt(a[5]);
                    var t=new Track(900000+song,"听音测试 "+song,"云胶唱片",a.length>6?Integer.parseInt(a[6]):DURATION);
                    var stamp=group==0?Stamp.NONE:Stamp.NONE.tune(new UUID(18,group));
                    if (a.length>7) {
                        if (a[7].startsWith("master")) stamp=stamp.tune(new UUID(18,group),Stamp.Role.MASTER);
                        if (a[7].startsWith("follow")) stamp=stamp.tune(new UUID(18,group),Stamp.Role.FOLLOWER);
                        if (a[7].endsWith("loop")) stamp=stamp.bind(p.getUUID(),"VinylTest",true);
                    }
                    level.setBlockAndUpdate(at,Blocks.JUKEBOX.defaultBlockState());
                    var box=(JukeboxBlockEntity)level.getBlockEntity(at);
                    box.setTheItem(new Disc(t,a[4].equals("c"),stamp).stack());
                    check(box.getSongPlayer().isPlaying()!=stamp.follows(),"array "+at+" group="+group);
                }
            }
            case "bank" -> {
                // Create/eject entire banks of vanilla jukeboxes in a single server tick.
                for (int i=1;i<words.length;i++) {
                    var spec=words[i].split(":");
                    int slot=Integer.parseInt(spec[0]), song=Integer.parseInt(spec[1]);
                    var at=new BlockPos(slot%8-3,-60,2+slot/8*3);
                    if (song==0) {
                        level.setBlockAndUpdate(at,Blocks.AIR.defaultBlockState());
                    } else {
                        level.setBlockAndUpdate(at,Blocks.JUKEBOX.defaultBlockState());
                        var box=(JukeboxBlockEntity)level.getBlockEntity(at);
                        var track=song<=TITLE.length?sample(song-1).track():new Track(900000+song,"音质测试 "+song,"云胶唱片",DURATION);
                        box.setTheItem(new Disc(track,spec.length>2?spec[2].equals("c"):slot%2==0).stack());
                        check(box.getSongPlayer().isPlaying(),"bank "+slot+" id="+(SONG+song-1));
                    }
                }
            }
            case "display" -> display(level,!line.equals("display silent"));
            case "cabinet" -> {
                var at=new BlockPos(Integer.parseInt(words[1]),-60,2);
                var box=(JukeboxBlockEntity)level.getBlockEntity(at);
                switch (words[2]) {
                    case "end" -> box.getSongPlayer().stop(level,box.getBlockState());
                    case "regular", "collector" -> box.setTheItem(new Disc(sample(0).track(),words[2].equals("collector")).stack());
                    case "empty" -> box.splitTheItem(1);
                    case "vanilla" -> box.setTheItem(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.MUSIC_DISC_13));
                    default -> throw new IllegalArgumentException(line);
                }
                var disc=Disc.read(box.getTheItem());
                log("cabinet x="+at.getX()+" collector="+(disc!=null && disc.collector())+" playing="+box.getSongPlayer().isPlaying());
            }
            case "lit" -> {
                var machine=(EngraverBlockEntity)level.getBlockEntity(new BlockPos(1,-60,2));
                check(machine.bind(sample(0).track()) && machine.start(new ItemStack(CloudVinyl.BLANK)),"start real engraving");
            }
            case "machine" -> {
                var at=new BlockPos(1,-60,2);
                if (level.getBlockEntity(at) instanceof EngraverBlockEntity machine)
                    log("machine phase="+machine.phase()+" bound="+(machine.bound()==null?0:machine.bound().id())+
                        " remaining="+machine.remaining()+" phaseState="+machine.getBlockState().getValue(EngraverBlock.PHASE));
                else log("machine absent");
                int blank=0,standard=0,collector=0;
                long song=0;
                for (var item:level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                    new net.minecraft.world.phys.AABB(at).inflate(4))) {
                    if (item.getItem().getItem()==CloudVinyl.BLANK) blank+=item.getItem().getCount();
                    var disc=Disc.read(item.getItem());
                    if (disc!=null) {
                        if (disc.collector()) collector++; else standard++;
                        song=disc.track().id();
                        log("dropped song="+song+" coordinates="+item.position());
                    }
                }
                log("drops blank="+blank+" standard="+standard+" collector="+collector+" song="+song);
                for (var user:s.getPlayerList().getPlayers()) log("hand "+user.getGameProfile().name()+" "+user.getMainHandItem());
            }
            case "breakpress" -> level.destroyBlock(new BlockPos(1,-60,2),true);
            case "missingbe" -> level.removeBlockEntity(new BlockPos(1,-60,2));
            case "play" -> {
                level.setBlockAndUpdate(pos,Blocks.JUKEBOX.defaultBlockState());
                var box=(JukeboxBlockEntity)level.getBlockEntity(pos);
                box.setTheItem(new Disc(sample(pos==FIRST?0:1).track(),pos==SECOND).stack());
                check(box.getSongPlayer().isPlaying(),"jukebox started "+pos);
            }
            case "eject" -> ((JukeboxBlockEntity)level.getBlockEntity(pos)).popOutTheItem();
            case "stoprecords" -> s.getCommands().performPrefixedCommand(s.createCommandSourceStack(),
                "stopsound VinylTest record cloudvinyl:stream");
            case "stopother" -> s.getCommands().performPrefixedCommand(s.createCommandSourceStack(),
                "stopsound VinylTest record minecraft:music_disc.cat");
            case "break" -> level.destroyBlock(pos,true);
            case "setup" -> {
                level.setBlockAndUpdate(new BlockPos(1,-60,2),CloudVinyl.PRESS.defaultBlockState());
                for (var player:s.getPlayerList().getPlayers()){
                    player.getInventory().clearContent();
                    player.getInventory().placeItemBackInInventory(new ItemStack(CloudVinyl.BLANK,5));
                }
            }
            case "status" -> {
                for (var player:s.getPlayerList().getPlayers()){
                    var stacks=player.getInventory().getNonEquipmentItems();
                    log("inv "+player.getGameProfile().name()+" op="+Workshop.operator(player)+" blank="+stacks.stream().filter(i->i.getItem()==CloudVinyl.BLANK).mapToInt(ItemStack::getCount).sum()+" gold="+stacks.stream().filter(i->Disc.read(i)!=null&&Disc.read(i).collector()).count()+" ordinary="+stacks.stream().filter(i->Disc.read(i)!=null&&!Disc.read(i).collector()).count());
                }
                var block=level.getBlockEntity(pos);
                if(block instanceof JukeboxBlockEntity b) log("timeMs="+b.getSongPlayer().getTicksSinceSongStarted()*50);
                log("cfg="+Catalog.JSON.toJson(Catalog.current()));
            }
            case "verify-inventory" -> {
                var target=s.getPlayerList().getPlayerByName(words[1]);
                var expected=new Disc(sample(0).track(),Boolean.parseBoolean(words[2])).stack();
                var count=target.getInventory().getNonEquipmentItems().stream()
                    .filter(stack->ItemStack.matches(stack,expected)).count();
                check(count==Integer.parseInt(words[3]),"restored stack and all components "+words[1]+" count="+count);
            }
            case "ftb-retry" -> ftbTest("RewardProbe").getDeclaredMethod("retry",net.minecraft.server.level.ServerPlayer.class).invoke(null,p);
            case "ftb-save" -> ftbTest("RewardProbe").getDeclaredMethod("save").invoke(null);
            case "ftb-claim" -> ftbTest("RewardProbe").getDeclaredMethod("claim",net.minecraft.server.level.ServerPlayer.class).invoke(null,p);
            case "stop" -> s.halt(false);
            default -> throw new AssertionError(line);
        }
    }
}
