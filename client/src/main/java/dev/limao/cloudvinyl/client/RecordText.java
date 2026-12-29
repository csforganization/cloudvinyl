package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.music.Track;
import net.minecraft.client.Minecraft;

/** Fit only the HUD, keeping full metadata in inventories and search indexes. */
public final class RecordText {
    private RecordText() {}
    public static int width() {return Math.max(100,Minecraft.getInstance().getWindow().getGuiScaledWidth()-44);}
    public static String fit(String text,int width) {
        var font=Minecraft.getInstance().font;
        if (font.width(text)<=width) return text;
        return font.plainSubstrByWidth(text,Math.max(1,width-font.width("…")))+"…";
    }
    public static float subtitleY(float center,float rowY,int rows) {
        if (!RecordCaptions.hasRows()) return rowY;
        var mc=Minecraft.getInstance();
        var window=mc.getWindow();
        return rowY-lift(center,window.getGuiScaledWidth(),window.getGuiScaledHeight(),rows,mc.font.lineHeight);
    }
    static int lift(float center,int width,int height,int rows,int lineHeight) {
        // A vanilla caption is right-anchored. Its actual center already
        // includes the widest text, both arrow gutters and the font scaling.
        float left=center*2-width+1;
        if (rows<=0 || left>=width/2f+96) return 0;
        // Bottom row normally sits 35 px from the bottom. Keep its baseline
        // above the action bar (68 px) and leave the topmost line on screen.
        int room=height-35-(rows-1)*(lineHeight+1)-lineHeight;
        return Math.clamp(room,0,47);
    }
    static String playing(Track track,boolean gold,String quality) {
        var font=Minecraft.getInstance().font;
        String suffix=(gold?"  ✦ 典藏版":"  ·  标准版")+"  ·  "+quality;
        int available=width()-font.width("♫    ·  "+suffix);
        int artist=Math.min(font.width(track.artist()),Math.max(24,available*2/5));
        return fit("♫  "+fit(track.title(),available-artist)+"  ·  "+fit(track.artist(),artist)+suffix,width());
    }
}
