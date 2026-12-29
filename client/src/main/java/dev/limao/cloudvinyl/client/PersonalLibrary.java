package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.Catalog;
import dev.limao.cloudvinyl.music.Track;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** An account's local library. Only immutable metadata snapshots reach the disk worker. */
final class PersonalLibrary {
    static final int HISTORY_LIMIT=200;
    private static final Logger LOG=LoggerFactory.getLogger("cloudvinyl/library");
    private static final Executor WRITER=Executors.newSingleThreadExecutor(
        Thread.ofVirtual().name("cloudvinyl-library").factory());
    private static final long SAVE_DELAY=600_000_000L;
    enum Source { PREVIEW, JUKEBOX }
    record Visit(Track track,long playedAt,Source source) {}
    private record Snapshot(int version,List<Track> favorites,List<Visit> history) {}

    private final LinkedHashMap<Long,Track> favorites=new LinkedHashMap<>();
    private final LinkedHashMap<Long,Visit> history=new LinkedHashMap<>();
    private final Path path;
    private boolean writable=true;
    private volatile boolean saveFailed;
    private long revision,dirtyAt;
    private CompletableFuture<Void> saving=CompletableFuture.completedFuture(null);
    private String warning="";

    PersonalLibrary(Path directory,UUID profile) {
        path=directory.resolve(profile+".json");
        if (Files.notExists(path)) return;
        try {
            if (!Files.isRegularFile(path) || Files.size(path)>32_000_000) {
                disableWrites();
                return;
            }
            var data=Catalog.JSON.fromJson(Files.readString(path),Snapshot.class);
            if (data==null || data.version()==0) throw new IllegalArgumentException("没有曲库版本");
            if (data.version()!=1) {disableWrites();return;}
            for (var track:data.favorites()) favorites.putIfAbsent(track.id(),track);
            for (var visit:data.history()) {
                if (history.size()>=HISTORY_LIMIT) break;
                if (visit.playedAt()>0 && visit.source()!=null)
                    history.putIfAbsent(visit.track().id(),visit);
            }
        } catch (IOException failure) {
            disableWrites();
        } catch (RuntimeException invalid) {
            favorites.clear();history.clear();
            try {
                // Do not let a damaged file silently disappear on the next autosave.
                Files.move(path,path.resolveSibling(path.getFileName()+".broken-"+System.currentTimeMillis()));
                warning="个人曲库损坏，已在原目录保留备份";
                LOG.warn(warning);
            } catch (IOException failure) { disableWrites(); }
        }
    }
    private void disableWrites() {
        writable=false;
        warning="无法读取个人曲库，本次修改仅在内存中生效";
        LOG.warn(warning);
    }
    String warning() { return saveFailed?"个人曲库写入失败，请检查磁盘空间或目录权限":warning; }
    long revision() { return revision; }
    boolean liked(long id) {return favorites.containsKey(id);}
    int favoriteCount() {return favorites.size();}
    int historyCount() {return history.size();}
    Visit visit(long id) {return history.get(id);}
    List<Track> favorites() {return List.copyOf(favorites.values());}
    List<Track> recent() {return history.values().stream().map(Visit::track).toList();}
    boolean toggle(Track track) {
        boolean added=favorites.remove(track.id())==null;
        if (added) favorites.putFirst(track.id(),track);
        changed();
        return added;
    }
    void heard(Track track,Source source,long now) {
        var last=history.get(track.id());
        // Several copies can become audible together, or exchange a channel as the listener moves.
        if (last!=null && source==Source.JUKEBOX && last.source()==source &&
                now>=last.playedAt() && now-last.playedAt()<12_000) return;
        history.putFirst(track.id(),new Visit(track,now,source));
        if (history.size()>HISTORY_LIMIT) history.pollLastEntry();
        changed();
    }
    void forget(long id) {
        if (history.remove(id)!=null) changed();
    }
    void clearHistory() {
        if (!history.isEmpty()) {history.clear();changed();}
    }
    private void changed() {
        revision++;
        if (dirtyAt==0) dirtyAt=System.nanoTime()+SAVE_DELAY;
    }
    void tick() {
        if (dirtyAt!=0 && System.nanoTime()-dirtyAt>=0 && saving.isDone()) enqueue();
    }
    void flush() {
        if (dirtyAt!=0 || saveFailed) enqueue();
        saving.join();
    }
    private void enqueue() {
        dirtyAt=0;
        if (!writable) return;
        var snapshot=new Snapshot(1,favorites(),List.copyOf(history.values()));
        saving=CompletableFuture.runAsync(()->{
            try {
                Files.createDirectories(path.getParent());
                Path tmp=Files.createTempFile(path.getParent(),"library-", ".tmp");
                try {
                    Files.writeString(tmp,Catalog.JSON.toJson(snapshot)+"\n");
                    try { Files.move(tmp,path,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE); }
                    catch (AtomicMoveNotSupportedException ex) { Files.move(tmp,path,StandardCopyOption.REPLACE_EXISTING); }
                    saveFailed=false;
                } finally { Files.deleteIfExists(tmp); }
            } catch (IOException | RuntimeException failure) {
                if (!saveFailed) LOG.warn("写入个人曲库失败",failure);
                saveFailed=true;
            }
        },WRITER);
    }
}
