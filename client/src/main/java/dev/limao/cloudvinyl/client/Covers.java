package dev.limao.cloudvinyl.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.limao.cloudvinyl.CloudVinyl;
import dev.limao.cloudvinyl.music.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.*;
import java.util.*;

/** A bounded in-memory texture cache. Only validated NetEase image hosts are allowed. */
final class Covers {
    private static final Map<String,Identifier> cached = new LinkedHashMap<>(64,.75f,true);
    private static final Set<String> pending = new HashSet<>();
    private static final Map<String,Long> failed = new LinkedHashMap<>();
    private static int generation, serial;
    public static Identifier cover(String raw, long seed) {
        return cover(raw,seed,true);
    }
    static Identifier cover(String raw,long seed,boolean allowFetch) {
        var fallback = CloudVinyl.id("textures/gui/sleeve"+Math.floorMod(seed,6)+".png");
        if (!Preferences.data.covers || raw == null || raw.isBlank()) return fallback;
        String url = raw.startsWith("http://") ? "https://"+raw.substring(7) : raw;
        Long retry = failed.get(url);
        if (retry != null && System.nanoTime()-retry < 0) return fallback;
        var present = cached.get(url);
        if (present != null) return present;
        if (!allowFetch || pending.size() >= 4 || !pending.add(url)) return fallback;
        int epoch = generation;
        Music.async(() -> pixels(url)).whenComplete((image, error) -> Minecraft.getInstance().execute(() -> {
            if (epoch != generation) return;
            pending.remove(url);
            if (error != null || image == null) {
                failed.put(url,System.nanoTime()+120_000_000_000L);
                if (failed.size()>256) failed.remove(failed.keySet().iterator().next());
                return;
            }
            failed.remove(url);
            var nativeImage = new NativeImage(128,128,false);
            for (int i=0; i<image.length; i++) nativeImage.setPixel(i%128, i/128, image[i]);
            var manager = Minecraft.getInstance().getTextureManager();
            var key = CloudVinyl.id("cover/"+(++serial));
            manager.register(key, new DynamicTexture(() -> "CloudVinyl cover",nativeImage));
            cached.put(url,key);
            if (cached.size() > 64) manager.release(cached.remove(cached.keySet().iterator().next()));
        }));
        return fallback;
    }
    private static int[] pixels(String url) {
        try (var in = new MemoryCacheImageInputStream(new ByteArrayInputStream(NetEase.image(url)))) {
            var readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) return null;
            var reader = readers.next();
            try {
                reader.setInput(in,true,true);
                int w=reader.getWidth(0), h=reader.getHeight(0);
                if (w < 1 || h < 1 || w > 1024 || h > 1024) return null;
                var img = reader.read(0);
                int[] res = new int[128*128];
                for (int i=0; i<res.length; i++) res[i] = img.getRGB((i%128)*w/128,(i/128)*h/128);
                return res;
            } finally { reader.dispose(); }
        } catch (IOException ex) { return null; }
    }
    static void clear() {
        generation++;
        cached.values().forEach(Minecraft.getInstance().getTextureManager()::release);
        cached.clear(); pending.clear(); failed.clear();
    }
}
