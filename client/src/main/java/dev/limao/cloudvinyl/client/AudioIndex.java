package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.music.PlaybackPlan.Incompatible;
import java.io.*;
import java.nio.*;
import java.util.Arrays;
import java.util.TreeMap;

/**
 * Bounded, immutable packet tables shared by independent playheads.
 * Keep only packet offsets, sizes and decoder initialization data. Artwork,
 * text tags, external references and DRM tracks are never decoded.
 */
final class AudioIndex {
    static final int LIMIT=4*1024*1024, MAX_PACKETS=720_000, MAX_FILE=300_000_000;
    record Flac(byte[] header,int start) {}
    record Aac(byte[] config,Packets fixed,FragmentedAac fragments,int delay,int timescale) {}
    record Packets(int[] offsets,int[] sizes,int next) {
        int start(int offset) {
            if (offset==0) return 0;
            int slot=Arrays.binarySearch(offsets,offset);
            if (slot<0) throw new Incompatible();
            return slot;
        }
    }
    private WaveFile wave;
    synchronized WaveFile wave(EncodedAudio media) throws IOException {
        if (wave==null) try (var stream=media.cursor(new EncodedAudio.Mark(0,0,0))) {
            wave=WaveFile.parse(stream);
        }
        return wave;
    }
    private Flac flac;
    private Aac aac;
    // Only populated by the single, full validation pass. A local preview
    // can start in a later fragment without walking every preceding moof.
    private final TreeMap<Long,EncodedAudio.Mark> verified=new TreeMap<>();
    void remember(long sample,int offset,int rate) {
        if (sample<0 || verified.size()>=1024) return;
        long ms=sample*1000/rate;
        if (verified.isEmpty() || ms-verified.lastKey()>=1000)
            verified.put(ms,new EncodedAudio.Mark(sample,offset,rate));
    }
    EncodedAudio.Mark before(long beginMs,EncodedAudio.Mark mark) {
        if (beginMs<1000 || verified.isEmpty()) return mark;
        var entry=verified.floorEntry(beginMs-1000);
        return entry!=null && entry.getValue().sample()>mark.sample()?entry.getValue():mark;
    }
    // Keep at most 256 KiB of primitive packet tables per inspected file.
    // Large or heavily fragmented tracks use the ordinary rolling index.
    AudioIndex reusable() {
        if (aac==null || verified.isEmpty()) return null;
        boolean small=aac.fragments()==null?aac.fixed().offsets().length<=32768:aac.fragments().small();
        return small?this:null;
    }

    // The initial Xing/Info metadata frame is decoded as silence by JLayer.
    // For gapless encoders, the extension gives an additional 12-bit encoder
    // delay and padding. The Layer III synthesis filter then adds 529 samples.
    // Never search arbitrary data or guess a fixed offset for an untagged file.
    static int mp3Lead(byte[] prefix) {
        if (prefix.length<24 || (prefix[0]&255)!=255 || (prefix[1]&0xe6)!=0xe2) return 0;
        int version=(prefix[1]>>3)&3;
        if (version==1 || (prefix[2]&12)==12 || (prefix[2]&0xf0)==0xf0) return 0;
        boolean mono=(prefix[3]&0xc0)==0xc0;
        int side=version==3?(mono?17:32):(mono?9:17);
        int at=4+side;
        if ((prefix[1]&1)==0 && !tag(prefix,at,"Xing") && !tag(prefix,at,"Info")) at+=2;
        if (at+8>prefix.length || !tag(prefix,at,"Xing") && !tag(prefix,at,"Info")) return 0;
        int flags=ByteBuffer.wrap(prefix).getInt(at+4);
        if ((flags&~15)!=0) return 0;
        int frame=version==3?1152:576;
        int encoder=at+8+4*Integer.bitCount(flags&11)+((flags&4)!=0?100:0);
        if (encoder+24>prefix.length || !tag(prefix,encoder,"LAME") &&
                !tag(prefix,encoder,"Lavc") && !tag(prefix,encoder,"Lavf")) return frame;
        int delay=((prefix[encoder+21]&255)<<4)|((prefix[encoder+22]&255)>>>4);
        int padding=((prefix[encoder+22]&15)<<8)|(prefix[encoder+23]&255);
        return delay<=3072 && padding>=529 && padding<=3072?frame+delay+529:frame;
    }
    private static boolean tag(byte[] data,int at,String value) {
        if (at+value.length()>data.length) return false;
        for (int i=0;i<value.length();i++) if (data[at+i]!=value.charAt(i)) return false;
        return true;
    }

