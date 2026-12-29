package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.music.Music;
import dev.limao.cloudvinyl.music.Track;
import dev.limao.cloudvinyl.music.PlaybackPlan;
import java.io.*;
import java.util.*;

/**
 * One authorized, demand-driven response. Independent decoder cursors read a rolling
 * window of compressed bytes. The reader sleeps when the decoders have enough data.
 * A range opener is needed only while locating an initial MP4 index.
 */
final class EncodedAudio implements AutoCloseable {
    static final int PAGE = 16384;
    static final int CAPACITY = 8 * 1024 * 1024;
    record Mark(long sample, int offset, int rate) {}
    @FunctionalInterface interface Resume {
        EncodedAudio at(int offset) throws IOException;
    }
    private static final class Evicted extends IOException {}
    private final NavigableMap<Long,Mark> marks = new TreeMap<>();
    // Retain a sparse seek table even after a page is evicted. At most one
    // checkpoint per ten seconds, no compressed bytes or playback URLs.
    private final NavigableMap<Long,Mark> history = new TreeMap<>();
    private final byte[][] pages;
    private final Thread reader;
    /** A complete local copy needs no second compressed ring. Keep the
     * file pinned while cursors read one aligned page on decoder threads. */
    @FunctionalInterface interface Snapshot {
        void read(int offset,byte[] page,int count) throws IOException;
    }
    static abstract class CachedInput extends InputStream {
        abstract Snapshot snapshot();
        abstract AudioIndex checkedIndex();
    }
    private volatile FilePage local;
    private static final class FilePage {
        private final Snapshot source;
        private final byte[] page=new byte[PAGE];
        private final int length;
        private int index=-1;
        FilePage(Snapshot source,int length) {this.source=source;this.length=length;}
        // Lock only this cache during disk I/O. Never block the sound engine,
        // session, queue controls or the networking thread on a file seek.
        synchronized int read(int offset,byte[] dst,int pos,int count) throws IOException {
            if (offset>=length) return -1;
            int slot=offset/PAGE, within=offset%PAGE;
            if (slot!=index) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                int base=offset-within;
                index=-1;
                source.read(base,page,Math.min(PAGE,length-base));
                index=slot;
            }
            int n=Math.min(count,Math.min(length-offset,PAGE-within));
            System.arraycopy(page,within,dst,pos,n);
            return n;
        }
    }
    private int start, end, wanted;
    private long bytes=-1;
    private volatile PlaybackPlan plan;
    private volatile PlaybackPlan.Variant variant;
    private volatile AudioIndex index;
    private volatile PlaybackPlan.Open range;
    InputStream tail(int offset) throws IOException {
        if (local!=null) return cursor(new Mark(0,offset,0));
        var live=range;
        return (live!=null?live:variant.reader()).at(offset).data();
    }
    void indexReady() { range=null; }
    synchronized long byteLength() { return bytes; }
    boolean completeResponse() { synchronized (this) { return eof && bytes>0 && end==bytes; } }
    private volatile int lengthMs;
    private volatile Throwable error;
    // Guarded by the owning AudioSession. Existing readers can drain a
    // different timeline but a new decoder must never reopen this dead input.
    boolean retired;
    private boolean closed,eof;

    EncodedAudio(Music.Source source, long id, boolean preview) {
        this(source, id, preview, CAPACITY);
    }
    EncodedAudio(Music.Source source, long id, boolean preview, int capacity) {
        this(source,id,preview,capacity,0,0,-1,null,null,new AudioIndex());
    }
    EncodedAudio(Music.Source source,long id,boolean preview,PlaybackPlan plan,PlaybackPlan.Variant variant) {
        this(source,id,preview,CAPACITY,0,0,-1,plan,variant,new AudioIndex());
    }
    EncodedAudio(PlaybackPlan.Variant variant,Snapshot snapshot) {
        this.variant=variant;
        index=new AudioIndex();
        pages=new byte[0][];
        reader=null;
        lengthMs=Track.MAX_MS;
        bytes=variant.encoding().size();
        end=Math.toIntExact(bytes);
        local=new FilePage(snapshot,end);
        eof=true;
    }
    private EncodedAudio(Music.Source source,long id,boolean preview,int capacity,
                         int offset,int expectedMs,long expectedBytes,PlaybackPlan plan,
                         PlaybackPlan.Variant variant,AudioIndex index) {
        this.plan=plan;this.variant=variant;this.index=index;
        pages = new byte[capacity/PAGE][];
        int base=offset-offset%PAGE;
        start=end=base;
        reader = Thread.ofVirtual().name("cloudvinyl-stream-"+id)
            .start(() -> load(source,id,preview,base,expectedMs,expectedBytes));
    }
    int lengthMs() { return lengthMs; }
    PlaybackPlan plan() { return plan; }
    PlaybackPlan.Variant variant() { return variant; }
    AudioIndex index() { return index; }
    Throwable error() { return error; }
    synchronized int retained() { return local!=null?Math.min(end,PAGE):end-start; }
    synchronized boolean hasCheckpoints() { return !marks.isEmpty(); }

    synchronized EncodedAudio resume(Music.Source source,long id,boolean preview,int at) {
        var next=new EncodedAudio(source,id,preview,pages.length*PAGE,at,lengthMs,bytes,plan,variant,index);
        synchronized (next) { next.history.putAll(history); }
        return next;
    }
    synchronized boolean covers(int offset) {
        return !closed && error==null && offset>=start
            && (offset<end || !eof && offset-end<pages.length*PAGE/2);
    }
    private void load(Music.Source source, long id, boolean preview,int base,int expectedMs,long expectedBytes) {
        try {
            if (variant==null) {
                if (plan==null) plan=source.plan(id,preview);
                variant=plan.select(false);
            }
            if (Thread.currentThread().isInterrupted()) return;
            try {
                transfer(base,expectedMs,expectedBytes,false);
            } catch (IOException interrupted) {
                // With an identified file and valid byte count, the decoder
                // can remain on the very same frame while queued PCM plays.
                if (preview || interrupted instanceof Music.PlaybackError || !awaitRetry(base)) throw interrupted;
                transfer(end,lengthMs,bytes,true);
            }
        } catch (Exception e) {
            synchronized (this) { if (!closed) error = e; }
        } finally {
            synchronized (this) { range=null; eof = true; notifyAll(); }
        }
    }
    // One retry per partial response. The existing reader sleeps until
    // the game thread reports actual demand. No independent retry timer.
    private static final long IDLE=Long.MAX_VALUE, ARM=Long.MIN_VALUE;
    private volatile long retryAt=IDLE,readDeadline=IDLE;
    private boolean interruptedRead;
    private volatile boolean played;
    void demand(long now,boolean audible) {
        if (audible && !played) played=true;
        if (retryAt>now && readDeadline>now) return;
        synchronized (this) {
            if (closed) return;
            if (readDeadline==ARM) readDeadline=now+2_500;
            else if (readDeadline<=now) {
                // A blocked read may outlast all five seconds of PCM. Only
                // interrupt this feed's virtual reader, never the mixer or a
                // first connection. A resume uses a freshly checked grant.
                readDeadline=IDLE;
                interruptedRead=true;
                reader.interrupt();
            }
            if (retryAt==ARM) retryAt=now+1_000;
            else if (retryAt<=now) { retryAt=IDLE;notifyAll(); }
        }
    }
    private synchronized boolean awaitRetry(int base) throws InterruptedException {
        readDeadline=IDLE;
        if (closed || !played || end<=base || end>=bytes || variant.encoding().fileId().isEmpty()) return false;
        if (interruptedRead) {
            interruptedRead=false;
            Thread.interrupted(); // the deliberate read deadline, not close()
        }
        range=null;
        retryAt=ARM;
        while (!closed && retryAt!=IDLE) wait();
        return !closed;
    }
    private void transfer(int base,int expectedMs,long expectedBytes,boolean continuation)
            throws IOException,InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        // Every byte-range renewal uses the same verified rendition.
        var stream=variant.reader().at(base);
        try (var input = stream.data()) {
            if (stream.lengthMs() <= 0 || stream.lengthMs() > Track.MAX_MS)
                throw new Music.PlaybackError("音源时长无效，请换一首歌");
            if (expectedMs>0 && stream.lengthMs()!=expectedMs ||
                expectedBytes>0 && (continuation || stream.bytes()>0) && stream.bytes()!=expectedBytes)
                throw new Music.PlaybackError("音源发生变化，请重新播放");
            Snapshot snapshot=base==0 && !continuation && input instanceof CachedInput cached?cached.snapshot():null;
            synchronized (this) {
                if (closed) return;
                range=stream.range();
                bytes = stream.bytes();
                if (snapshot!=null) {
                    end=Math.toIntExact(bytes);
                    local=new FilePage(snapshot,end);
                    var checked=((CachedInput)input).checkedIndex();
                    if (checked!=null) index=checked;
                    eof=true;
                }
                lengthMs = stream.lengthMs();
                notifyAll();
                // Retain the existing input's pin until close. A partial file
                // still follows the original demand-driven transfer below.
                if (local!=null) {
                    while (!closed) wait();
                    return;
                }
            }
            byte[] buffer = new byte[PAGE];
            while (true) {
                synchronized (this) {
                    while (!closed && end >= wanted) wait();
                    if (closed) break;
                    if (played && !continuation && end>base && end<bytes && !variant.encoding().fileId().isEmpty())
                        readDeadline=ARM;
                }
                int n = input.read(buffer,0,PAGE-end%PAGE);
                synchronized (this) {
                    readDeadline=IDLE;
                    if (closed) break;
                    if (n < 0) {
                        if (bytes>0 && end<bytes) throw new EOFException("Interrupted audio response");
                        break;
                    }
                    if (end+n > 300_000_000) throw new Music.PlaybackError("音源过大，请换一首歌");
                    if (end-start == pages.length*PAGE) {
                        start += PAGE;
                        while (!marks.isEmpty() && marks.firstEntry().getValue().offset() < start)
                            marks.pollFirstEntry();
                    }
                    int slot = end/PAGE%pages.length;
                    if (pages[slot] == null) pages[slot] = new byte[PAGE];
                    System.arraycopy(buffer,0,pages[slot],end%PAGE,n);
                    end += n;
                    notifyAll();
                    // A read could complete just as the deadline fired. Keep
                    // those bytes and continue from the precise new boundary.
                    if (interruptedRead && end<bytes) throw new InterruptedIOException();
                }
            }
        }
    }
    synchronized int awaitLength() throws Exception {
        while (lengthMs==0 && !closed && !eof) wait();
        if (error instanceof Exception ex) throw ex;
        if (closed || lengthMs==0) throw new InterruptedIOException();
        return lengthMs;
    }
    // Indexed frame boundaries allow backwards seeks and late joins without re-decoding the prefix.
    synchronized void mark(long sample, int offset, int rate) {
        if (offset >= start && offset <= end) {
            long ms=sample*1000/rate;
            var point=new Mark(sample,offset,rate);
            marks.put(ms,point);
            history.putIfAbsent(ms/10000,point);
        }
    }
    synchronized Mark historical(long ms) {
        var entry=history.floorEntry((ms-1000)/10000-1);
        return entry==null?new Mark(0,0,0):entry.getValue();
    }
    synchronized Mark before(long ms) {
        var entry = marks.floorEntry(Math.max(0,ms-1000));
        if (entry != null) return entry.getValue();
        return start==0 ? new Mark(0,0,0) : null;
    }

    private int readAt(int offset,byte[] dst,int pos,int count) throws IOException {
        FilePage page;
        synchronized (this) {
            while (offset >= end && !closed && !eof) {
                wanted = Math.max(wanted,offset+1);
                notifyAll();
                try { wait(); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new InterruptedIOException(); }
            }
            if (closed) throw new InterruptedIOException();
            if (offset < start) throw new Evicted();
            if (offset >= end) {
                if (error != null) throw new IOException(error);
                return -1;
            }
            page=local;
            if (page==null) {
                int size = Math.min(Math.min(end-offset,count),PAGE-offset%PAGE);
                System.arraycopy(pages[offset/PAGE%pages.length],offset%PAGE,dst,pos,size);
                return size;
            }
        }
        return page.read(offset,dst,pos,count);
    }
    InputStream cursor(Mark mark) { return cursor(mark,null); }
    InputStream cursor(Mark mark, Resume resume) {
        return new InputStream() {
            private EncodedAudio current=EncodedAudio.this;
            int at = mark.offset();
            private final byte[] one = new byte[1];
            @Override public int read() throws IOException {
                return read(one,0,1) < 0 ? -1 : one[0]&255;
            }
            @Override public int read(byte[] b, int off, int len) throws IOException {
                if (len==0) return 0;
                int count;
                try { count=current.readAt(at,b,off,len); }
                catch (Evicted lost) {
                    if (resume==null) throw new Music.PlaybackError("已超出缓冲范围，请重新播放");
                    // No encoded-buffer lock is held when entering the session.
                    current=resume.at(at);
                    count=current.readAt(at,b,off,len);
                }
                if (count>0) at+=count;
                return count;
            }
        };
    }
    @Override public synchronized void close() {
        if (closed) return;
        closed = true;range=null;local=null;
        if (reader!=null) reader.interrupt();
        Arrays.fill(pages,null);
        marks.clear();history.clear();
        start=end;
        notifyAll();
    }
}
