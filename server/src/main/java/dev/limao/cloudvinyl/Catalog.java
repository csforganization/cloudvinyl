package dev.limao.cloudvinyl;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.limao.cloudvinyl.music.Track;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Items;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/** All writes and game-dependent validation run on the server thread. */
public final class Catalog {
    // Plain identifiers keep configuration and legacy defaults independent of registry bootstrap.
    private static final String R = "minecraft:resin_clump", O = "minecraft:obsidian";
    private static final String I = "minecraft:iron_block", C = "minecraft:copper_block", D = "minecraft:redstone";
    public static final List<String> DEFAULT_BLANK = List.of(R,O,R,O,"minecraft:amethyst_shard",O,R,O,R);
    public static final List<String> DEFAULT_ENGRAVER = List.of(I,"minecraft:diamond",I,C,"minecraft:jukebox",C,D,"minecraft:comparator",D);
    public static final List<String> DEFAULT_BINDER = List.of(I,"minecraft:ender_pearl",I,C,"minecraft:jukebox",C,"minecraft:gold_ingot","minecraft:diamond","minecraft:gold_ingot");
    public static final List<String> DEFAULT_CHANNEL = List.of(C,"minecraft:amethyst_shard",C,"minecraft:comparator","minecraft:jukebox","minecraft:comparator",I,"minecraft:ender_eye",I);
    public static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Gson PRETTY = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static volatile Catalog live = new Catalog();
    private static boolean damaged;
    public static Catalog current() { return live; }
    public static void reset() { live = new Catalog(); damaged = false; }
    public static Path file() { return FabricLoader.getInstance().getConfigDir().resolve("cloudvinyl/server.json"); }

    public long revision;
    // The pre-1.0.2 switch supplies only missing settings for the two old recipes.
    public boolean crafting;
    public Boolean blankCrafting,engraverCrafting;
    public boolean binderCrafting,channelCrafting;
    public List<String> binderRecipe = DEFAULT_BINDER;
    public List<String> channelRecipe = DEFAULT_CHANNEL;
    // Initializers also supply the vanilla-material patterns when an older file omits these keys.
    public List<String> blankRecipe = DEFAULT_BLANK;
    public List<String> engraverRecipe = DEFAULT_ENGRAVER;
    public boolean engraving = true;
    // These govern new station work, independently of the crafting recipes.
    // In particular, older server.json files must opt in as well.
    public boolean allowStandardBinder = false;
    public boolean allowStandardTuner = false;
    public boolean collectorJukebox = true;
    public boolean collectorReverb = true;
    public boolean allowListOnly;
    public Set<Long> allow = new LinkedHashSet<>();
    public Set<Long> deny = new LinkedHashSet<>();
    public Map<Long, Track> natural = new LinkedHashMap<>();
    public Map<Long, Track> collection = new LinkedHashMap<>();
    public Map<Long, List<String>> recipes = new LinkedHashMap<>();
    // Percentages (1.0 is one percent), in the order shown in the settings panel.
    public double[] chances = {1, 1.5, 0.25, 1, 2};
    public static final String[] SOURCES = {"遗迹宝箱", "稀有宝箱", "村庄宝箱", "苦力怕", "图书管理员"};
    public int emeralds = 32;
    public int stock = 1;

    public boolean accepts(long id) { return engraving && id > 0 && !deny.contains(id) && (!allowListOnly || allow.contains(id)); }
    public boolean allowsStandard(boolean tuner) { return tuner ? allowStandardTuner : allowStandardBinder; }

