package dev.limao.cloudvinyl.music;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.Locale;

/** Only durable metadata travels with a disc. No stream URLs, tokens or binary audio. */
public record Track(long id, String title, String artist, int durationMs, AudioRef audio) {
    public Track(long id,String title,String artist,int durationMs) {this(id,title,artist,durationMs,null);}
    public boolean custom() {return audio!=null;}
    public String sourceLabel() {return custom()?audio.origin().label:"网易云音乐";}
    public static final int MAX_MS = 7_200_000;
    public static final Codec<Track> CODEC = RecordCodecBuilder.create(i -> i.group(
        Codec.LONG.validate(id -> id > 0 ? DataResult.success(id) : DataResult.error(() -> "Invalid song ID")).fieldOf("id").forGetter(Track::id),
        Codec.string(1, 160).fieldOf("title").forGetter(Track::title),
        Codec.string(1, 160).fieldOf("artist").forGetter(Track::artist),
        Codec.intRange(1, MAX_MS).fieldOf("duration_ms").forGetter(Track::durationMs),
        AudioRef.CODEC.optionalFieldOf("audio").forGetter(t->java.util.Optional.ofNullable(t.audio()))
    ).apply(i, (id,name,by,ms,a)->new Track(id,name,by,ms,a.orElse(null))));

    public Track {
        if (id <= 0 || durationMs <= 0 || durationMs > MAX_MS) throw new IllegalArgumentException("无效曲目时长或 ID");
        if (audio!=null && (audio.id()!=id || clean(title).equals("—")) ||
                audio==null && AudioRef.reserved(id)) throw new IllegalArgumentException("请填写有效的自定义歌曲名称和编号");
        title = clean(title);
        artist = clean(artist);
    }
    public static String clean(String value) {
        if (value == null || value.isBlank()) return "—";
        String s = value.replaceAll("[\\p{Cntrl}§]", "").strip();
        if (s.isEmpty()) return "—";
        if (s.length() <= 160) return s;
        int end = Character.isHighSurrogate(s.charAt(158)) ? 158 : 159;
        return s.substring(0, end) + "…";
    }
    public static String time(long ms) {
        return String.format(Locale.ROOT, "%02d:%02d", ms / 60000, ms / 1000 % 60);
    }
    public int ticks() { return (durationMs + 49) / 50; }
    public int color() {
        int[] inks = {0x6ED7BB, 0xF18274, 0xFFB64D, 0x7BB4FF, 0xC48BF6, 0xF480AC, 0x95D067, 0xCCC4AC, 0x60DCEB};
        return inks[Math.floorMod(Long.hashCode(id), inks.length)];
    }
}
