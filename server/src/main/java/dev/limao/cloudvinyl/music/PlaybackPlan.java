package dev.limao.cloudvinyl.music;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.IntFunction;

/**
 * One song on one client, scoped to one play. Only try another advertised
 * rate for an incompatible format. A denied grant never authorizes a retry.
 */
public final class PlaybackPlan {
    public enum Codec { MP3, M4A, FLAC, WAV, OGG }
    /** What the provider actually returned. No URL, account or request token. */
    public record Encoding(Codec codec, int bitrate, long size, String fileId) {
        public String label() {
            return codec.name() + (bitrate>0 ? " · "+Math.round(bitrate/1000.0)+" kbps" : "");
        }
    }
    @FunctionalInterface public interface Open { Music.Stream at(int offset) throws IOException; }
    public record Variant(Encoding encoding, Open reader) {}
    public static final class Incompatible extends IllegalStateException {
        public Incompatible() { super("此曲目没有兼容的音频格式，请换一首歌"); }
    }

    private final List<Integer> rates;
    private final IntFunction<Variant> authorize;
    private final Map<Integer,CompletableFuture<Variant>> requests = new ConcurrentHashMap<>();
    private final Map<Encoding,Variant> media=new ConcurrentHashMap<>();
    private final Set<Encoding> incompatible = ConcurrentHashMap.newKeySet();

    /** Ordered from low to high. Preview can use a separate, preferred order. */
    public PlaybackPlan(List<Integer> rates,IntFunction<Variant> authorize) {
        this.rates=List.copyOf(new LinkedHashSet<>(rates));
        this.authorize=authorize;
    }
    private Variant request(int rate) {
        var mine=new CompletableFuture<Variant>();
        var other=requests.putIfAbsent(rate,mine);
        if (other==null) {
            try {
                var candidate=Objects.requireNonNull(authorize.apply(rate));
                // Two different bitrate requests can collapse to the same file.
                // Discard the duplicate grant before opening either response.
                mine.complete(media.computeIfAbsent(candidate.encoding(),k->candidate));
            }
            catch (Throwable e) { mine.completeExceptionally(e); }
        }
        try { return (other==null?mine:other).join(); }
        catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) throw cause;
            if (e.getCause() instanceof Error cause) throw cause;
            throw e;
        }
    }
    /** Blocking. Concurrent callers for the same tier share the one grant check. */
    public Variant select(boolean collector) {
        for (int rate:collector?rates.reversed():rates) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            try {
                var variant=request(rate);
                if (!incompatible.contains(variant.encoding())) return variant;
            } catch (Incompatible ignored) { /* incompatible container or codec, no media GET */ }
        }
        throw new Incompatible();
    }
    /** The container was supported but its profile was rejected before producing PCM. */
    public boolean rejected(Encoding encoding) { return incompatible.contains(encoding); }
    public void reject(Encoding encoding) { incompatible.add(encoding); }
}
