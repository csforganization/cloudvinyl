package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.CloudVinyl;
import dev.limao.cloudvinyl.Jukeboxes;
import dev.limao.cloudvinyl.mixin.*;
import dev.limao.cloudvinyl.music.Track;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.SubtitleOverlay;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.phys.Vec3;
import java.util.*;

/**
 * Uses the game's SubtitleOverlay for grouping, direction, range, text rendering
 * and brightness. No sound is played to refresh a caption. Positions are taken
 * only from already-synchronized playback metadata.
 */
final class RecordCaptions {
    private static final String WORLD="subtitles.cloudvinyl.jukebox", LOCAL="subtitles.cloudvinyl.preview";
    record Cue(Track track, BlockPos pos) {}
    private record Line(SoundInstance source,WeighedSoundEvents event,float range) {}
    private static List<Cue> previous=List.of();
    private static final List<Line> lines=new ArrayList<>();
    private static Vec3 previewAnchor;
    private static long nextPulse, nextCheck;
    private static int lastWidth;
    private static Language lastLanguage;
    private static boolean dirty;

    static boolean hasRows() {return !lines.isEmpty();}
    static void changed() { dirty=true; }
    private static SubtitleOverlay overlay() {
        return ((HudSubtitleAccessor)Minecraft.getInstance().gui.hud).cloudvinyl$subtitleOverlay();
    }

    private static String fit(Font font,String value,int width) {
        if (font.width(value)<=width) return value;
        return font.plainSubstrByWidth(value,Math.max(0,width-font.width("…")))+"…";
    }
    private static Component label(Cue cue) {
        var mc=Minecraft.getInstance();
        Font font=mc.font;
        Track t=cue.track;
        String key=cue.pos==null?LOCAL:WORLD;
        int limit=Math.clamp(mc.getWindow().getGuiScaledWidth()/2,158,250);
        int space=Math.max(56,limit-font.width(Component.translatable(key,"","")));
        int titleSpace=Math.max(space*3/5,space-font.width(t.artist()));
        String title=fit(font,t.title(),titleSpace);
        String artist=fit(font,t.artist(),space-font.width(title));
        // The non-rendered third argument disambiguates IDs whose truncated
        // titles and artists would otherwise collapse into the same vanilla row.
        return Component.translatable(key,title,artist,Long.toString(t.id()));
    }
    static WeighedSoundEvents events(Cue cue) {
        return new WeighedSoundEvents(CloudVinyl.id("stream"),null) {
            private Component text;
            @Override public Component getSubtitle() {
                if (text==null) text=label(cue);
                return text;
            }
        };
    }
    private static boolean owned(Object row) {
        if (!(row instanceof SubtitleRowAccessor accessor) ||
                !(accessor.cloudvinyl$text().getContents() instanceof TranslatableContents t)) return false;
        return WORLD.equals(t.getKey()) || LOCAL.equals(t.getKey());
    }
    private static void removeRows(SubtitleOverlay overlay) {
        var lists=(SubtitleOverlayAccessor)overlay;
        lists.cloudvinyl$subtitles().removeIf(RecordCaptions::owned);
        lists.cloudvinyl$audibleSubtitles().removeIf(RecordCaptions::owned);
    }
    static void clear() {
        if (!previous.isEmpty() || dirty) removeRows(overlay());
        previous=List.of(); lines.clear(); previewAnchor=null;
        dirty=false;nextCheck=nextPulse=0;lastLanguage=null;
    }
    static void tick(Minecraft mc) {
        if (!mc.options.showSubtitles().get() || mc.player==null || mc.isPaused()) {
            if (!previous.isEmpty() || dirty) clear();
            return;
        }
        if (previous.isEmpty() && !dirty && !Listening.hasSources()) return;
        long time=System.nanoTime()/1_000_000L;
        Vec3 listener=mc.getSoundManager().getListenerTransform().position();
        boolean moved=previewAnchor!=null && !previewAnchor.equals(listener);
        if (!dirty && !moved && time<nextCheck) return;
        nextCheck=time+100;
        var current=Listening.captions();
        int width=mc.getWindow().getGuiScaledWidth();
        var language=Language.getInstance();
        var overlay=overlay();
        if (dirty || moved || width!=lastWidth || language!=lastLanguage || !current.equals(previous)) {
            // The game's refresh() adds a position. Remove just our old rows on a
            // topology change, so ejected copies can no longer win nearest-source.
            removeRows(overlay);
            lines.clear();previewAnchor=null;
            for (Cue cue:current) {
                boolean local=cue.pos==null;
                if (local) previewAnchor=listener;
                Vec3 at=local?listener:Vec3.atCenterOf(cue.pos);
                // Only passed to SubtitleOverlay.onPlaySound, never to SoundManager.play.
                var source=SimpleSoundInstance.forJukeboxSong(CloudVinyl.AUDIO,at);
                lines.add(new Line(source,events(cue),local?Float.POSITIVE_INFINITY:Jukeboxes.RANGE));
            }
            previous=current;lastWidth=width;lastLanguage=language;dirty=false;nextPulse=0;
        }
        if (lines.isEmpty() || time<nextPulse) return;
        for (var line:lines) overlay.onPlaySound(line.source,line.event,line.range);
        nextPulse=time+Math.min(1200L,Math.round(1200*mc.options.notificationDisplayTime().get()));
    }
}
