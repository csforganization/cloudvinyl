package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.music.*;
import java.util.*;
import java.util.concurrent.*;

/** Render-thread ownership of world streams. Previews never enter this pool. */
final class RecordPool {
    static final long GRACE_MS = 8_000;
    private record Held(boolean collector,long until) {}

    // One metadata lookup per song. One grant per distinct requested tier, and
    // one byte stream per actual rendition, even when two tiers fall back to it.
    private static final class Group {
        final long id;
        final Track custom;
        final Music.Source source=Music.source;
        final Map<Long,Boolean> active=new HashMap<>();
        final LinkedHashMap<Long,Held> suspended=new LinkedHashMap<>(8,.75f,true);
        final Map<Boolean,CompletableFuture<AudioSession>> selections=new HashMap<>();
        final Map<PlaybackPlan.Encoding,AudioSession> sessions=new HashMap<>();
        final Set<PlaybackPlan.Encoding> rejected=new HashSet<>();
        CompletableFuture<PlaybackPlan> plan;
        private volatile boolean closed;
        Group(long id,Track custom) { this.id=id; this.custom=custom; }
        void suspend(long serial,boolean collector,long now) {
            suspended.put(serial,new Held(collector,now+GRACE_MS));
            if (suspended.size()>64) suspended.pollFirstEntry();
        }
        CompletableFuture<AudioSession> select(boolean collector) {
            var existing=selections.get(collector);
            if (existing!=null) return existing;
            if (plan==null) plan=custom==null?Music.async(()->source.plan(id,false)):
                CompletableFuture.completedFuture(CustomMedia.plan(custom,false));
            var task=plan.thenCompose(p->Music.async(()->{
                while (!closed) {
                    var variant=p.select(collector);
                    synchronized (this) {
                        // A different edition may have rejected this profile
                        // while this worker was waiting for its own grant.
                        if (!rejected.contains(variant.encoding())) return session(variant);
                        p.reject(variant.encoding());
                    }
                }
                throw new CancellationException();
            }));
            selections.put(collector,task);
            return task;
        }
        private AudioSession session(PlaybackPlan.Variant variant) {
            if (closed) throw new CancellationException();
            return sessions.computeIfAbsent(variant.encoding(),k->new AudioSession(source,id,variant));
        }
        private static AudioSession resolved(CompletableFuture<AudioSession> f) {
            return f.state()==Future.State.SUCCESS?f.resultNow():null;
        }
        synchronized void reject(AudioSession audio) {
            if (sessions.remove(audio.variant.encoding(),audio)) {
                rejected.add(audio.variant.encoding());
                selections.values().removeIf(f->resolved(f)==audio);
                audio.close();
            }
        }
        // Called exactly once for the failing selection on the client thread.
        // A failed future must not poison the next attempt when another tier
        // or a suspended, out-of-range listener keeps this group alive.
        synchronized boolean failed(boolean collector,AudioSession audio,Throwable cause) {
            var other=selections.get(!collector);
            boolean shared=audio!=null ? other!=null && resolved(other)==audio :
                plan!=null && plan.isCompletedExceptionally() && (other==null || resolved(other)==null) ||
                other!=null && other.state()==Future.State.FAILED && PlaybackRetry.cause(other.exceptionNow())==cause;
            if (audio==null) {
                selections.remove(collector);
                if (shared) selections.remove(!collector);
                plan=null; // the old PlaybackPlan also remembers exceptional grants
            }
            return shared;
        }
        // An unrelated edition must not keep a second, unused connection alive.
        synchronized void trim() {
            if (selections.size()<2 || selections.values().stream().anyMatch(f->!f.isDone())) return;
            var unused=new ArrayList<AudioSession>();
            selections.entrySet().removeIf(e->{
                boolean key=e.getKey();
                if (active.containsValue(key) || suspended.values().stream().anyMatch(v->v.collector()==key))
                    return false;
                var old=resolved(e.getValue());
                if (old!=null) unused.add(old);
                return true;
            });
            for (var old:unused) if (selections.values().stream().noneMatch(f->resolved(f)==old)) {
                sessions.remove(old.variant.encoding(),old);
                old.close();
            }
        }
        synchronized void close() {
            closed=true;
            sessions.values().forEach(AudioSession::close);
            sessions.clear();
            selections.clear();
        }
    }
    private final Map<Long,Group> groups=new LinkedHashMap<>(8,.75f,true);
    private final int capacity;
    RecordPool(int capacity) { this.capacity=capacity; }

    CompletableFuture<AudioSession> acquire(long id,long serial,boolean collector,long now) {
        return acquire(id,null,serial,collector,now);
    }
    CompletableFuture<AudioSession> acquire(Track track,long serial,boolean collector,long now) {
        return acquire(track.id(),track.custom()?track:null,serial,collector,now);
    }
    private CompletableFuture<AudioSession> acquire(long id,Track custom,long serial,boolean collector,long now) {
        expire(now);
        var g=groups.get(id);
        if (g!=null && g.active.isEmpty() && !g.suspended.containsKey(serial)) {
            groups.remove(id);
            g.close();
            g=null;
        }
        if (g==null) {
            if (groups.size()>=capacity) {
                for (var it=groups.values().iterator();it.hasNext();) {
                    var old=it.next();
                    if (old.active.isEmpty()) { old.close(); it.remove(); break; }
                }
            }
            g=new Group(id,custom);
            groups.put(id,g);
        }
        g.active.put(serial,collector);
        g.suspended.remove(serial);
        return g.select(collector);
    }
    void reject(AudioSession audio) {
        var group=groups.get(audio.id);
        if (group!=null) group.reject(audio);
    }
    boolean failed(long id,boolean collector,AudioSession audio,Throwable error) {
        var group=groups.get(id);
        return group!=null && group.failed(collector,audio,PlaybackRetry.cause(error));
    }
    /** Remember still-playing copies even when no native channel was assigned. */
    void observe(long id,long serial,boolean collector,long now) {
        var g=groups.get(id);
        if (g!=null && !g.active.isEmpty() && !g.active.containsKey(serial)) g.suspend(serial,collector,now);
    }
    void release(long id,long serial,boolean temporary,long now) {
        var g=groups.get(id);
        if (g==null) return;
        var collector=g.active.remove(serial);
        if (temporary && collector!=null) g.suspend(serial,collector,now);
        else if (!temporary) g.suspended.remove(serial);
        if (g.active.isEmpty() && g.suspended.isEmpty()) {
            groups.remove(id);
            g.close();
        } else g.trim();
    }
    void expire(long now) {
        groups.values().removeIf(g->{
            g.suspended.values().removeIf(held->held.until()<=now);
            if (!g.active.isEmpty() || !g.suspended.isEmpty()) { g.trim();return false; }
            g.close();
            return true;
        });
        if (groups.size()>capacity) {
            for (var it=groups.values().iterator();it.hasNext() && groups.size()>capacity;) {
                var old=it.next();
                if (old.active.isEmpty()) { old.close();it.remove(); }
            }
        }
    }
    void clear() {
        groups.values().forEach(Group::close);
        groups.clear();
    }
}