    synchronized Flac flac(EncodedAudio media) throws IOException {
        if (flac!=null) return flac;
        try (var in=new DataInputStream(media.cursor(new EncodedAudio.Mark(0,0,0)))) {
            var first=in.readNBytes(42);
            if (first.length!=42 || ByteBuffer.wrap(first).getInt()!=0x664c6143 ||
                    (first[4]&127)!=0 || first[5]!=0 || first[6]!=0 || first[7]!=34) throw new Incompatible();
            boolean last=first[4]<0;
            int offset=42;
            while (!last) {
                int block=in.readInt();
                last=block<0;
                int size=block&0xffffff;
                offset+=size+4;
                if (offset>LIMIT) throw new Incompatible();
                in.skipNBytes(size);
            }
            // Feed jFLAC only STREAMINFO, including on a sparse-index seek.
            first[4]=(byte)128;
            return flac=new Flac(first,offset);
        }
    }
    synchronized Aac aac(EncodedAudio media) throws IOException {
        if (aac!=null) return aac;
        // Fast-start MP4 reads directly from the main response. When the
        // index follows mdat, request only the tail, not the whole media.
        DataInputStream input=new DataInputStream(media.cursor(new EncodedAudio.Mark(0,0,0)));
        try {
            long offset=0;
            boolean tail=false;
            for (int i=0;i<64;i++) {
                long size=Integer.toUnsignedLong(input.readInt());
                int type=input.readInt(), header=8;
                if (size==1) { size=input.readLong();header=16; }
                if (size<header || size>MAX_FILE-offset) throw new Incompatible();
                offset+=size;
                if (type==0x6d6f6f76) { // moov
                    if (size>LIMIT) throw new Incompatible();
                    byte[] bytes=input.readNBytes((int)size-header);
                    if (bytes.length!=size-header) throw new EOFException();
                    return aac=parse(ByteBuffer.wrap(bytes),(int)offset,media.byteLength());
                }
                if (type==0x6d646174 && size>128*1024 && !tail) { // mdat
                    input.close();
                    input=new DataInputStream(media.tail((int)offset));
                    tail=true;
                } else {
                    if (size>LIMIT) throw new Incompatible();
                    input.skipNBytes(size-header);
                }
            }
            throw new Incompatible();
        } catch (EOFException e) {
            if (!media.completeResponse()) throw e;
            throw new Incompatible();
        } catch (BufferUnderflowException | IndexOutOfBoundsException | IllegalArgumentException e) {
            throw new Incompatible();
        } finally { media.indexReady();input.close(); }
    }
    static ByteBuffer take(ByteBuffer input,int length) {
        if (length<0 || length>input.remaining()) throw new Incompatible();
        var slice=input.slice(input.position(),length);
        input.position(input.position()+length);
        return slice;
    }
    static int tag(String word) {
        return word.charAt(0)<<24 | word.charAt(1)<<16 | word.charAt(2)<<8 | word.charAt(3);
    }
    static ByteBuffer box(ByteBuffer parent,String name,boolean optional) {
        var boxes=parent.duplicate();
        int wanted=tag(name);
        while (boxes.hasRemaining()) {
            int length=boxes.getInt();
            int type=boxes.getInt();
            if (length<8) throw new Incompatible();
            var data=take(boxes,length-8);
            if (type==wanted) return data;
        }
        if (optional) return null;
        throw new Incompatible();
    }
    static ByteBuffer box(ByteBuffer parent,String name) { return box(parent,name,false); }
    private static ByteBuffer descriptor(ByteBuffer parent,int tag) {
        if ((parent.get()&255)!=tag) throw new Incompatible();
        int length=0;
        for (int i=0;i<4;i++) {
            byte b=parent.get();
            length=(length<<7)+(b&127);
            if (b>=0) return take(parent,length);
        }
        throw new Incompatible();
    }
    private static byte[] config(ByteBuffer table) {
        var desc=box(table,"stsd");
        desc.position(4);
        if (desc.getInt()!=1) throw new Incompatible();
        var sample=box(desc,"mp4a");
        if (sample.getShort(8)!=0) throw new Incompatible();
        sample.position(28);
        if (box(sample,"sinf",true)!=null) throw new Incompatible();
        var esds=box(sample,"esds");
        esds.position(4);
        var es=descriptor(esds,3);
        es.getShort();
        int flags=es.get()&255;
        if ((flags&128)!=0) es.getShort();
        if ((flags&64)!=0) throw new Incompatible();
        if ((flags&32)!=0) es.getShort();
        var decoder=descriptor(es,4);
        int object=decoder.get()&255;
        if (object!=64 && object!=102 && object!=103 && object!=104) throw new Incompatible();
        decoder.position(13);
        var specific=descriptor(decoder,5);
        if (specific.remaining()<2 || specific.remaining()>256) throw new Incompatible();
        var value=new byte[specific.remaining()];
        specific.get(value);
        return value;
    }
    private static int count(ByteBuffer b) {
        int value=b.getInt();
        if (value<1 || value>MAX_PACKETS) throw new Incompatible();
        return value;
    }
    private static Aac parse(ByteBuffer movie,int afterMovie,long byteLength) {
        ByteBuffer tracks=movie.duplicate();
        for (int i=0;i<32 && tracks.hasRemaining();i++) {
            int size=tracks.getInt(), type=tracks.getInt();
            if (size<8) throw new Incompatible();
            var track=take(tracks,size-8);
            if (type!=tag("trak")) continue;
            var mdia=box(track,"mdia");
            if (box(mdia,"hdlr").getInt(8)!=tag("soun")) continue;
            var mdhd=box(mdia,"mdhd");
            int timescale=mdhd.getInt(mdhd.get(0)==1?20:12);
            if (timescale<=0 || timescale>1_000_000) throw new Incompatible();
            int delay=0;
            var edits=box(track,"edts",true);
            if (edits!=null) {
                var list=box(edits,"elst",true);
                if (list!=null && list.getInt(4)>0) {
                    long start=list.get(0)==1?list.getLong(16):list.getInt(12);
                    if (start>0 && start<timescale) delay=(int)start;
                }
            }
            var table=box(box(mdia,"minf"),"stbl");
            var config=config(table);
            var sizes=box(table,"stsz");
            if (sizes.getInt(8)==0) {
                var fragments=new FragmentedAac(movie,track,afterMovie,byteLength);
                return new Aac(config,null,fragments,delay,timescale);
            }
            sizes.position(4);
            int fixed=sizes.getInt(), n=count(sizes);
            int[] offsets=new int[n], lengths=new int[n];
            var chunks=box(table,"stco",true);
            boolean wide=chunks==null;
            if (wide) chunks=box(table,"co64");
            chunks.position(4);
            int total=count(chunks);
            var groups=box(table,"stsc");
            groups.position(4);
            int remaining=count(groups), next=groups.getInt(), packets=0, at=0;
            if (next!=1) throw new Incompatible();
            for (int chunk=1;chunk<=total;chunk++) {
                if (chunk==next) {
                    packets=count(groups);
                    if (groups.getInt()!=1) throw new Incompatible();
                    next=--remaining>0?groups.getInt():total+1;
                    if (next<=chunk || next>total+1) throw new Incompatible();
                }
                long pos=wide?chunks.getLong():Integer.toUnsignedLong(chunks.getInt());
                if (pos<0 || packets>n-at || at>0 && pos<offsets[at-1]+lengths[at-1]) throw new Incompatible();
                for (int j=0;j<packets;j++) {
                    int len=fixed!=0?fixed:sizes.getInt();
                    if (len<=0 || len>65536 || pos>MAX_FILE-len) throw new Incompatible();
                    offsets[at]=(int)pos;
                    lengths[at++]=len;
                    pos+=len;
                }
            }
            if (at!=n || remaining!=0) throw new Incompatible();
            return new Aac(config,new Packets(offsets,lengths,-1),null,delay,timescale);
        }
        throw new Incompatible();
    }
}
