package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.*;
import dev.limao.cloudvinyl.music.*;
import net.fabricmc.fabric.api.attachment.v1.AttachmentTarget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundSource;
import java.util.*;

public final class Listening {
    private static final PlaybackClock clock=new PlaybackClock();
    private static final Map<Long,Play> world = new HashMap<>();
    // Serials are unique across dimensions for the lifetime of a connection.
    private static final LinkedHashMap<Long,PlaybackClock.Departure> departures=new LinkedHashMap<>();
    private static final int WORLD_LIMIT=7; // 26.2 has at most eight streams. Leave room for music or preview.
    private static final long PREVIEW_REUSE_MS=20_000;
    private static final RecordPool pool=new RecordPool(WORLD_LIMIT+3); // small handoff reserve
    private static Play preview;
    private static final AcousticScene scene=new AcousticScene(WORLD_LIMIT);
    private static final RoomSampler.World blocks=new RoomSampler.World();
    private static final Play[] collectors=new Play[WORLD_LIMIT];
    // Minecraft drains the tick collector once per frame, including up to
    // ten catch-up ticks. Never submit the same overlay multiple times, and
    // don't keep unrelated mods' geometry alive after a frame or level ends.
    private static java.lang.ref.WeakReference<Object> drawnFrame;
    private static boolean newDebugFrame() {
        var published=mc().getPerTickGizmos();
        if (drawnFrame!=null && drawnFrame.refersTo(published)) return false;
        drawnFrame=new java.lang.ref.WeakReference<>(published);
        return true;
    }
    public static void togglePaths() {
        scene.debug=!scene.debug;
        String suffix=!scene.debug?"off":
            !Preferences.data.pathTracing || !CloudClient.catalog.collectorReverb || !Preferences.data.collectorReverb
                ?"inactive":"on";
        CloudClient.message(Component.translatable("cloudvinyl.debug."+suffix).getString());
    }
    public static void blockChanged(BlockPos pos) {
        scene.changed(pos.getX(),pos.getY(),pos.getZ());
        SpotlightRenderer.changed();
    }
    private static float effectiveStrength() {
        var prefs=Preferences.data;
        return CloudClient.catalog.collectorReverb && prefs.collectorReverb && solo==null
            ? prefs.reverbStrength:0;
    }
    private static void updateAcoustics(long time) {
        var prefs=Preferences.data;
        float strength=effectiveStrength();
        int n=0;
        // Survey while a stream is being obtained. A shared PCM window can be
        // ready synchronously, before a newly opened pipe's first normal tick.
        for (var p:world.values()) if (p.collector && p.wakeAfter<=time && (p.audio!=null || p.loading!=null)) {
            if (strength<=0 || n==WORLD_LIMIT) {
                if (p.appliedStrength>0) {
                    p.spatial.off();
                    if (p.pipe!=null) p.pipe.room(RoomReverb.Profile.DRY,null);
                    p.appliedStrength=0;
                }
            } else {
                collectors[n++]=p;
                scene.add(p.spatial,p.distance);
            }
        }
        if (n==0) {
            scene.update(null,0,0,0,time,false,0,false,0);
            return;
        }
        var player=mc().player;
        if (scene.debug && player.isReducedDebugInfo()) scene.debug=false;
        scene.configure(prefs.acoustics);
        try {
            scene.update(blocks.bind(mc().level),player.getX(),player.getEyeY(),player.getZ(),time,
                player.isUnderWater(),strength,prefs.pathTracing,AcousticScene.SLICE_NS);
        } finally {
            blocks.release();
        }
        if (scene.debug && prefs.pathTracing && newDebugFrame()) {
            AcousticDebug.field(scene.visibleField());
            for (int i=0;i<n;i++) AcousticDebug.draw(collectors[i].spatial);
        }
        for (int i=0;i<n;i++) {
            var p=collectors[i];
            collectors[i]=null;
            if (p.pipe!=null) p.pipe.room(p.spatial.profile,p.spatial.result);
            p.appliedStrength=strength;
        }
    }
    private static Play nearestCollector() {
        if (solo!=null) return null;
        Play nearest=null;
        for (var p:world.values()) if (p.collector && p.sound!=null && p.appliedStrength>0 &&
                p.pipe.processedSpace()!=null && (nearest==null || p.distance<nearest.distance)) nearest=p;
        return nearest;
    }
    static String acousticInfo() {
        var nearest=nearestCollector();
        if (nearest==null) return "本机设置 · F3 + 8 查看声路";
        var profile=nearest.spatial.profile;
        String tail=profile.wet()*profile.pattern().tail()>0?
            "尾音约 "+Math.round(profile.decaySec()*10)/10f+" 秒":"无混响尾音";
        return spaceLabel(nearest,profile.space()).getString()+" · "+routeLabel(nearest).getString()+" · "+tail;
    }
    static String environment() {
        var nearest=nearestCollector();
        if (nearest==null) return "";
        var space=nearest.pipe.processedSpace();
        return space==null?"":spaceLabel(nearest,space).getString()+" · "+routeLabel(nearest).getString();
    }
    private static Component spaceLabel(Play play,RoomReverb.Space heard) {
        String key=play.pipe.path()!=null && heard==scene.ear.space()?scene.ear.environmentKey():heard.key;
        return Component.translatable("cloudvinyl.space."+key);
    }
    private static Component routeLabel(Play p) {
        return Component.translatable("cloudvinyl.route."+p.pipe.routeLabel());
    }
    /** Read-only view for a single targeted jukebox. The server timeline also
     *  exists for muted players and for voices outside the local mixer budget. */
    public record Inspection(Track track,boolean collector,long elapsed,Component state) {}
    public static Inspection inspect(BlockPos pos) {
        var p=world.get(pos.asLong());
        if (p==null || p.stale(now()) || !Objects.equals(currentDimension(),dimension)) return null;
        return new Inspection(p.track,p.collector,Math.clamp(p.timeline(),0L,p.track.durationMs()),localState(p));
    }
    private static Component localState(Play p) {
        if (!Preferences.data.listen) return Component.translatable("cloudvinyl.jade.listen_off");
        if (!recordsAudible()) return Component.translatable("cloudvinyl.jade.muted");
        if (solo!=null) return Component.translatable("cloudvinyl.jade.preview");
        if (clock.paused()) return Component.translatable("cloudvinyl.jade.paused");
        if (p.failed && p.recovery!=null) {
            var failure=p.recovery;
            if (!failure.automatic()) return Component.translatable("cloudvinyl.jade.failed",failure.summary())
                .withStyle(net.minecraft.ChatFormatting.RED);
            return Component.translatable("cloudvinyl.jade.retry",failure.summary(),failure.seconds(now()))
                .withStyle(net.minecraft.ChatFormatting.GOLD);
        }
        if (p.wakeAfter>now()) return Component.translatable("cloudvinyl.jade.voice_retry");
        if (p.sound==null && p.loading==null && p.pipe==null)
            return Component.translatable("cloudvinyl.jade.no_channel");
        if (p.sound==null || p.pipe.stalled() || p.pipe.bytesRead()==0)
            return Component.translatable("cloudvinyl.jade.loading");
        if (!p.collector) return Component.translatable("cloudvinyl.jade.playing");
        if (!CloudClient.catalog.collectorReverb) return Component.translatable("cloudvinyl.jade.server_off");
        if (!Preferences.data.collectorReverb || Preferences.data.reverbStrength<=0)
            return Component.translatable("cloudvinyl.jade.effect_off");
        var scene=p.pipe.processedSpace();
        if (scene==null) return Component.translatable("cloudvinyl.jade.dry");
        var label=spaceLabel(p,scene);
        return Component.translatable("cloudvinyl.jade.reverb",label,Math.round(p.appliedStrength*100),p.pipe.reverbBackend()).append(" · ").append(routeLabel(p));
    }
    // Only the sound thread reads this reference outside the client thread.
    // A world disc can share both the preview's ID and its RECORDS category.
    private static volatile AudioPipe solo;
    public static float channelVolume(net.minecraft.client.sounds.AudioStream stream,float gain) {
        AudioPipe owner=solo;
        return owner==null || stream==owner ? gain : 0f;
    }
    private static void focusPreview(AudioPipe pipe) {
        if (solo==pipe) return;
        solo=pipe;
        // Re-evaluate active channels only on transitions, using the game's
        // current sliders and category gains. Never overwrite user settings.
        mc().getSoundManager().refreshCategoryVolume(SoundSource.MASTER);
    }
    private static void updateFocus() {
        focusPreview(preview!=null && preview.sound!=null && !preview.sound.isStopped()
            && !preview.pipe.blocksResume() && preview.pipe.error()==null && !muted() ? preview.pipe : null);
    }
    private record RecentAudio(AudioSession session,long expiry) {}
    // A quick A -> B -> A sample in the same panel should not fetch A twice.
    // Inactive sessions have no PCM reader or sound channel. Never share a trial
    // grant with a jukebox or retain it after leaving the browser.
    private static final LinkedHashMap<Long,RecentAudio> recent=new LinkedHashMap<>();
    private static void retirePreview() {
        if (preview==null) return;
        if (!preview.failed && !preview.cancelled && !preview.finished && preview.audio!=null &&
                (preview.paused || preview.sound!=null && preview.pipe.bytesRead()>0) && preview.audio.canReplay()) {
            preview.silence();
            var prior=recent.put(preview.track.id(),new RecentAudio(preview.audio,now()+PREVIEW_REUSE_MS));
            if (prior!=null) prior.session.close();
            preview.audio=null;
        } else preview.stop(false);
        preview=null;
    }
    private static void expireRecent() {
        while (!recent.isEmpty() && (recent.size()>2 || now()>=recent.firstEntry().getValue().expiry))
            recent.pollFirstEntry().getValue().session.close();
    }
    private static volatile long deviceGeneration;
    private static String dimension, lastNotice="";
    private static long noticeAt, lastBudget;
    private static int budget=WORLD_LIMIT;
    private static boolean changed;
    public static void soundEngineReloaded() { deviceGeneration++; lastBudget=0; focusPreview(null); }
    private static Minecraft mc() { return Minecraft.getInstance(); }
    private static long now() { return clock.nanos()/1_000_000L; }
    public static void gamePause(boolean paused) {
        if (clock.paused()==paused) return;
        clock.change(paused,System.nanoTime());
        updateFocus();
        if (paused) return;
        // Vanilla may request resume before the end of the frame, while the
        // integrated server is still paused, or skip it when switching screens.
        // Unpause just our channels once the real pause edge has been published.
        for (var p:world.values()) if (p.sound!=null) p.sound.resumeAfterPause();
        if (preview!=null && preview.sound!=null) preview.sound.resumeAfterPause();
    }
    public static void stopCommand(Identifier id,SoundSource source) {
        if (source!=null && source!=SoundSource.RECORDS || id!=null && !id.equals(CloudVinyl.id("stream"))) return;
        if (playing()) stopPreview();
        for (var p:world.values()) p.stop(false);
        world.clear();
        departures.clear();
        scene.clear();
        pool.clear();
        lastBudget=0;
        RecordCaptions.changed();
    }
    private static boolean recordsAudible() { return mc().options.getFinalSoundSourceVolume(SoundSource.RECORDS)>0; }
    private static boolean listens() { return Preferences.data.listen && recordsAudible(); }
    private static void announce(String message) {
        if (now()-noticeAt<1500 && lastNotice.equals(message)) return;
        lastNotice=message;noticeAt=now();
        if (mc().player!=null) mc().player.sendOverlayMessage(Component.literal(message));
    }