    void explicitRecipes() {
        if (blankCrafting==null) blankCrafting=crafting;
        if (engraverCrafting==null) engraverCrafting=crafting;
        crafting=blankCrafting && engraverCrafting;
    }
    public boolean hasRecipes() {
        return !recipes.isEmpty() || binderCrafting || channelCrafting ||
            BaseRecipe.BLANK.enabled(this) || BaseRecipe.ENGRAVER.enabled(this);
    }
    public void validate() {
        if (allow == null || deny == null || collection == null || natural == null || recipes == null)
            throw new IllegalArgumentException("名单、曲库和配方不能为空值");
        if (chances == null || chances.length != 5 || Arrays.stream(chances).anyMatch(n -> !Double.isFinite(n) || n < 0 || n > 100))
            throw new IllegalArgumentException("概率范围为 0–100%");
        if (emeralds < 1 || emeralds > 64 || stock < 1 || stock > 64) throw new IllegalArgumentException("价格和库存范围为 1–64");
        if (allow.size() + deny.size() > 8192 || allow.stream().anyMatch(x -> x == null || x <= 0) || deny.stream().anyMatch(x -> x == null || x <= 0))
            throw new IllegalArgumentException("名单无效或过长");
        for (var entries : List.of(collection, natural)) {
            if (entries.size() > 512) throw new IllegalArgumentException("曲库最多 512 首");
            entries.forEach((key, track) -> {
                if (key == null || track == null || key != track.id()) throw new IllegalArgumentException("曲库 ID 不匹配");
            });
        }
        var known = new HashMap<List<String>,String>();
        for (var base:BaseRecipe.ALL) base.pattern(this,pattern(base.pattern(this),base.label,known));
        recipes.replaceAll((key, grid) -> {
            if (!collection.containsKey(key)) throw new IllegalArgumentException("请先加入典藏列表");
            return pattern(grid, "典藏 #" + key, known);
        });
        if (JSON.toJson(this).getBytes(StandardCharsets.UTF_8).length > 800000)
            throw new IllegalArgumentException("曲库内容过长，请精简曲目或配方");
    }
    private static List<String> pattern(List<String> grid, String name, Map<List<String>,String> known) {
        if (grid == null || grid.size() != 9) throw new IllegalArgumentException(name + "配方需要九个格子");
        List<String> canonical = grid.stream().map(Catalog::ingredient).toList();
        List<String> shape = VinylRecipe.trim(canonical);
        if (shape.isEmpty()) throw new IllegalArgumentException(name + "配方至少需要一种材料");
        String other = known.putIfAbsent(shape, name);
        if (other != null) throw new IllegalArgumentException(name + "与" + other + "的配方重复");
        return canonical;
    }
    private static String ingredient(String s) {
        if (s == null) throw new IllegalArgumentException("空格请填写空字符串");
        if (s.isBlank()) return "";
        Identifier key = Identifier.tryParse(s);
        if (key == null || s.length() > 160 || !BuiltInRegistries.ITEM.containsKey(key) || BuiltInRegistries.ITEM.getValue(key) == Items.AIR)
            throw new IllegalArgumentException("未知物品 " + s);
        return key.toString();
    }
    public static boolean load() {
        try {
            Path path = file();
            boolean present = Files.exists(path);
            if (present && Files.size(path) > 4_000_000) throw new IllegalArgumentException("配置文件太大");
            Catalog c = present ? PRETTY.fromJson(Files.readString(path), Catalog.class) : new Catalog();
            if (c == null) throw new IllegalArgumentException("配置文件为空");
            // Read old paired settings as a fallback, keeping existing files
            // untouched until the first deliberate edit.
            c.explicitRecipes();
            c.validate();
            c.revision = live.revision + 1;
            if (!present) save(c);
            live = c;
            damaged = false;
            return true;
        } catch (Exception e) {
            damaged = true;
            CloudVinyl.LOG.error("云胶配置读取失败，保留原文件与上次有效配置", e);
            return false;
        }
    }
    public static void change(long revision, Consumer<Catalog> edit) {
        if (damaged) throw new IllegalArgumentException("请先修复 server.json 并执行 /cloudvinyl reload");
        if (revision != live.revision) throw new IllegalArgumentException("配置已更新，请重试");
        Catalog next = JSON.fromJson(JSON.toJson(live), Catalog.class);
        edit.accept(next);
        next.explicitRecipes();
        next.validate();
        next.revision++;
        try { save(next); }
        catch (IOException e) {
            CloudVinyl.LOG.error("无法保存云胶配置", e);
            throw new IllegalArgumentException("保存失败，配置未变更");
        }
        live = next;
    }
    private static void save(Catalog config) throws IOException {
        Path path = file();
        Files.createDirectories(path.getParent());
        Path tmp = Files.createTempFile(path.getParent(), "server-", ".tmp");
        try {
            Files.writeString(tmp, PRETTY.toJson(config) + "\n");
            try { Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException e) { Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(tmp); }
    }
    public boolean sameRecipes(Catalog other) {
        for (var base:BaseRecipe.ALL) {
            boolean active=base.enabled(this);
            if (active!=base.enabled(other) || active && !base.pattern(this).equals(base.pattern(other))) return false;
        }
        return recipes.equals(other.recipes);
    }
    public Catalog publicView() {
        var c = new Catalog();
        c.collection = collection;
        c.recipes = recipes;
        c.crafting = crafting;
        for (var base:BaseRecipe.ALL) {
            boolean enabled=base.enabled(this);
            base.enable(c,enabled);
            if (enabled) base.pattern(c,base.pattern(this));
        }
        c.engraving = engraving;
        c.allowStandardBinder = allowStandardBinder;
        c.allowStandardTuner = allowStandardTuner;
        c.collectorJukebox = collectorJukebox;
        c.collectorReverb = collectorReverb;
        c.revision = revision;
        return c;
    }
}
