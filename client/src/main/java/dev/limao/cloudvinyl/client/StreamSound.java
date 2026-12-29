package dev.limao.cloudvinyl.client;

import com.mojang.blaze3d.audio.Channel;
import dev.limao.cloudvinyl.CloudVinyl;
import net.fabricmc.fabric.api.client.sound.v1.FabricSoundInstance;
import net.minecraft.client.resources.sounds.*;
import net.minecraft.client.sounds.*;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.valueproviders.ConstantFloat;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class StreamSound extends AbstractTickableSoundInstance implements FabricSoundInstance {
    private final AudioPipe pipe;
    private volatile ChannelAccess.ChannelHandle channel;
    private volatile long lastTick;
    private final AtomicBoolean refillPending=new AtomicBoolean();
    private final RecordCaptions.Cue cue;
    // SimpleSoundInstance.forJukeboxSong in 26.2. Minecraft multiplies the base
    // distance by this raw volume, then clamps gain before applying category volume.
    private static final float JUKEBOX_VOLUME=4f;
    private static final int BASE_DISTANCE=16;
    StreamSound(AudioPipe pipe, RecordCaptions.Cue cue) {
        super(CloudVinyl.AUDIO, SoundSource.RECORDS, SoundInstance.createUnseededRandom());
        this.pipe = pipe;
        this.cue=cue;
        BlockPos pos=cue.pos();
        if (pos == null) {
            relative = true;
            attenuation = Attenuation.NONE;
        } else {
            // Keep the source world-relative. Vanilla applies listener rotation, distance
            // and the active device's directional audio (HRTF) to this mono stream.
            relative = false;
            attenuation = Attenuation.LINEAR;
            x = pos.getX()+0.5; y = pos.getY()+0.5; z = pos.getZ()+0.5;
        }
        tick();
    }
    @Override public WeighedSoundEvents resolve(SoundManager manager) {
        // A virtual streaming sound. Fabric provides the PCM directly to the vanilla mixer.
        sound = new Sound(identifier, ConstantFloat.of(1), ConstantFloat.of(1), 1, Sound.Type.FILE,
            true, false, BASE_DISTANCE);
        // Relative sounds have no world location. RecordCaptions anchors their
        // local preview row at the listener, avoiding an arrow towards (0,0,0).
        var events = relative ? new WeighedSoundEvents(identifier, null) : RecordCaptions.events(cue);
        events.addSound(sound);
        return events;
    }
    @Override public CompletableFuture<AudioStream> getAudioStream(SoundBufferLibrary library, Identifier path, boolean loop) {
        return CompletableFuture.completedFuture(pipe);
    }
    @Override public void tick() {
        lastTick=System.nanoTime();
        volume = relative ? Preferences.data.previewVolume : JUKEBOX_VOLUME;
        if (!relative) locate();
    }
    private boolean bent;
    private void locate() {
        var path=pipe.path();
        boolean bend=path!=null && path.steer()>0;
        if (!bend && !bent) return;
        var pos=cue.pos();
        var ear=net.minecraft.client.Minecraft.getInstance().getSoundManager().getListenerTransform().position();
        double ax=pos.getX()+.5-ear.x,ay=pos.getY()+.5-ear.y,az=pos.getZ()+.5-ear.z;
        double r=Math.sqrt(ax*ax+ay*ay+az*az);
        double dx=ax,dy=ay,dz=az;
        if (bend) {
            double px=path.virtualX()-ear.x,py=path.virtualY()-ear.y,pz=path.virtualZ()-ear.z;
            double f=r/Math.max(.05,Math.sqrt(px*px+py*py+pz*pz));
            dx+=(px*f-ax)*path.steer();dy+=(py*f-ay)*path.steer();dz+=(pz*f-az)*path.steer();
        }
        // Change arrival angle smoothly. Project back to the original
        // radius so vanilla distance/volume and source limits still apply.
        dx+=.53*(x-ear.x-dx);dy+=.53*(y-ear.y-dy);dz+=.53*(z-ear.z-dz);
        double size=Math.sqrt(dx*dx+dy*dy+dz*dz);
        if (size<.05 || r<.25 || !bend && Math.abs(dx-ax)+Math.abs(dy-ay)+Math.abs(dz-az)<.015) {
            x=pos.getX()+.5;y=pos.getY()+.5;z=pos.getZ()+.5;bent=false;
        } else {
            x=ear.x+r*dx/size;y=ear.y+r*dy/size;z=ear.z+r*dz/size;bent=true;
        }
    }
    @Override public boolean canStartSilent() { return true; }
    public void bind(ChannelAccess.ChannelHandle handle) {
        channel=handle;
        if (handle!=null) Refill.watch(this);
    }
    void resumeAfterPause() {
        var handle=channel;
        if (handle!=null && !handle.isStopped() && !isStopped() && !pipe.blocksResume()) {
            handle.execute(Channel::unpause);
            Refill.watch(this);
        }
    }
    public void finish() { stop(); pipe.close(); Refill.forget(this); }

    // Vanilla pumps four stream buffers from the game tick. A slow render
    // frame can exhaust all four even when decoded PCM is already available.
    // Keep one delayed check for the entire set of streams. All OpenAL work
    // stays on the vanilla audio thread, and this never calls play/unpause.
    private static final class Refill {
        // Resource jobs can occupy every common-pool worker during a long
        // frame. Never enqueue this deadline behind those jobs. One daemon
        // per active client, no timer jobs while all sources are paused.
        private static final ScheduledThreadPoolExecutor timer=makeTimer();
        private static ScheduledThreadPoolExecutor makeTimer() {
            var timer=new ScheduledThreadPoolExecutor(1,Thread.ofPlatform().daemon()
                .inheritInheritableThreadLocals(false).name("CloudVinyl refill").factory());
            timer.setKeepAliveTime(3,TimeUnit.SECONDS);
            timer.allowCoreThreadTimeOut(true);
            return timer;
        }
        private static final ArrayList<StreamSound> streams=new ArrayList<>(8);
        private static boolean scheduled;
        static synchronized void watch(StreamSound voice) {
            if (!streams.contains(voice)) streams.add(voice);
            if (!scheduled) {
                scheduled=true;
                timer.schedule(Refill::check,48,TimeUnit.MILLISECONDS);
            }
        }
        static synchronized void forget(StreamSound voice) { streams.remove(voice); }
        private static synchronized void check() {
            long now=System.nanoTime();
            boolean fast=false,active=false;
            for (int i=streams.size()-1;i>=0;--i) {
                var voice=streams.get(i);
                if (voice.pipe.closed()) streams.remove(i);
                else if (!voice.pipe.blocksResume()) {
                    active=true;
                    boolean shortQueue=voice.pipe.queue.fast(voice.pipe.responsive(),now);
                    fast|=shortQueue;
                    if (voice.pipe.queue.due(shortQueue,now,voice.lastTick)) voice.refill();
                }
            }
            scheduled=active;
            if (scheduled) timer.schedule(Refill::check,fast?48:120,TimeUnit.MILLISECONDS);
        }
    }
    private void refill() {
        var handle=channel;
        if (handle==null || !refillPending.compareAndSet(false,true)) return;
        try {
            handle.execute(source->{
                try {
                    if (handle==channel && !pipe.blocksResume() && source.playing()) source.updateStream();
                } finally {
                    refillPending.set(false);
                }
            });
        } catch (RejectedExecutionException deviceClosing) {
            // A retiring device must not cancel the other voices' timer.
            refillPending.set(false);
        }
    }
}
