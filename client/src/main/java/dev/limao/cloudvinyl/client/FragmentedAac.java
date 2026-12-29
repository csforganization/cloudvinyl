package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.music.PlaybackPlan.Incompatible;
import java.io.*;
import java.nio.*;
import java.util.*;
import static dev.limao.cloudvinyl.client.AudioIndex.*;

/**
 * Non-encrypted, fragmented ISO-BMFF audio. A zero-sample stsz in an
 * initialization segment is normal. Each moof describes the AAC access
 * units in the following mdat. Read the next header only after consuming
 * this fragment. This works even when the file exceeds the compressed ring.
 */
final class FragmentedAac {
    private static final int MAX_FRAGMENTS=16384;
    private final int id,first,bytes,defaultSize;
    private int indexed;
    // A checkpoint is an absolute packet offset. Key by the point at which
    // the fragment scan began, including an optional preceding sidx.
    private final NavigableMap<Integer,Packets> pages=new TreeMap<>();
    boolean small() {return indexed<=32768 && pages.size()<=1024;}

    FragmentedAac(ByteBuffer movie,ByteBuffer track,int first,long length) {
        if (length<=first || length>MAX_FILE) throw new Incompatible();
        this.first=first;
        bytes=(int)length;
        var header=box(track,"tkhd");
        id=header.getInt(header.get(0)==1?20:12);
        var ext=box(movie,"mvex");
        while (ext.hasRemaining()) {
            int size=ext.getInt(),type=ext.getInt();
            if (size<8) throw new Incompatible();
            var b=take(ext,size-8);
            if (type==tag("trex") && b.getInt(4)==id) {
                if (b.getInt(8)!=1) throw new Incompatible();
                defaultSize=b.getInt(16);
                return;
            }
        }
        throw new Incompatible();
    }

    Packets first(EncodedAudio feed,int offset,EncodedAudio.Resume resume) throws IOException {
        if (offset!=0) {
            // Only a packet previously submitted to the decoder can be
            // selected by the seek table. No scan from byte zero on rewind.
            synchronized (pages) {
                var entry=pages.floorEntry(offset);
                if (entry==null || offset>=entry.getValue().next()) throw new Incompatible();
                return entry.getValue();
            }
        }
        var p=page(feed,first,resume);
        if (p==null) throw new Incompatible();
        return p;
    }

    Packets page(EncodedAudio feed,int start,EncodedAudio.Resume resume) throws IOException {
        if (start==bytes) return null;
        synchronized (pages) {
            var found=pages.get(start);
            if (found!=null) return found;
            if (pages.size()>=MAX_FRAGMENTS) throw new Incompatible();
        }
        // A stalled transfer must not block a playhead in an already indexed
        // fragment. Independent cursors use the same bounded EncodedAudio.
        Packets result;
        try (var in=new DataInputStream(feed.cursor(new EncodedAudio.Mark(0,start,0),resume))) {
            result=read(in,start);
        } catch (IndexOutOfBoundsException | BufferUnderflowException | IllegalArgumentException e) {
            throw new Incompatible();
        }
        if (result==null) return null;
        synchronized (pages) {
            var found=pages.get(start);
            if (found!=null) return found;
            if (result.offsets().length>MAX_PACKETS-indexed) throw new Incompatible();
            indexed+=result.offsets().length;
            pages.put(start,result);
        }
        return result;
    }

    private Packets read(DataInputStream in,int at) throws IOException {
        ByteBuffer moof=null;
        int origin=0;
        for(int i=0;i<128 && at<bytes;i++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            long size=Integer.toUnsignedLong(in.readInt());
            int type=in.readInt(),header=8;
            if (size==1) {size=in.readLong();header=16;}
            else if (size==0) size=bytes-at;
            if (size<header || size>bytes-at) throw new Incompatible();
            int payload=(int)size-header;
            if (type==tag("moof")) {
                if (moof!=null || size>LIMIT) throw new Incompatible();
                origin=at;
                byte[] data=new byte[payload];
                in.readFully(data);
                moof=ByteBuffer.wrap(data);
            } else if (type==tag("mdat")) {
                if (moof==null) throw new Incompatible();
                return packets(moof,origin,at+header,at+(int)size);
            } else if (type==tag("sidx")) {
                if (size>LIMIT) throw new Incompatible();
                byte[] data=new byte[payload];
                in.readFully(data);
                checkIndex(ByteBuffer.wrap(data),at+(int)size);
            } else {
                if (size>LIMIT || type==tag("moov")) throw new Incompatible();
                in.skipNBytes(payload);
            }
            at+=(int)size;
        }
        if (at!=bytes || moof!=null) throw new Incompatible();
        return null;
    }

