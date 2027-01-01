package dev.limao.cloudvinyl.test;

import dev.limao.cloudvinyl.client.*;
import com.mojang.blaze3d.audio.Library;
import com.mojang.blaze3d.audio.Channel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.sounds.ChannelAccess;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import java.util.Map;
import static org.lwjgl.openal.AL10.*;
import static org.lwjgl.openal.ALC10.*;
import static org.lwjgl.openal.SOFTHRTF.*;

final class AudioProbe {
    private static final Map<SoundSource,SoundInstance> loops=new java.util.EnumMap<>(SoundSource.class);
    // Test-only non-musical loops. Their category sliders and requested gains
    // stay independent of the three world records and the private preview.
    static void loop(Minecraft mc,String category,double gain) {
        SoundSource type=SoundSource.valueOf(category);
        if (gain<0) {
            var sound=loops.remove(type);
            if (sound!=null) mc.getSoundManager().stop(sound);
            return;
        }
        mc.options.getSoundSourceOptionInstance(type).set(gain);
        if (loops.containsKey(type)) return;
        SoundInstance sound=new SimpleSoundInstance(SoundEvents.BEE_LOOP.location(),type,1f,1f,
            SoundInstance.createUnseededRandom(),true,0,SoundInstance.Attenuation.NONE,0,0,0,true);
        mc.getSoundManager().play(sound);
        loops.put(type,sound);
    }
    static void levels(Minecraft mc) {
        var engine=read(mc.getSoundManager(),"soundEngine");
        var executor=(java.util.concurrent.Executor)read(engine,"executor");
        var voices=new java.util.HashMap<>((Map<?,?>)read(engine,"instanceToChannel"));
        java.util.concurrent.CompletableFuture.runAsync(()->{
            var groups=new java.util.TreeMap<String,java.util.List<Float>>();
            for (var entry:voices.entrySet()) {
                var voice=(SoundInstance)entry.getKey();
                Channel ch=(Channel)read(entry.getValue(),"channel");
                if (ch==null || !ch.playing()) continue;
                String key=voice instanceof StreamSound?(voice.isRelative()?"preview":"world"):
                    loops.containsValue(voice)?voice.getSource().name():"other";
                if (loops.containsValue(voice))
                    groups.computeIfAbsent("base"+key,k->new java.util.ArrayList<>()).add(voice.getVolume());
                int id=(Integer)read(ch,"source");
                groups.computeIfAbsent(key,k->new java.util.ArrayList<>()).add(alGetSourcef(id,AL_GAIN));
            }
            Fixture.log("levels="+dev.limao.cloudvinyl.Catalog.JSON.toJson(groups));
        },executor).join();
    }
    private static Channel held;
    static void reserve(Minecraft mc, boolean use) {
        // A silent native reservation stands in for another streaming mod
        // if vanilla has not already reserved the eighth channel for music.
        var engine=read(mc.getSoundManager(),"soundEngine");
        var library=(Library)read(engine,"library");
        var executor=(java.util.concurrent.Executor)read(engine,"executor");
        java.util.concurrent.CompletableFuture.runAsync(()->{
            if (use && held==null && !library.getChannelDebugString().endsWith("8/8"))
                held=library.acquireChannel(Library.Pool.STREAMING);
            if (!use && held!=null) { library.releaseChannel(held);held=null; }
        },executor).join();
        Fixture.log("reserved="+(held!=null)+" device="+library.getChannelDebugString());
    }
    static void pulseInfo() {
        var world=(Map<?,?>)read(Listening.class,"world");
        var voices=new java.util.TreeMap<Integer,Object>();
        for (Object play:world.values()) {
            var pipe=(AudioPipe)read(play,"pipe");
            var pos=(net.minecraft.core.BlockPos)read(play,"pos");
            voices.put(pos.getX(),Map.of("cursor",System.identityHashCode(pipe),
                "offset",read(play,"serverOffset"),"sync",read(play,"lastSync"),
                "pos",position(play),"bytes",pipe==null?0:pipe.bytesRead()));
        }
        Fixture.log("pulse="+dev.limao.cloudvinyl.Catalog.JSON.toJson(
            Map.of("time",System.nanoTime()/1_000_000L,"voices",voices)));
    }
    static void staleClock() throws Exception {
        var world=(Map<?,?>)read(Listening.class,"world");
        Fixture.check(Listening.active()==7,"7 live before clock gap");
        for (Object p:world.values()) {
            var stamp=p.getClass().getDeclaredField("lastSync");
            stamp.setAccessible(true);
            stamp.setLong(p,stamp.getLong(p)-16_000);
        }
        Listening.tick();
        Fixture.check(Listening.active()==0 && world.size()==7,"stale clocks silent with 7 descriptors retained");
    }
    private static Object read(Object target,String name) {
        try {
            var type=target instanceof Class<?> c?c:target.getClass();
            var f=type.getDeclaredField(name);f.setAccessible(true);return f.get(target);
        } catch(Exception e){throw new IllegalStateException(e);}
    }
    private static long lastFrame;
    private static java.util.List<long[]> acousticTicks;
    static void traceTicks(boolean start) {
        if (start) {acousticTicks=new java.util.ArrayList<>();Fixture.log("recording trace ticks");}
        else {Fixture.log("traceTicks="+dev.limao.cloudvinyl.Catalog.JSON.toJson(acousticTicks));acousticTicks=null;}
    }
    private static int roomPipe;
    // Only for the synthetic room impulse. Distinguish a drained vanilla
    // queue after a long frame from a clock correction or an effect change.
    static void roomTick(Minecraft mc) {
        long now=System.nanoTime();
        long interval=(now-lastFrame)/1_000_000;
        lastFrame=now;
        if (mc.level==null) return;
        if (acousticTicks!=null && acousticTicks.size()<1000) {
            Object scene=read(Listening.class,"scene");
            acousticTicks.add(new long[]{(Long)read(scene,"lastNanos"),(Integer)read(scene,"reads"),
                (Long)read(scene,"exhaustions"),(Long)read(scene,"rays"),(Long)read(scene,"completed"),interval});
        }
        var world=(Map<?,?>)read(Listening.class,"world");
        if (world.size()!=1) return;
        Object voice=world.values().iterator().next();
        if (((dev.limao.cloudvinyl.music.Track)read(voice,"track")).id()!=900033L) return;
        AudioPipe pipe=(AudioPipe)read(voice,"pipe");
        if (pipe==null) return;
        int id=System.identityHashCode(pipe);
        boolean closed=(boolean)read(pipe,"closed");
        if (roomPipe!=id || interval>=350 || closed) {
            var sound=(SoundInstance)read(voice,"sound");
            Fixture.log("roomTick gap="+interval+" pipe="+id+" closed="+closed+" active="+
                (sound!=null && mc.getSoundManager().isActive(sound))+" base="+read(voice,"base")+
                " position="+position(voice)+" server="+read(voice,"serverOffset")+" backend="+pipe.reverbBackend());
        }
        roomPipe=id;
    }
    static void details() {
        var world=(Map<?,?>)read(Listening.class,"world");
        var out=new java.util.TreeMap<String,Object>();
        out.put("server",CloudClient.catalog.collectorReverb);
        out.put("enabled",Preferences.data.collectorReverb);
        out.put("nativeAcceleration",Preferences.data.nativeAcceleration);
        out.put("strength",Preferences.data.reverbStrength);
        var scene=read(Listening.class,"scene");
        out.put("earSample",read(scene,"nextEar"));
        out.put("ear",read(scene,"ear"));
        out.put("submerged",read(scene,"submerged"));
        out.put("pathTracing",Preferences.data.pathTracing);
        var shared=read(scene,"field");
        if (shared!=null) {
            out.put("fieldRays",read(shared,"paths"));
            out.put("fieldOrder",read(shared,"order"));
        }
        for (String field:new String[]{"building","scans","rays","completed","exhaustions","reads","revision","lastNanos"})
            out.put(field,read(scene,field));
        var channels=new java.util.TreeMap<String,Object>();
        out.put("voices",channels);
        for (var play:world.values()) {
            var pipe=(AudioPipe)read(play,"pipe");
            var audio=read(play,"audio");
            var row=new java.util.TreeMap<String,Object>();
            var p=(net.minecraft.core.BlockPos)read(play,"pos");
            channels.put(String.valueOf(p.getX()),row);
            row.put("id",((dev.limao.cloudvinyl.music.Track)read(play,"track")).id());
            row.put("collector",read(play,"collector"));
            row.put("reason",read(play,"reason"));
            row.put("failed",read(play,"failed"));
            if (pipe==null || audio==null) continue;
            var variant=(dev.limao.cloudvinyl.music.PlaybackPlan.Variant)read(audio,"variant");
            row.put("room",read(pipe,"room"));
            row.put("dsp",read(pipe,"reverb")!=null);
            row.put("backend",pipe.reverbBackend());
            var spatial=read(play,"spatial");
            var sketch=spatial==null?null:read(spatial,"sketch");
            if (sketch!=null) {
                int points=(Integer)read(sketch,"points");
                row.put("pathPoints",java.util.Arrays.copyOf((double[])read(sketch,"path"),3*points));
            }
            row.put("materialRoom",spatial==null?null:read(spatial,"room"));
            row.put("processedSpace",read(pipe,"processedSpace"));
            row.put("sourceSample",spatial==null?0:read(spatial,"nextSource"));
            var path=read(pipe,"path");
            if (path!=null) for (String key:new String[]{"route","loss","reflections","extraMs","steer","x","y","z","first","layers","liquidMetres","absorption","wallMetres","directGain","directHF","returnGain","returnHF","virtualX","virtualY","virtualZ"})
                row.put(key,read(key.equals("directGain")?read(path,"profile"):path,key));
            if (read(play,"sound") instanceof SoundInstance sound) {
                var ear=Minecraft.getInstance().getSoundManager().getListenerTransform().position();
                row.put("located",new double[]{sound.getX(),sound.getY(),sound.getZ()});
                row.put("listener",new double[]{ear.x,ear.y,ear.z});
                row.put("radius",ear.distanceTo(new net.minecraft.world.phys.Vec3(sound.getX(),sound.getY(),sound.getZ())));
                row.put("physical",ear.distanceTo(new net.minecraft.world.phys.Vec3(p.getX()+.5,p.getY()+.5,p.getZ()+.5)));
            }
            row.put("codec",variant.encoding().codec());
            row.put("bitrate",variant.encoding().bitrate());
            row.put("session",System.identityHashCode(audio));
            row.put("window",System.identityHashCode(read(pipe,"window")));
            row.put("cursor",System.identityHashCode(pipe));
            row.put("bytes",pipe.bytesRead());
            row.put("position",position(play));
        }
        var preview=read(Listening.class,"preview");
        if (preview!=null && read(preview,"pipe") instanceof AudioPipe pipe && pipe.bytesRead()>0) {
            var feed=read(read(pipe,"window"),"feed");
            var variant=(dev.limao.cloudvinyl.music.PlaybackPlan.Variant)read(feed,"variant");
            out.put("preview",variant.encoding().label());
            out.put("previewWet",read(read(pipe,"room"),"wet"));
        }
        Fixture.log("details="+dev.limao.cloudvinyl.Catalog.JSON.toJson(out));
    }
    // Independent measurement. Read the total AL queue length, not an assumed
    // page size or the mod's wall clock. A mixer quantum may elapse while we
    // query multiple sources, so bracket the snapshot with the first offset.
    static void heads(Minecraft mc) {
        var engine=read(mc.getSoundManager(),"soundEngine");
        var channels=(Map<?,?>)read(engine,"instanceToChannel");
        var world=(Map<?,?>)read(Listening.class,"world");
        var voices=new java.util.TreeMap<Integer,ChannelAccess.ChannelHandle>();
        for (var play:world.values()) {
            var handle=(ChannelAccess.ChannelHandle)channels.get(read(play,"sound"));
            if (handle!=null) voices.put(((net.minecraft.core.BlockPos)read(play,"pos")).getX(),handle);
        }
        var executor=(java.util.concurrent.Executor)read(engine,"executor");
        java.util.concurrent.CompletableFuture.runAsync(()->{
            if (!org.lwjgl.openal.AL.getCapabilities().AL_SOFT_source_length)
                throw new AssertionError("measurement requires AL_SOFT_source_length");
            for (int attempt=0;attempt<6;attempt++) {
                var results=new java.util.TreeMap<Integer,Object>();
                int first=0,anchor=0;
                for (var e:voices.entrySet()) {
                    var ch=(Channel)read(e.getValue(),"channel");
                    if (ch==null || !(read(ch,"stream") instanceof AudioPipe pipe)) continue;
                    int source=(Integer)read(ch,"source");
                    int offset=alGetSourcei(source,org.lwjgl.openal.AL11.AL_SAMPLE_OFFSET);
                    if (first==0) {first=source;anchor=offset;}
                    int frames=alGetSourcei(source,org.lwjgl.openal.SOFTSourceLength.AL_SAMPLE_LENGTH_SOFT);
                    long sample=(Long)read(pipe,"cursor")-frames+offset;
                    results.put(e.getKey(),Map.of("sample",sample,"rate",(int)pipe.getFormat().getSampleRate(),
                        "queued",frames,"offset",offset,"state",alGetSourcei(source,AL_SOURCE_STATE),
                        "silence",pipe.underrunMs(),"cursor",System.identityHashCode(pipe)));
                }
                if (first!=0 && alGetSourcei(first,org.lwjgl.openal.AL11.AL_SAMPLE_OFFSET)!=anchor) continue;
                if (alGetError()!=AL_NO_ERROR) throw new AssertionError("OpenAL sample query failed");
                Fixture.log("heads="+dev.limao.cloudvinyl.Catalog.JSON.toJson(results));
                return;
            }
            throw new AssertionError("no coherent device snapshot");
        },executor).join();
    }
    static void mix(Minecraft mc) {
        var world=(Map<?,?>)read(Listening.class,"world");
        var groups=(Map<?,?>)read(read(Listening.class,"pool"),"groups");
        var counts=new java.util.TreeMap<Long,Integer>();
        var serials=new java.util.TreeSet<Long>();
        var windows=new java.util.HashSet<Object>();
        var active=new java.util.HashSet<Object>();
        var channels=new java.util.HashSet<Object>();
        var engine=read(mc.getSoundManager(),"soundEngine");
        var open=(Map<?,?>)read(engine,"instanceToChannel");
        int failures=0, ready=0;
        for (var play:world.values()) {
            serials.add((Long)read(play,"serial"));
            if ((boolean)read(play,"failed")) { failures++;Fixture.log("play failure "+read(play,"pos")+" "+read(play,"reason")); }
            var pipe=(AudioPipe)read(play,"pipe");
            var sound=(SoundInstance)read(play,"sound");
            if (sound==null || pipe==null) continue;
            long id=((dev.limao.cloudvinyl.music.Track)read(play,"track")).id();
            counts.merge(id,1,Integer::sum);
            windows.add(read(pipe,"window"));
            active.add(read(play,"audio"));
            if (open.get(sound)!=null) channels.add(open.get(sound));
            if (pipe.bytesRead()>0) ready++;
        }
        var otherStreams=new java.util.ArrayList<String>();
        for (var pair:open.entrySet()) if (pair.getKey() instanceof SoundInstance s && s.getSound()!=null
            && s.getSound().shouldStream() && !channels.contains(pair.getValue())
            && pair.getValue() instanceof ChannelAccess.ChannelHandle handle && !handle.isStopped())
            otherStreams.add(s.getIdentifier().toString());
        Fixture.log("mix tracked="+world.size()+" ready="+ready+" channels="+channels.size()+" feeds="+active.size()
            +" windows="+windows.size()+" pool="+groups.size()+" failed="+failures+" counts="+counts
            +" device="+mc.getSoundManager().getChannelDebugString()+" other="+otherStreams+" serials="+serials);
    }
    private static long position(Object play) {
        try {
            var method=play.getClass().getDeclaredMethod("position");
            method.setAccessible(true);
            return (Long)method.invoke(play);
        } catch(ReflectiveOperationException e) {throw new IllegalStateException(e);}
    }
    static void drop(Minecraft mc,long song,boolean empty) {
        var channels=(Map<?,?>)read(read(mc.getSoundManager(),"soundEngine"),"instanceToChannel");
        var world=(Map<?,?>)read(Listening.class,"world");
        for (Object play:world.values()) {
            if (((dev.limao.cloudvinyl.music.Track)read(play,"track")).id()!=song) continue;
            if (channels.get(read(play,"sound")) instanceof ChannelAccess.ChannelHandle handle && !handle.isStopped()) {
                handle.execute(channel->{
                    channel.stop();
                    if (!empty) return;
                    var pipe=(AudioPipe)read(channel,"stream");
                    pipe.close();
                    try {
                        // Emulate a native stream that died before uploading its first PCM page.
                        var field=AudioPipe.class.getDeclaredField("bytesRead");
                        field.setAccessible(true);
                        field.setLong(pipe,0);
                    } catch (ReflectiveOperationException error) {throw new AssertionError(error);}
                    Fixture.log("empty native voice "+System.identityHashCode(pipe));
                });
                Fixture.log("stopped native voice "+song);
                return;
            }
        }
        throw new IllegalStateException("no live voice for "+song);
    }
    static void clocks(Minecraft mc) {
        var engine=read(mc.getSoundManager(),"soundEngine");
        var channels=(Map<?,?>)read(engine,"instanceToChannel");
        var world=(Map<?,?>)read(Listening.class,"world");
        var server=mc.getSingleplayerServer();
        Fixture.log("paused="+mc.isPaused()+" integrated="+(server!=null)+" frozen="+(server!=null && server.isPaused())+
            " tracked="+world.size()+" voices="+Listening.active());
        for (Object play:world.values()) {
            var pipe=(AudioPipe)read(play,"pipe");
            var handle=(ChannelAccess.ChannelHandle)channels.get(read(play,"sound"));
            var nativeState=new java.util.concurrent.CompletableFuture<String>();
            if (handle!=null && !handle.isStopped()) handle.execute(ch->{
                int id=(Integer)read(ch,"source");
                int state=alGetSourcei(id,AL_SOURCE_STATE);
                nativeState.complete("state="+(state==AL_PAUSED?"paused":state==AL_PLAYING?"playing":"idle")
                    +" sample="+alGetSourcei(id,org.lwjgl.openal.AL11.AL_SAMPLE_OFFSET));
            });
            String snapshot=nativeState.completeOnTimeout("state=none sample=0",handle==null?0:800,
                    java.util.concurrent.TimeUnit.MILLISECONDS).join();
            Fixture.log("clock id="+((dev.limao.cloudvinyl.music.Track)read(play,"track")).id()
                +" pos="+position(play)+" epoch="+System.currentTimeMillis()+" bytes="+(pipe==null?0:pipe.bytesRead())
                +" pipe="+System.identityHashCode(pipe)+" start="+(pipe==null?0:pipe.startMs())+" "+snapshot);
        }
    }
    private static SoundInstance testVoice;
    static void staticSound(Minecraft mc,String category,String kind,boolean relative) {
        if (testVoice!=null) mc.getSoundManager().stop(testVoice);
        if (category.equals("STOP")) {testVoice=null;return;}
        var source=SoundSource.valueOf(category);
        mc.options.getSoundSourceOptionInstance(source).set(.5);
        var event=kind.equals("bee")?SoundEvents.BEE_LOOP:SoundEvents.STONE_BREAK;
        testVoice=new SimpleSoundInstance(event.location(),source,1f,1f,
            net.minecraft.util.RandomSource.create(42),true,0,
            relative?SoundInstance.Attenuation.NONE:SoundInstance.Attenuation.LINEAR,
            .5,-58.38,-2.5,relative);
        mc.getSoundManager().play(testVoice);
    }
    static void staticLevel(Minecraft mc) {
        var engine=read(mc.getSoundManager(),"soundEngine");
        Map<?,?> channels=(Map<?,?>)read(engine,"instanceToChannel");
        var handle=(ChannelAccess.ChannelHandle)channels.get(testVoice);
        if (handle==null) {Fixture.log("no static channel");return;}
        String path=testVoice.getSound().getPath().toString();
        handle.execute(ch->{
            int id=(Integer)read(ch,"source");
            int buf=alGetSourcei(id,AL_BUFFER);
            Fixture.log("static playing="+ch.playing()+" event="+path+
                " active="+DirectionalBass.active()+" relative="+alGetSourcei(id,AL_SOURCE_RELATIVE)+
                " gain="+alGetSourcef(id,AL_GAIN)+" buffer="+buf+
                " channels="+(buf==0?0:alGetBufferi(buf,AL_CHANNELS)));
        });
    }
    static void report(Minecraft mc) {
        var engine=read(mc.getSoundManager(),"soundEngine");
        Map<?,?> channels=(Map<?,?>)read(engine,"instanceToChannel");
        Map<?,?> world=(Map<?,?>)read(Listening.class,"world");
        for (Object play:world.values()) {
            var pipe=(AudioPipe)read(play,"pipe");
            var sound=(SoundInstance)read(play,"sound");
            var handle=(ChannelAccess.ChannelHandle)channels.get(sound);
            if(handle==null||sound==null||pipe==null) {Fixture.log("inactive "+read(play,"pos"));continue;}
            long pos=position(play);
            Fixture.log("sound pos="+read(play,"pos")+" elapsed="+pos+" epoch="+System.currentTimeMillis()+" decoded="+pipe.bytesRead()+" start="+pipe.startMs()+" category="+sound.getSource()+" channels="+pipe.getFormat().getChannels()+" mode="+sound.getAttenuation()
                +" song="+((dev.limao.cloudvinyl.music.Track)read(play,"track")).id()+" gain="+sound.getVolume());
            handle.execute(ch->{
                int id=(Integer)read(ch,"source");
                float[] loc=new float[3]; alGetSourcefv(id,AL_POSITION,loc);
                long device=alcGetContextsDevice(alcGetCurrentContext());
                boolean supported=device!=0 && alcIsExtensionPresent(device,"ALC_SOFT_HRTF");
                int status=supported?alcGetInteger(device,ALC_HRTF_STATUS_SOFT):-1;
                Fixture.log("openal playing="+ch.playing()+" distance="+alGetSourcef(id,AL_MAX_DISTANCE)+" rolloff="+alGetSourcef(id,AL_ROLLOFF_FACTOR)+" gain="+alGetSourcef(id,AL_GAIN)+" location="+java.util.Arrays.toString(loc)
                    +" relative="+alGetSourcei(id,AL_SOURCE_RELATIVE)+" directional="+mc.options.directionalAudio().get()
                    +" hrtf="+(supported&&alcGetInteger(device,ALC_HRTF_SOFT)==ALC_TRUE)+" hrtfStatus="+status);
            });
        }
        Object preview=read(Listening.class,"preview");
        if (preview!=null && read(preview,"pipe") instanceof AudioPipe pipe && pipe.getFormat()!=null) {
            var sound=(SoundInstance)read(preview,"sound");
            Fixture.log("preview channels="+pipe.getFormat().getChannels()+" mixed="+pipe.bytesRead()
                +(sound==null?"":" relative="+sound.isRelative()+" mode="+sound.getAttenuation()));
        }
        Fixture.log("audio active="+Listening.active()+" preview="+Listening.playing());
    }
}
