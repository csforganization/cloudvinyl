package dev.limao.cloudvinyl.music;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** Service seam for an authorized library and for isolated, offline GameTests. */
public final class Music {
    public enum Access { FULL, PREVIEW, NONE, UNKNOWN }
    public record Entry(Track track, String cover, Access access, List<Integer> rates) {
        public Entry { rates=List.copyOf(rates); }
        public Entry(Track track,String cover,Access access) { this(track,cover,access,List.of(128000)); }
    }
    public record Playlist(long id, String title, String cover, int count) {}
    public record Stream(InputStream data, int lengthMs, long bytes, PlaybackPlan.Open range) {
        public Stream(InputStream data,int lengthMs,long bytes) { this(data,lengthMs,bytes,null); }
    }
    /** Only deliberately authored, user-facing messages can be shown for transport errors. */
    public static final class PlaybackError extends IOException {
        public PlaybackError(String message) { super(message); }
    }
    public interface Source {
        Entry detail(long id);
        default Entry cachedDetail(long id) { return null; }
        List<Entry> search(String query);
        List<Entry> playlist(long id);
        List<Playlist> featured();
        default void invalidate(long id) {}
        default void invalidatePage(String query, long playlist) {}
        default void clear() {}
        // Only on a client worker. Local or single-format sources need no negotiation.
        default PlaybackPlan plan(long id, boolean preview) {
            var mp3=new PlaybackPlan.Encoding(PlaybackPlan.Codec.MP3,0,-1,"");
            return new PlaybackPlan(List.of(0), ignored->new PlaybackPlan.Variant(mp3,
                offset->offset==0?open(id,preview):openFrom(id,preview,offset)));
        }
        // Never called on the dedicated server.
        Stream open(long id, boolean preview) throws IOException;
        /** Resume a still-playing reader whose bytes have left the rolling cache.
         * bytes() always describes the whole asset, including the skipped prefix. */
        default Stream openFrom(long id, boolean preview, int offset) throws IOException {
            Stream result=open(id,preview);
            try {
                result.data().skipNBytes(offset);
                return result;
            } catch (IOException | RuntimeException e) {
                result.data().close();
                throw e;
            }
        }
    }
    public static volatile Source source = new NetEaseMetadata();
    private static final Executor WORKERS = Executors.newThreadPerTaskExecutor(
        Thread.ofVirtual().name("cloudvinyl-io-", 0).factory());
    private static final Semaphore SLOTS = new Semaphore(12);
    private record Lookup(Source provider,long id) {}
    private static final java.util.Map<Lookup,CompletableFuture<Entry>> LOOKUPS = new java.util.HashMap<>();

    /** Concurrent players asking about one ID should occupy one worker slot, not one per player. */
    public static synchronized CompletableFuture<Entry> lookup(long id) {
        var key=new Lookup(source,id);
        var task=LOOKUPS.get(key);
        if (task==null) {
            var shared=async(()->key.provider().detail(id));
            LOOKUPS.put(key,shared);
            shared.whenComplete((ignored,err)->{
                synchronized (Music.class) { LOOKUPS.remove(key,shared); }
            });
            task=shared;
        }
        // One caller cancelling or timing out must never cancel other callers.
        return task.copy();
    }
    public static synchronized void clear() {
        LOOKUPS.clear();
        source.clear();
    }

    public static <T> CompletableFuture<T> async(Supplier<T> action) {
        return CompletableFuture.supplyAsync(() -> {
            if (!SLOTS.tryAcquire()) throw new IllegalStateException("曲库繁忙，请稍后重试");
            try { return action.get(); }
            finally { SLOTS.release(); }
        }, WORKERS).orTimeout(20, TimeUnit.SECONDS);
    }
    public static String error(Throwable e) {
        while ((e instanceof CompletionException || e instanceof ExecutionException) && e.getCause() != null) e = e.getCause();
        if (e == null) return "未取得歌曲信息，请重试";
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof TimeoutException || t instanceof java.net.SocketTimeoutException) return "连接超时，请重试";
            if (t instanceof java.net.UnknownHostException || t instanceof java.net.ConnectException) return "无法连接音源，请检查网络";
        }
        if (e instanceof PlaybackError) return e.getMessage();
        if (e instanceof IOException) return "音源连接失败，请稍后重试";
        if (e instanceof IllegalArgumentException || e instanceof IllegalStateException) {
            String message = e.getMessage();
            if (message == null || message.isBlank() || message.length() > 100 || message.contains("://")
                    || message.contains("?") || message.contains("=")) return "曲目暂不可用，请重试";
            return message;
        }
        return "暂时无法连接曲库，请稍后重试";
    }
}
