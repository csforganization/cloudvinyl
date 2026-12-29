package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.music.Music.Entry;
import java.util.*;

/** One panel's independent playback order. All manipulations are metadata only. */
final class PreviewQueue {
    private final List<Entry> entries=new ArrayList<>();
    private int index=-1;
    private String origin="";
    List<Entry> entries() {return List.copyOf(entries);}
    Entry current() {return index<0?null:entries.get(index);}
    boolean has(int delta) {return index>=0 && index+delta>=0 && index+delta<entries.size();}
    int index() {return index;}
    int size() {return entries.size();}
    String origin() {return origin;}
    int find(long id) {
        for (int i=0;i<entries.size();i++) if (entries.get(i).track().id()==id) return i;
        return -1;
    }
    void begin(List<Entry> songs,Entry start,String title) {
        var unique=new LinkedHashMap<Long,Entry>();
        for (var song:songs) unique.putIfAbsent(song.track().id(),song);
        unique.put(start.track().id(),start);
        entries.clear();
        entries.addAll(unique.values());
        index=entries.indexOf(start);
        origin=title;
    }
    Entry advance(int delta) {
        if (!has(delta)) return null;
        index+=delta;
        return current();
    }
    void update(Entry song) {
        int i=find(song.track().id());
        if (i>=0) entries.set(i,song);
    }
    boolean next(Entry song) {
        if (index<0 || current().track().id()==song.track().id()) return false;
        remove(song.track().id());
        entries.add(index+1,song);
        return true;
    }
    boolean remove(long id) {
        int i=find(id);
        if (i<0 || i==index) return false;
        entries.remove(i);
        if (i<index) index--;
        return true;
    }
    void keepCurrent() {
        if (index<0) return;
        var playing=current();
        entries.clear();
        entries.add(playing);
        index=0;
    }
}
