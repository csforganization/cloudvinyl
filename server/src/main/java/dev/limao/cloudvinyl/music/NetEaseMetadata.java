package dev.limao.cloudvinyl.music;

import com.google.gson.*;
import dev.limao.cloudvinyl.music.Music.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/** Anonymous metadata and rights. The dedicated server cannot request media. */
public class NetEaseMetadata implements Music.Source {
    private static final String ORIGIN = "https://music.163.com/";
    @FunctionalInterface interface Transport {
        HttpURLConnection connect(URI uri, int timeout) throws IOException;
    }
    final Transport transport;
    private final RequestCache<Long, Entry> details;
    private final RequestCache<Long, List<Entry>> playlists;
    private final RequestCache<String, List<Entry>> searches;
    private final RequestCache<String, List<Playlist>> recommendations;
    private final RequestCache<String, Query> redirects;
    public NetEaseMetadata() { this(NetEaseMetadata::connect); }
    NetEaseMetadata(Transport transport) { this(transport, System::nanoTime); }
    NetEaseMetadata(Transport transport, LongSupplier clock) {
        this.transport = Objects.requireNonNull(transport);
        details = new RequestCache<>(512, 30, clock);
        searches = new RequestCache<>(32, 60, clock);
        playlists = new RequestCache<>(12, 120, clock);
        recommendations = new RequestCache<>(1, 300, clock);
        redirects = new RequestCache<>(64, 300, clock);
    }
    private volatile long epoch;
    @Override public synchronized void clear() {
        epoch++;
        details.clear(); searches.clear(); playlists.clear(); recommendations.clear(); redirects.clear();
    }
    @Override public void invalidatePage(String query, long playlist) {
        if (playlist!=0) playlists.invalidate(playlist);
        else if (query.isBlank()) recommendations.invalidate("featured");
        else {
            var q = parse(query);
            if (q.playlist()) playlists.invalidate(q.id());
            else if (q.id()!=0) invalidate(q.id());
            else searches.invalidate(q.text());
        }
    }
    @Override public void invalidate(long id) { details.invalidate(id); }
    private static final Pattern SHARE = Pattern.compile(
        "(?i)(?<![A-Za-z0-9_.-])(?:https?://)?(?:[a-z0-9-]+\\.)?music\\.163\\.com/(?:#/|m/)?(song|playlist|discover/toplist)(?:/|\\?[^\\s#]*?\\bid=)([0-9]{1,18})(?![0-9])");
    private static final Pattern SHORT = Pattern.compile("https?://163cn\\.tv/[A-Za-z0-9_-]{1,80}");
    public record Query(boolean playlist, long id, String text) {}
    public static Query parse(String input) {
        String q = input.strip();
        if (q.matches("[0-9]+")) {
            if (q.length() > 18 || Long.parseLong(q) == 0) throw new IllegalArgumentException("请输入有效歌曲 ID");
            return new Query(false, Long.parseLong(q), "");
        }
        var m = SHARE.matcher(q);
        if (m.find()) return new Query(!m.group(1).equalsIgnoreCase("song"), Long.parseLong(m.group(2)), "");
        return new Query(false, 0, q);
    }
    private Query resolve(String input) {
        var m = SHORT.matcher(input);
        if (!m.find()) return parse(input);
        var key = m.group().replace("http://","https://");
        return redirects.get(key, () -> redirect(key));
    }
    private Query redirect(String key) {
        try {
            var c = transport.connect(URI.create(key), 6000);
            try {
                String target = c.getHeaderField("Location");
                if (target != null && parse(target).id() > 0) return parse(target);
            } finally { c.disconnect(); }
        } catch (IOException ignored) {}
        throw new IllegalArgumentException("分享短链无法解析，请粘贴歌曲或歌单原链接");
    }
    static HttpURLConnection connect(URI uri, int timeout) throws IOException {
        HttpURLConnection c = (HttpURLConnection) uri.toURL().openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(5000);
        c.setReadTimeout(timeout);
        c.setUseCaches(false);
        c.setRequestProperty("Referer", ORIGIN);
        c.setRequestProperty("User-Agent", "CloudVinyl/1.0 (Java; Minecraft Fabric)");
        return c;
    }
    static String enc(String text) { return URLEncoder.encode(text, StandardCharsets.UTF_8); }
    JsonObject get(String path) {
        try {
            var c = transport.connect(URI.create(ORIGIN+"api/"+path), 9000);
            try (var input = c.getInputStream()) {
                byte[] bytes = input.readNBytes(8_000_001);
                if (bytes.length > 8_000_000) throw new IOException("size");
                var json = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
                if (number(json,"code",0) != 200) throw new IllegalStateException("网易云暂未开放此内容");
                return json;
            } finally { c.disconnect(); }
        } catch (IOException | JsonParseException e) { throw new IllegalStateException("网易云连接失败，请稍后重试", e); }
    }
    static long number(JsonObject o, String key, long fallback) {
        return o != null && o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsLong() : fallback;
    }
    static String text(JsonObject o, String key) {
        return o != null && o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : "";
    }
    static JsonArray array(JsonObject o, String key) {
        return o != null && o.has(key) && o.get(key).isJsonArray() ? o.getAsJsonArray(key) : new JsonArray();
    }
    public static Entry read(JsonObject song, JsonObject privilege) {
        var artists = array(song, song.has("ar") ? "ar" : "artists");
        var names = new ArrayList<String>();
        for (var artist : artists) names.add(text(artist.getAsJsonObject(), "name"));
        var albumElement = song.get(song.has("al") ? "al" : "album");
        var album = albumElement != null && albumElement.isJsonObject() ? albumElement.getAsJsonObject() : null;
        long id = number(song, "id", 0);
        var track = new Track(id, text(song,"name"), String.join(" / ", names),
            Math.toIntExact(number(song, "dt", number(song,"duration",0))));
        Access access = Access.UNKNOWN;
        if (privilege != null && id == number(privilege, "id", 0)) {
            boolean available = number(privilege,"st",-1) >= 0;
            boolean full = available && number(privilege,"pl",0) > 0;
            var trial = privilege.get("freeTrialPrivilege");
            boolean preview = available && trial != null && trial.isJsonObject() && trial.getAsJsonObject().has("userConsumable")
                && trial.getAsJsonObject().get("userConsumable").isJsonPrimitive()
                && trial.getAsJsonObject().getAsJsonPrimitive("userConsumable").isBoolean()
                && trial.getAsJsonObject().get("userConsumable").getAsBoolean();
            access = full ? Access.FULL : preview ? Access.PREVIEW : Access.NONE;
        }
        return new Entry(track, text(album,"picUrl"), access,
            access==Access.FULL?rates(song,privilege):List.of(128000));
    }
    // pl is the playback ceiling for this listener. maxbr and the existence
    // of a lossless master do not grant permission. A 64 kbps AAC rendition
    // can be available even when the lowest listed MP3 is 128 kbps.
    private static List<Integer> rates(JsonObject song,JsonObject rights) {
        long ceiling=number(rights,"pl",0);
        if (ceiling<=0 || ceiling>Integer.MAX_VALUE) return List.of();
        int max=(int)ceiling;
        var result=new TreeSet<Integer>();
        result.add(max);
        if (max>=64000) result.add(64000);
        if (max>=128000) result.add(128000);
        if (max>=320000) result.add(320000);
        for (String field:List.of("b","l","m","h","sq","hr")) {
            if (!song.has(field) || !song.get(field).isJsonObject()) continue;
            long raw;
            try { raw=number(song.getAsJsonObject(field),"br",0); }
            catch (NumberFormatException bad) { continue; }
            if (raw<=0 || raw>Integer.MAX_VALUE) continue;
            // VBR file averages can differ by a few bits from the tier selector.
            int rate=switch(field) {
                case "sq" -> 999000;
                case "hr" -> 1999000;
                default -> (int)Math.max(1,Math.round(raw/1000.0)*1000);
            };
            if (rate<=max) result.add(rate);
        }
        return List.copyOf(result);
    }
    // Some pages place privileges next to songs, others nest them in a row.
    // They are not guaranteed to have the same order or even the same length.
    private static List<Entry> entries(JsonArray songs, JsonArray... privileges) {
        var byId = new HashMap<Long,JsonObject>();
        for (var group:privileges) for (var item:group) {
            if (!item.isJsonObject()) continue;
            var privilege=item.getAsJsonObject();
            try {
                long id=number(privilege,"id",0);
                if (id>0) byId.putIfAbsent(id,privilege);
            } catch (NumberFormatException ignored) { /* no matching rights */ }
        }
        var output = new ArrayList<Entry>();
        for (var item:songs) {
            try {
                var song=item.getAsJsonObject();
                var privilege=byId.get(number(song,"id",0));
                var embedded=song.get("privilege");
                if (privilege==null && embedded!=null && embedded.isJsonObject()) privilege=embedded.getAsJsonObject();
                try {
                    output.add(read(song,privilege));
                } catch (NumberFormatException malformed) {
                    output.add(read(song,null));
                }
            } catch (RuntimeException ignored) { /* skip a malformed or unavailable row */ }
        }
        return List.copyOf(output);
    }
    @Override public Entry cachedDetail(long id) { return details.peek(id); }
    @Override public Entry detail(long id) {
        if (id <= 0) throw new IllegalArgumentException("请输入有效歌曲 ID");
        return details.get(id, () -> fetchDetail(id));
    }
    private Entry fetchDetail(long id) {
        var json = get("v3/song/detail?c="+enc("[{\"id\":"+id+"}]"));
        var result = entries(array(json,"songs"), array(json,"privileges"));
        if (result.isEmpty() || result.getFirst().track().id() != id) throw new IllegalArgumentException("曲目不存在或已下架");
        return result.getFirst();
    }
    @Override public List<Entry> search(String query) {
        var q = resolve(query);
        if (q.playlist()) return playlist(q.id());
        if (q.id() > 0) return List.of(detail(q.id()));
        if (q.text().isBlank()) return List.of();
        return searches.get(q.text(), () -> {
            var json = get("search/get/web?s="+enc(q.text())+"&type=1&limit=50&offset=0");
            var result=json.getAsJsonObject("result");
            return entries(array(result,"songs"),array(result,"privileges"),array(json,"privileges"));
        });
    }
    @Override public List<Entry> playlist(long id) {
        long session = epoch;
        return playlists.get(id, () -> {
            var json = get("v6/playlist/detail?id="+id+"&n=500&s=0");
            var playlist=json.getAsJsonObject("playlist");
            var tracks = entries(array(playlist,"tracks"), array(json,"privileges"), array(playlist,"privileges"));
            synchronized (this) {
                if (session==epoch) for (var entry : tracks) {
                    if (entry.access()!=Access.UNKNOWN && !entry.cover().isBlank())
                        details.seed(entry.track().id(),entry);
                }
            }
            return tracks;
        });
    }
    @Override public List<Playlist> featured() {
        return recommendations.get("featured", this::loadFeatured);
    }
    private List<Playlist> loadFeatured() {
        var out = new ArrayList<Playlist>();
        for (var entry : array(get("personalized/playlist?limit=30"),"result")) {
            var o = entry.getAsJsonObject();
            out.add(new Playlist(number(o,"id",0), Track.clean(text(o,"name")),text(o,"picUrl"),(int)number(o,"trackCount",0)));
        }
        return List.copyOf(out);
    }
    @Override public Stream open(long id,boolean preview) throws IOException {
        throw new IOException("Playback requires a client");
    }
}