    // A copy cut exactly between two complete fragments still looks like
    // clean EOF. Check any advertised segment extents against the real file.
    private void checkIndex(ByteBuffer b,int after) {
        int version=b.getInt()>>>24;
        if (version>1) throw new Incompatible();
        b.position(version==0?16:20);
        long gap=version==0?Integer.toUnsignedLong(b.getInt()):b.getLong();
        if (gap<0 || gap>bytes-after) throw new Incompatible();
        long end=after+gap;
        int refs=b.getInt()&0xffff;
        for(int i=0;i<refs;i++) {
            end+=b.getInt()&0x7fffffff;
            if (end>bytes) throw new Incompatible();
            b.getLong();
        }
    }

    private Packets packets(ByteBuffer moof,int origin,int low,int high) {
        int preceding=0;
        while (moof.hasRemaining()) {
            int size=moof.getInt(),type=moof.getInt();
            if (size<8) throw new Incompatible();
            var traf=take(moof,size-8);
            if (type!=tag("traf")) continue;
            var header=box(traf,"tfhd");
            int flags=header.getInt();
            if (header.getInt()!=id) {preceding++;continue;}
            if ((flags&~0x02003b)!=0 || box(traf,"senc",true)!=null) throw new Incompatible();
            // An implicit base on a later track would require following
            // another track's data. Never guess an external data reference.
            if (preceding>0 && (flags&0x020001)==0) throw new Incompatible();
            long base=(flags&1)!=0?header.getLong():origin;
            if (base<0 || base>bytes || (flags&2)!=0 && header.getInt()!=1) throw new Incompatible();
            if ((flags&8)!=0) header.getInt();
            int fixed=(flags&16)!=0?header.getInt():defaultSize;
            if ((flags&32)!=0) header.getInt();
            return runs(traf,base,fixed,low,high);
        }
        throw new Incompatible();
    }

    private Packets runs(ByteBuffer traf,long base,int fixed,int low,int high) {
        int n=0;
        var scan=traf.duplicate();
        while (scan.hasRemaining()) {
            int size=scan.getInt(),type=scan.getInt();
            if (size<8) throw new Incompatible();
            var run=take(scan,size-8);
            if (type!=tag("trun")) continue;
            int count=run.getInt(4);
            if (count<=0 || count>MAX_PACKETS-n) throw new Incompatible();
            n+=count;
        }
        if (n==0 || n>high-low) throw new Incompatible();
        int[] offsets=new int[n],lengths=new int[n];
        int slot=0;
        long cursor=base;
        while (traf.hasRemaining()) {
            int size=traf.getInt(),type=traf.getInt();
            var run=take(traf,size-8);
            if (type!=tag("trun")) continue;
            int flags=run.getInt(),count=run.getInt();
            if ((flags&~0x01000f05)!=0) throw new Incompatible();
            if ((flags&1)!=0) cursor=base+run.getInt();
            if ((flags&4)!=0) run.getInt();
            if (cursor<low || cursor>=high) throw new Incompatible();
            for (int i=0;i<count;i++) {
                if ((flags&256)!=0) run.getInt();
                int len=(flags&512)!=0?run.getInt():fixed;
                if ((flags&1024)!=0) run.getInt();
                if ((flags&2048)!=0) run.getInt();
                if (len<=0 || len>65536 || len>high-cursor) throw new Incompatible();
                offsets[slot]=(int)cursor;
                lengths[slot++]=len;
                cursor+=len;
            }
            if (run.hasRemaining()) throw new Incompatible();
            low=(int)cursor;
        }
        return new Packets(offsets,lengths,high);
    }
}
