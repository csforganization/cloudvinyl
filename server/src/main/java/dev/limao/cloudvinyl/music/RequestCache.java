package dev.limao.cloudvinyl.music;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/**
 * Small, per-source LRU for immutable public responses only. Threads waiting on the
 * same key join its in-flight call. A slow lookup never holds the lock during I/O.
 */
final class RequestCache<K,V> {
    private record Value<V>(V result, long expires) {}
    private final Map<K,Value<V>> values = new LinkedHashMap<>(16, .75f, true);
    private final Map<K,CompletableFuture<V>> pending = new HashMap<>();
    private final int capacity;
    private final long ttl;
    private final LongSupplier clock;

    RequestCache(int capacity, int seconds, LongSupplier clock) {
        this.capacity = capacity;
        this.ttl = TimeUnit.SECONDS.toNanos(seconds);
        this.clock = clock;
    }

    private void save(K key, V value) {
        values.put(key, new Value<>(value, clock.getAsLong() + ttl));
        if (values.size() > capacity) values.remove(values.keySet().iterator().next());
    }
    synchronized void invalidate(K key) { values.remove(key); }
    synchronized void clear() { values.clear(); pending.clear(); }
    /** Never starts a request or waits for one. Also safe on the client UI thread. */
    synchronized V peek(K key) {
        var cached=values.get(key);
        return cached!=null && clock.getAsLong()-cached.expires<0?cached.result:null;
    }
    synchronized void seed(K key, V data) {
        var old = values.get(key);
        if (!pending.containsKey(key) && (old == null || clock.getAsLong() - old.expires >= 0))
            save(key, data);
    }

    V get(K key, Supplier<V> fetch) {
        CompletableFuture<V> task;
        boolean owner;
        synchronized (this) {
            var cached=peek(key);
            if (cached!=null) return cached;
            task = pending.get(key);
            owner = task == null;
            if (owner) {
                task = new CompletableFuture<>();
                pending.put(key,task);
            }
        }
        if (owner) {
            try {
                var result = Objects.requireNonNull(fetch.get());
                synchronized (this) {
                    // A response from the previous game must not repopulate a cleared cache.
                    if (pending.remove(key,task)) save(key,result);
                }
                task.complete(result);
            } catch (Throwable error) {
                synchronized (this) { pending.remove(key,task); }
                task.completeExceptionally(error);
            }
        }
        try { return task.get(); }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new CancellationException();
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof RuntimeException cause) throw cause;
            if (ex.getCause() instanceof Error cause) throw cause;
            throw new CompletionException(ex.getCause());
        }
    }
}