    private static final class Play {
        final Track track;
        final BlockPos pos;
        final RecordCaptions.Cue caption;
        final long serial;
        int band;
        final boolean collector;
        private final AcousticScene.Source spatial;
        private float appliedStrength;
        java.util.concurrent.CompletableFuture<AudioSession> loading;
        long lastSync, serverOffset, timelineStart, base, baseAt, origin, elapsed, wakeAfter;
        int duration;
        boolean paused, failed, finished, cancelled, announced, listed, waitingForResume;
        PlaybackRetry recovery;
        long requested, generation;
        double distance;
        String reason="";
        AudioSession audio;
        AudioPipe pipe;
        StreamSound sound;
        Play(Track track, BlockPos pos, long serial, boolean collector) {
            this.collector=collector;
            spatial=collector && pos!=null?new AcousticScene.Source(pos.getX(),pos.getY(),pos.getZ()):null;
            this.track=track;this.pos=pos;this.serial=serial;this.duration=track.durationMs();
            this.caption=new RecordCaptions.Cue(track,pos);
        }
        // Keep the raw heartbeat for timeout and loop detection. Within a run
        // a delayed pulse must not push the estimated start later, including
        // for Jade, muted voices and subsequent mixer assignments.
        void sync(long received,long offset,boolean start) {
            if (start) timelineStart=received-offset;
            else if (stale(received) && sound==null) {
                // The timeout retired this voice. Discard the extrapolation
                // over the gap, but never replay samples already heard.
                timelineStart=received-Math.max(offset,base);
            } else timelineStart=Math.min(timelineStart,received-offset);
            lastSync=received;
            serverOffset=offset;
        }
        long timeline() { return Math.max(0,now()-timelineStart); }
        boolean stale(long time) { return time-lastSync>15_000; }
        void acquire(long time) {
            if (loading!=null || audio!=null) return;
            var pending=loading=pool.acquire(track,serial,collector,time);
            pending.whenComplete((session,error)->mc().execute(()->{
                if (pending!=loading) return;
                loading=null;
                if (error!=null) sourceFailed(error);
                else audio=session;
                changed=true;
            }));
        }
        void start(long offset) { start(offset,clock.nanos()); }
        void start(long offset,long requestedNanos) {
            silence();
            paused=failed=finished=cancelled=false;
            reason="";
            requested=now();
            base=offset;
            baseAt=requestedNanos/1_000_000L;
            if (pos==null) { lastBudget=0;changed=true; }
            if (audio==null) {
                if (pos!=null) { acquire(requested);return; }
                audio=new AudioSession(track.id(),true,track.custom()?CustomMedia.plan(track,true):null);
            }
            var opened=pipe=new AudioPipe(clock);
            if (spatial!=null && appliedStrength>0) opened.room(spatial.profile,spatial.result);
            pipe.prepare(audio,offset,requestedNanos).whenComplete((loaded,err) ->
                mc().execute(() -> {
                    if (pipe!=opened || paused) { opened.close();return; }
                    if (err!=null) {
                        if (PlaybackRetry.cause(err) instanceof PlaybackPlan.Incompatible && fallback(opened)) return;
                        sourceFailed(err);return;
                    }
                    base=loaded.startMs();
                    baseAt=now();
                    duration=loaded.lengthMs();
                    tryChannel();
                }));
        }
        // Only a decoder rejecting a profile before its first sample may
        // fall back. Never splice another codec into an active timeline.
        boolean fallback(AudioPipe rejected) {
            if (audio==null || rejected.window==null) return false;
            var feed=rejected.window.feed;
            if (feed.variant()==null) return false;
            if (pos==null) {
                var plan=feed.plan();
                if (plan==null) return false;
                plan.reject(feed.variant().encoding());
                silence();
                audio.close();
                audio=new AudioSession(track.id(),true,plan);
                start(base);
            } else {
                var failedSession=audio;
                for (var play:world.values()) {
                    if (play.audio==failedSession) {
                        play.silence();
                        play.audio=null;
                    } else if (play.loading!=null && play.loading.state()==java.util.concurrent.Future.State.SUCCESS
                            && play.loading.resultNow()==failedSession) play.loading=null;
                }
                pool.reject(failedSession);
                changed=true;
            }
            return true;
        }
        long queuedAt,retryAt,checkedAt,resumeUntil;
        private int consecutiveLosses;
        private long lostAt=-1;
        // The compact server clock may differ by a frame from our existing
        // mixer cursors. Preserve their relative timing on a local voice loss,
        // unless the drift warrants the same correction as a real sync pulse.
        long restartOffset(long time) {
            long target=Math.max(base,time-timelineStart);
            if (lostAt<0) return target;
            long local=base+Math.max(0,time-lostAt);
            lostAt=-1;
            return PlaybackClock.catchUp(local,target);
        }
        private void tune() {
            if (pos==null || pipe.tuning!=null) return;
            UUID stamp=null;
            if (band==0) {
                // Older servers already send the full channel mark with a
                // tracked jukebox. Never load a chunk to obtain a missing mark.
                var level=mc().level;
                if (level==null) return;
                var chunk=level.getChunkSource().getChunk(pos.getX()>>4,pos.getZ()>>4,
                    net.minecraft.world.level.chunk.status.ChunkStatus.FULL,false);
                if (chunk==null || !(chunk.getBlockEntity(pos,
                        net.minecraft.world.level.chunk.LevelChunk.EntityCreationType.CHECK)
                        instanceof net.minecraft.world.level.block.entity.JukeboxBlockEntity box)) return;
                var mark=((AttachmentTarget)box).getAttached(CollectorJukebox.STAMP);
                if (mark==null || mark.channel().isEmpty()) return;
                stamp=mark.channel().get();
            }
            for (var other:world.values()) {
                if (other==this || other.pipe==null || other.pipe.closed()) continue;
                var peer=other.pipe.tuning;
                if (peer!=null && peer.group.matches(track.id(),band,stamp)) {
                    pipe.tuning=new TunedAudio(peer.group,pipe);
                    return;
                }
            }
            pipe.tuning=new TunedAudio(new TunedAudio.Group(track.id(),band,stamp),pipe);
        }
        void tryChannel() {
            // Vanilla pauses existing sources once. An asynchronous buffer
            // completing later must not submit a new source behind the menu.
            if (clock.paused()) { waitingForResume=true;return; }
            waitingForResume=false;
            if (pipe.error()!=null) { sourceFailed(pipe.error());return; }
            if (pos!=null && (!listens() || stale(now()) || mc().player==null || distance(pos)>Jukeboxes.RANGE)) {
                stop(true);changed=true;return;
            }
            try {
                long at=System.nanoTime();
                origin=clock.at(at)/1_000_000L;
                if (pos!=null) base=pipe.startAt(at);
                elapsed=0;
                generation=deviceGeneration;
                tune();
                var candidate=new StreamSound(pipe,caption);
                RecordCaptions.changed();
                var result=mc().getSoundManager().play(candidate);
                if (result!=SoundEngine.PlayResult.NOT_STARTED) {
                    sound=candidate;
                    if (pos==null) updateFocus();
                    queuedAt=retryAt=0;
                    checkedAt=origin;
                    resumeUntil=0;
                    if (pos!=null && !announced) {
                        announced=true;
                        announce(RecordText.playing(track,collector,audio.variant.encoding().label()));
                    }
                    return;
                }
                // A stopped channel may only be released on the next vanilla sound tick.
                // Keep the ready cursor and give the mixer time to retire the old handle.
                if (retryAt==0) queuedAt=now();
                if (now()-queuedAt<2000) {
                    lastBudget=0;changed=true;
                    retryAt=now()+120;
                } else if (pos!=null) {
                    silence();wakeAfter=now()+1500;
                } else outputFailed("音频通道不可用，请稍后重试");
            } catch (RuntimeException e) { outputFailed("无法启动声音，请检查音频设备"); }
        }
        long position() { return position(now()); }
        private long position(long time) {
            if (sound==null) return base;
            elapsed=Math.max(elapsed,time-origin-pipe.underrunMs()+pipe.adjustmentMs());
            return Math.min(duration,base+elapsed);
        }
        private void sourceFailed(Throwable error) {
            if (pos==null) { fail(Music.error(error));return; }
            long time=now();
            var retry=PlaybackRetry.next(recovery,error,time);
            var broken=audio;
            var window=pipe==null?null:pipe.window;
            boolean shared=pool.failed(track.id(),collector,broken,error);
            boolean resume=broken!=null && broken.retire(window) && retry.automatic();
            int affected=0;
            // Assign one deadline to all copies of the failed rendition, including
            // those without a mixer slot. Leave a healthy independent cursor alone.
            for (var other:world.values()) {
                if (other.track.id()!=track.id() || other.collector!=collector && !shared) continue;
                if (other!=this && (other.failed || other.sound!=null &&
                        other.pipe.error()==null && other.pipe.window.failure==null)) continue;
                other.stop(resume && other.audio==broken);
                other.waitFor(retry);
                affected++;
            }
            changed=true;
            // Never log a signed location or the raw exception text.
            if (retry.failures()<=3 || retry.failures()%5==0) {
                var cause=PlaybackRetry.cause(error);
                CloudVinyl.LOG.warn("唱片 #{} · {} · {} · {} 台 · 第 {} 次失败 · {}",
                    track.id(),broken==null?"获取音源":broken.variant.encoding().label(),
                    cause instanceof Music.PlaybackError?retry.summary():cause.getClass().getSimpleName(),affected,retry.failures(),
                    retry.automatic()?retry.seconds(time)+" 秒后重试":"停止重试");
            }
            if ((retry.failures()==1 || !retry.automatic()) && !clock.paused() && listens() && solo==null)
                announce("云胶唱片 · "+localState(this).getString());
        }
        private void waitFor(PlaybackRetry retry) {
            recovery=retry;
            failed=true;
            reason=retry.reason();
        }
        // A successful grant alone does not mean the audio will play. Keep the
        // backoff through short-lived, repeatedly truncated responses.
        private void recovered() {
            var prior=recovery;
            for (var other:world.values()) if (other.recovery==prior && !other.failed) other.recovery=null;
        }
        private void fail(String why) {
            failed=true;reason=why;
            stop(false);
            CloudVinyl.LOG.info("试听 #{} · {}",track.id(),why);
        }
        private void outputFailed(String why) {
            if (pos!=null) {
                if (pipe!=null && pipe.error()!=null) { sourceFailed(pipe.error());return; }
                // Only this OpenAL voice was lost. Keep the shared response and
                // all other speakers, including when the first upload failed.
                long time=now();
                boolean started=sound!=null && pipe.bytesRead()>0;
                if (started && time-origin>=5000) consecutiveLosses=0;
                silence();
                lostAt=started?time:-1;
                consecutiveLosses++;
                // Retry the first loss in the same assignment pass. Letting
                // the eighth box take this slot would evict a healthy neighbour
                // when the lost voice returns to a full seven-channel bank.
                wakeAfter=consecutiveLosses==1?0:
                    time+(250L << Math.clamp(consecutiveLosses-2,0,5));
                if (!started || consecutiveLosses>1) CloudVinyl.LOG.debug("唱片 #{} · 本机声音通道重试 {}",
                    track.id(),consecutiveLosses);
                changed=true;
                return;
            }
            // Preserve a valid preview only for a local output error. A denied
            // grant, bad response or decode failure still takes the fail path.
            if (audio==null || pipe==null || pipe.error()!=null || !audio.canReplay()) {
                fail(why);
                return;
            }
            silence();
            failed=true;
            requested=now();
            reason=why;
            CloudVinyl.LOG.info("试听 #{} · {}",track.id(),why);
        }
        // Dispose only the mixer cursor. Seeking, pausing and HRTF reload retain the response.
        void silence() {
            waitingForResume=false;
            queuedAt=retryAt=0;
            if (sound!=null) {
                // Local distance checks can stop the mixer several ticks
                // before the server removes this descriptor. Keep the time
                // and position from the same instant, even across two stops.
                baseAt=now();
                base=position(baseAt);
            }
            var previous=pipe;
            pipe=null;
            if (sound!=null) {
                RecordCaptions.changed();
                sound.finish();
                try { mc().getSoundManager().stop(sound); }
                catch (RuntimeException e) { CloudVinyl.LOG.debug("声音通道已关闭"); }
                sound=null;
                if (pos==null) focusPreview(null);
            }
            if (previous!=null) previous.close();
        }
        void stop(boolean temporary) {
            silence();
            if (spatial!=null) {spatial.off();appliedStrength=0;}
            consecutiveLosses=0;
            lostAt=-1;
            wakeAfter=0;
            loading=null;
            if (pos!=null) pool.release(track.id(),serial,temporary,now());
            else if (audio!=null) audio.close();
            audio=null;
        }
        void leave(boolean temporary) {
            stop(temporary);
            if (temporary && base>0) {
                departures.put(serial,new PlaybackClock.Departure(track.id(),band,serverOffset,lastSync,baseAt,base));
                if (departures.size()>2*Jukeboxes.NEARBY) departures.pollFirstEntry();
            }
        }
        boolean ended() {
            if (sound==null) {
                if (waitingForResume || retryAt!=0 && now()>=retryAt) tryChannel();
                return false;
            }
            if (pipe.error()!=null) { sourceFailed(pipe.error());return false; }
            if (position()>=duration) return true;
            if (generation!=deviceGeneration) {
                start(position());
                return false;
            }
            long time=now();
            if (recovery!=null && time-origin>=5000 && pipe.bytesRead()>0 && !pipe.stalled()
                    && !pipe.closed() && mc().getSoundManager().isActive(sound)) recovered();
            // A grant, queued stream or failed decoder does not count as a listen.
            // Keep this flag across seeks, device reloads and temporary channel loss.
            if (!listed && time-origin>=350 && pipe.bytesRead()>0 && !pipe.stalled()
                    && (pos==null ? !muted() : solo==null && listens() && distance<Jukeboxes.RANGE)
                    && mc().getSoundManager().isActive(sound)) {
                listed=true;
                if (Preferences.data.recordHistory) CloudClient.library().heard(track,
                    pos==null?PersonalLibrary.Source.PREVIEW:PersonalLibrary.Source.JUKEBOX,System.currentTimeMillis());
            }
            // Vanilla refills four audio pages from its client tick. If a frame
            // lasts longer than the remaining queue (normally 500–1000 ms),
            // OpenAL releases the drained channel on a subsequent sound tick.
            // A preview can also be stopped explicitly, so only resume previews
            // automatically after a long frame. A playing jukebox has a server
            // timeline and an explicit stop event independent of its mixer voice.
            if (time-checkedAt>=700) resumeUntil=time+1500;
            checkedAt=time;
            if (pipe.closed() || time-origin>1200 && (!mc().getSoundManager().isActive(sound) || pipe.bytesRead()==0)) {
                if (pipe.bytesRead()>0 && position()+1000>=duration) return true;
                if (pos!=null && timeline()>=duration) return true;
                if (pos==null && pipe.bytesRead()>0 && !sound.isStopped() && resumeUntil!=0 && time<resumeUntil) {
                    start(position());
                    return false;
                }
                outputFailed("声音意外停止，请重试");
            }
            return false;
        }
    }
    static void enterLevel(String current) {
        if (Objects.equals(current,dimension) && current!=null) return;
        world.values().forEach(p->p.leave(current!=null));
        world.clear();
        // Same connection, same serial: a rapid return can share the existing
        // response for the usual short grace period. Disconnect always purges it.
        if (current==null) {pool.clear();departures.clear();}
        lastBudget=0;dimension=current;changed=false;nextAssignment=0;
        scene.debug=false;drawnFrame=null;blocks.reset();scene.clear();
        RecordCaptions.changed();
    }
    private static String currentDimension() {
        return mc().level==null?null:mc().level.dimension().identifier().toString();
    }
    public static void receive(Wire.Mix mix) {
        if (mc().player==null || mc().level==null) return;
        String current=currentDimension();
        enterLevel(current);
        // The mixer can keep playing throughout a render stall. Use the local
        // decode time for all positions so a queued pulse cannot rewind them.
        long received=clock.arrival(mix.arrivalNanos(),System.nanoTime())/1_000_000L;
        for (var event:mix.events()) receive(event,current,received);
    }
    private static void receive(Wire.Playback event,String current,long received) {
        var old=world.get(event.pos());
        if (event.ticks()<0) {
            if (event.ticks()!=-2) departures.remove(event.serial());
            if (old!=null && old.serial==event.serial()) {
                old.leave(event.ticks()==-2);
                world.remove(event.pos());
                changed=true;
            }
            return;
        }
        if (event.track()!=null && !current.equals(event.dimension())) return;
        long offset=event.ticks()*50L;
        if (old!=null && old.serial==event.serial()) {
            boolean repeat=event.track()!=null && old.track.id()==event.track().id() &&
                PlaybackClock.newRound(old.serverOffset,old.band,offset,event.band());
            if (repeat) {
                // Full start on the same serial is a server loop boundary. Keep
                // the grant and compressed data, replace only the playback cursor.
                old.silence();
                old.finished=false;
                old.lostAt=-1;
                old.wakeAfter=0;
                old.base=offset;
                old.baseAt=received;
                old.band=event.band();
                changed=true;
            }
            if (old.stale(received)) changed=true;
            old.sync(received,offset,repeat);
            if (!clock.paused() && old.sound!=null && !old.pipe.stalled()) {
                long local=old.position();
                long target=PlaybackClock.catchUp(local,old.timeline());
                if (target>local && target<old.duration) old.start(target);
            }
            return;
        }
        if (event.track()==null || offset>=event.track().durationMs()) return;
        if (old!=null) old.stop(false);
        else if (world.size()>=Jukeboxes.NEARBY) {
            // Legacy servers send unbounded individual events instead of a nearby set.
            var far=Collections.max(world.values(),Comparator.comparingDouble(p->distance(p.pos)));
            if (distance(far.pos)<=distance(BlockPos.of(event.pos()))) return;
            far.stop(true);world.remove(far.pos.asLong());
        }
        var play=new Play(event.track(),BlockPos.of(event.pos()),event.serial(),event.collector());
        play.band=event.band();
        play.sync(received,offset,true);
        var prior=departures.remove(play.serial);
        if (prior!=null) {
            play.base=prior.resume(play.track.id(),play.band,play.duration,received,offset);
            play.baseAt=received;
            play.timelineStart=received-play.base;
        }
        // A late follower must join the current backoff instead of bypassing it.
        for (var other:world.values()) {
            if (other!=old && other.failed && other.recovery!=null && other.collector==play.collector
                    && other.track.id()==play.track.id()) {
                play.waitFor(other.recovery);
                break;
            }
        }
        world.put(event.pos(),play);
        changed=true;
    }
    private static double distance(BlockPos pos) {
        return Math.sqrt(mc().player.distanceToSqr(pos.getX()+.5,pos.getY()+.5,pos.getZ()+.5));
    }
    private static int channels() {
        // Locale.ROOT diagnostic in 26.2: "Sounds: used/max + used/max". Keep a fallback
        // for packs that replace the debug text. No device setting or pool size is changed.
        if (lastBudget!=0 && now()-lastBudget<500) return budget;
        lastBudget=now();
        String info=mc().getSoundManager().getChannelDebugString();
        int plus=info.lastIndexOf('+'), slash=info.lastIndexOf('/');
        if (plus>=0 && slash>plus) {
            try {
                int used=Integer.parseInt(info.substring(plus+1,slash).strip());
                int total=Integer.parseInt(info.substring(slash+1).strip());
                int other=Math.max(0,used-active()-(preview!=null && preview.sound!=null?1:0));
                budget=Math.clamp(total-other-(playing()?1:0),0,WORLD_LIMIT);
                return budget;
            } catch (NumberFormatException ignored) {}
        }
        return budget=WORLD_LIMIT;
    }
    private static long nextAssignment;
    private static boolean audible;
    public static void tick() {
        expireRecent();
        if (preview!=null && !(mc().gui.screen() instanceof PixelScreen)
                && !(mc().gui.screen() instanceof net.minecraft.client.gui.screens.options.SoundOptionsScreen))
            clearPreview();
        if (dimension!=null) enterLevel(mc().player==null?null:currentDimension());
        if (clock.paused()) return;
        if (preview!=null && preview.ended()) {
            preview.stop(false);preview.finished=true;preview.base=preview.duration;
        }
        if (preview!=null) updateFocus();
        if (preview!=null && preview.audio!=null && (preview.paused || preview.failed) &&
                now()-preview.requested>=(preview.failed?PREVIEW_REUSE_MS:120_000)) preview.stop(false);
        if (dimension==null) return;
        long time=now();
        boolean enabled=listens();
        if (enabled!=audible) { audible=enabled;changed=true;lastBudget=0; }
        for (var it=world.values().iterator();it.hasNext();) {
            var p=it.next();
            p.distance=distance(p.pos);
            if (p.failed && p.recovery!=null && p.recovery.ready(time) && enabled &&
                    !p.stale(time) && p.distance<=Jukeboxes.RANGE && p.timeline()<p.duration) {
                p.failed=false;
                p.reason="";
                changed=true;
            }
            if (p.stale(time)) {
                // A later compact clock packet has no track metadata. Keep the
                // bounded descriptor until the server removes or replaces it.
                if (p.audio!=null || p.loading!=null) { p.stop(true);changed=true; }
            } else if ((!enabled || p.distance>Jukeboxes.RANGE) && (p.audio!=null || p.loading!=null)) {
                p.stop(true);changed=true;
            } else {
                if (p.pipe!=null && !p.pipe.closed())
                    p.pipe.window.feed.demand(time,p.pipe.bytesRead()>0);
                if (p.ended()) {
                    // A loop may follow in the next server tick. Keep a bounded
                    // grace window until the server confirms stop or restart.
                    p.stop(true);p.finished=true;changed=true;
                }
            }
        }
        Set<Play> selected=null;
        if (changed || time>=nextAssignment) {
            changed=false;nextAssignment=time+200;
            pool.expire(time);
            if (!departures.isEmpty()) departures.values().removeIf(d->d.expired(time));
            if (enabled && !world.isEmpty()) selected=assignChannels(time);
        }
        if (!world.isEmpty()) updateAcoustics(time);
        else scene.clear();
        // Vanilla queues four pages as soon as play() is called. Publish the
        // wall response first, including for all members of a simultaneous bank.
        // If the sampling slice ran out, defer opening, not the playback clock.
        if (selected!=null) for (var p:selected) {
            if (p.failed || p.audio==null || p.pipe!=null) continue;
            if (p.collector && effectiveStrength()>0 && Preferences.data.pathTracing && p.spatial.result==null) {
                changed=true;continue;
            }
            p.start(p.restartOffset(time),time*1_000_000L);
        }
    }
    static void directPolicyChanged() {
        if (!Preferences.data.directPlayback) {
            for (var play:world.values()) if (play.track.custom() && play.track.audio().direct()) play.stop(false);
            CustomMedia.disableDirect();
        }
        changed=true;
    }
    private static Set<Play> nearest(long time,int limit) {
        var near=new ArrayList<Play>();
        for (var p:world.values()) {
            if (p.track.custom() && p.track.audio().direct() && !Preferences.data.directPlayback) continue;
            if (!p.finished && !p.failed && !p.stale(time) && p.distance<=Jukeboxes.RANGE && p.timeline()<p.duration && p.wakeAfter<=time)
                near.add(p);
        }
        // Small hysteresis keeps the last channel from flapping between equally close boxes.
        near.sort(Comparator.<Play>comparingDouble(p->p.distance-(p.pipe==null?0:1.5)).thenComparingLong(p->p.serial));
        var chosen=new LinkedHashSet<Play>();
        var songs=new HashSet<Long>();
        // In a dense room the nearest copy of each song gets a chance first.
        for (var p:near) if (chosen.size()<limit && songs.add(p.track.id())) chosen.add(p);
        for (var p:near) if (chosen.size()<limit) chosen.add(p);
        return chosen;
    }
    static long showTime() {return now();}
    static long analyze(int run,BeatTrack track,long leadMs) {
        if (run<=0 || world.isEmpty()) return -1;
        for (var play:world.values()) {
            var pipe=play.pipe;
            if (play.band!=run || play.sound==null || pipe==null || pipe.window==null ||
                    pipe.closed() || pipe.stalled() || pipe.bytesRead()==0) continue;
            long position=play.position();
            if (pipe.tuning!=null) position=pipe.tuning.playhead(position);
            position=Math.clamp(position+leadMs,0,Math.max(0,play.duration-1));
            if (pipe.window.analyze(track,position)) return position;
        }
        return -1;
    }
    static boolean hasSources() {return !world.isEmpty() || preview!=null && preview.sound!=null;}
    static List<RecordCaptions.Cue> captions() {
        var result=new ArrayList<RecordCaptions.Cue>(WORLD_LIMIT+1);
        if (Preferences.data.listen && !world.isEmpty()) {
            long time=now();
            // Vanilla notifies hearing accessibility listeners even at zero
            // volume. In that case no grant, decoder or OpenAL source is needed.
            boolean audible=recordsAudible();
            for (var p:audible?world.values():nearest(time,WORLD_LIMIT)) {
                if (p.track.custom() && p.track.audio().direct() && !Preferences.data.directPlayback) continue;
            if (!p.finished && !p.failed && !p.stale(time) && p.distance<=Jukeboxes.RANGE && p.timeline()<p.duration
                        && (!audible || p.sound!=null)) result.add(p.caption);
            }
        }
        if (preview!=null && preview.sound!=null) result.add(preview.caption);
        return result;
    }
    private static Set<Play> assignChannels(long time) {
        var chosen=nearest(time,channels());
        // Acquire any continuing song before detaching its old, farther copy. This
        // prevents a handoff between positions from closing the last shared response.
        for (var p:chosen) if (!p.failed) p.acquire(time);
        for (var p:world.values()) {
            if ((p.audio!=null || p.loading!=null) && !chosen.contains(p) && time>=p.wakeAfter) p.stop(true);
            if (p.audio==null && !p.failed && !p.stale(time) && p.distance<=Jukeboxes.RANGE && p.timeline()<p.duration)
                pool.observe(p.track.id(),p.serial,p.collector,time);
        }
        return chosen;
    }
    public static void toggle(Music.Entry entry) {
        Track track = entry.track();
        boolean retry = selected(track) && failed();
        if (retry && preview.audio!=null && now()-preview.requested<PREVIEW_REUSE_MS &&
                (entry.access()==Music.Access.FULL || entry.access()==Music.Access.PREVIEW && preview.duration<track.durationMs())
                && preview.audio.canReplay()) {
            if (!recordsAudible()) {preview.reason="请调高游戏主音量和唱片机音量";return;}
            preview.start(preview.base);
            return;
        }
        if (!selected(track) || retry || preview.finished || preview.cancelled) {
            retirePreview();
            preview = new Play(track, null, 0,false);
            if (entry.access() == Music.Access.NONE && !retry) {
                preview.fail("网易云暂未提供试听授权");
                return;
            }
            var recentAudio=recent.remove(track.id());
            if (recentAudio!=null) {
                if (now()<recentAudio.expiry && recentAudio.session.canReplay()) preview.audio=recentAudio.session;
                else recentAudio.session.close();
            }
            expireRecent();
        } else if (!preview.paused) {
            if (buffering()) preview.cancelled = true;
            else preview.paused = true;
            if (preview.cancelled) preview.stop(false);
            else { preview.requested=now();preview.silence(); }
            return;
        }
        if (!recordsAudible()) {
            preview.fail("请调高游戏主音量和唱片机音量");
            return;
        }
        preview.start(preview.base);
    }
    public static void seek(float fraction) {
        if (!canSeek()) return;
        long offset = (long)(preview.duration * Math.clamp(fraction, 0f, 0.999f));
        if (preview.paused) preview.base = offset;
        else preview.start(offset);
    }
    public static boolean selected(Track track) { return preview != null && track != null && preview.track.id() == track.id(); }
    static Track current() {return preview==null?null:preview.track;}
    public static boolean playing() { return preview != null && preview.pipe != null && !preview.failed; }
    public static boolean failed() { return preview != null && preview.failed; }
    public static boolean buffering() { return playing() && preview.sound == null; }
    public static boolean canSeek() { return preview != null && (preview.paused || preview.sound != null); }
    public static boolean paused() { return preview != null && preview.paused; }
    public static boolean muted() { return !recordsAudible() || Preferences.data.previewVolume <= 0; }
    public static String control() {
        if (failed()) return "重试";
        if (paused()) return "继续";
        if (buffering()) return "取消";
        if (playing()) return "暂停";
        if (preview != null && preview.finished) return "重播";
        return "试听";
    }
    /** Retained until the next user action. Server notices cannot obscure this line. */
    public static String status() {
        if (preview == null) return "";
        if (failed()) return preview.reason;
        if (preview.cancelled) return preview.reason.isEmpty()?"已取消试听":preview.reason;
        if (preview.finished) return "试听结束";
        if (paused()) return "已暂停";
        if (buffering()) {
            if (preview.retryAt!=0) return "正在等待空闲音频通道…";
            long seconds = (now()-preview.requested)/1000;
            return (preview.pipe.connected() ? "正在缓冲" : preview.track.custom()?"正在读取"+preview.track.sourceLabel():"正在获取播放授权") + (seconds > 0 ? " · "+seconds+" 秒" : "…");
        }
        if (!recordsAudible()) return "游戏主音量或唱片机已静音";
        if (Preferences.data.previewVolume <= 0) return "试听已静音，点击喇叭恢复";
        if (preview.pipe != null && preview.pipe.stalled()) return "网络较慢，正在缓冲…";
        return preview.duration < preview.track.durationMs() ? "正在试听授权片段" : "正在试听";
    }
    public static long position() { return preview == null ? 0 : preview.position(); }
    public static int length() { return preview == null ? 0 : preview.duration; }
    static boolean canStop() {return playing() || paused() || failed();}
    /** Stop the local transport but keep the user's current queue and selection. */
    static void stopPreview() {
        if (!canStop()) return;
        preview.stop(false);
        preview.failed=preview.paused=false;
        preview.cancelled=true;preview.base=0;preview.reason="已停止试听";
        releaseRecent();
    }
    public static void clearPreview() {
        if (preview!=null) preview.stop(false);
        preview=null;
        releaseRecent();
    }
    private static void releaseRecent() {
        recent.values().forEach(p->p.session.close());
        recent.clear();
    }
    public static void clear() { clearPreview(); enterLevel(null); RecordCaptions.clear(); }
    public static long mixedBytes() { return world.values().stream().filter(p->p.pipe!=null).mapToLong(p->p.pipe.bytesRead()).sum(); }
    public static int active() { return (int)world.values().stream().filter(p->p.sound!=null).count(); }
}
