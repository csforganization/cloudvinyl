package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.*;
import net.fabricmc.loader.api.FabricLoader;
import java.io.IOException;
import java.nio.file.*;

public final class Preferences {
    private static final Path PATH = FabricLoader.getInstance().getConfigDir().resolve("cloudvinyl/client.json");
    public static Preferences data = new Preferences();
    public float previewVolume = 0.65f;
    public boolean listen = true, covers = true, recordHistory = true, collectorJukebox = true;
    public boolean collectorReverb = true, nativeAcceleration = true;
    public boolean bassCompensation=true;
    public boolean pathTracing = ClientPlatform.TRACE;
    public float reverbStrength = 0.65f;
    SongFilter songFilter = SongFilter.OFF;
    boolean keepUnknown = true;

    public static void load() {
        if (!Files.exists(PATH)) return;
        try {
            var parsed = Catalog.JSON.fromJson(Files.readString(PATH), Preferences.class);
            if (!Float.isFinite(parsed.previewVolume))
                throw new IllegalArgumentException("音量无效");
            parsed.previewVolume = Math.clamp(parsed.previewVolume, 0f, 1f);
            parsed.reverbStrength = Float.isFinite(parsed.reverbStrength)
                ? Math.clamp(parsed.reverbStrength,0f,1f) : 0.65f;
            if (parsed.songFilter==null) parsed.songFilter=SongFilter.OFF;
            data = parsed;
        } catch (Exception ex) { CloudVinyl.LOG.warn("个人设置读取失败，采用默认设置"); }
    }
    public static void save() {
        try {
            Files.createDirectories(PATH.getParent());
            Files.writeString(PATH, Catalog.JSON.toJson(data)+"\n");
        } catch (IOException ex) { CloudVinyl.LOG.warn("无法写入个人设置", ex); }
    }
}
