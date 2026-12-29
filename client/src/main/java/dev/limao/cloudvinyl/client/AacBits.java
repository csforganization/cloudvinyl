package dev.limao.cloudvinyl.client;

import net.sourceforge.jaad.aac.EOSException;
import net.sourceforge.jaad.aac.syntax.BitStream;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * One packet reader per CloudVinyl decoder. The valid bit limit always comes
 * from the MP4 sample size, even when the next packet reuses a larger array.
 * Shared AAC codebooks are indexed lazily, never derived from song data.
 */
public final class AacBits implements BitStream {
    private static final VarHandle WORD=MethodHandles.byteArrayViewVarHandle(int[].class,ByteOrder.BIG_ENDIAN);
    private byte[] packet;
    private int position,end;
    private Book last;

    AacBits start(byte[] data,int length) {
        if (length<0 || length>65536 || length>data.length) throw new IllegalArgumentException();
        packet=data;position=0;end=length*8;
        return this;
    }
    @Override public int getPosition() {return position;}
    @Override public int getBitsLeft() {return end-position;}
    private static EOSException missing() {return new EOSException("Incomplete AAC packet");}
    @Override public void skipBits(int n) {
        if (n<0 || n>end-position) throw missing();
        position+=n;
    }
    @Override public void skipBit() {skipBits(1);}
    @Override public void byteAlign() {skipBits(-position&7);}
    @Override public BitStream readSubStream(int n) {
        int at=position;
        skipBits(n);
        var sub=new AacBits();
        sub.packet=packet;sub.position=at;sub.end=position;
        return sub;
    }
    @Override public int readBit() {
        if (position>=end) throw missing();
        int i=position++;
        return (packet[i>>>3]>>>(7-(i&7)))&1;
    }
    @Override public boolean readBool() {return readBit()!=0;}
    @Override public int readBits(int n) {
        int value=peekBits(n);
        position+=n;
        return value;
    }
    @Override public int peekBits(int n) {
        if (n<0 || n>32 || n>end-position) throw missing();
        if (n==0) return 0;
        int at=position>>>3,shift=position&7;
        if (at<=packet.length-4 && shift+n<=32)
            return ((int)WORD.get(packet,at)<<shift)>>>(32-n);
        long value=0;
        int bytes=(shift+n+7)>>>3;
        for (int i=0;i<bytes;i++) value=(value<<8)|(packet[at+i]&255L);
        return (int)(value>>>(bytes*8-shift-n))&(-1>>>(32-n));
    }

    // Nine bits cover common symbols. Only prefixes of longer codes need
    // another lookup. Each nonzero leaf packs the row and actual bit count.
    private static final int ROOT=9, SIZE=1<<ROOT;
    private record Book(int[][] source,int[] lookup) {
        static Book build(int[][] source) {
            if (source.length==0 || source.length>512) return null;
            int[] widths=new int[SIZE];
            for (int[] entry:source) {
                int n=entry[0],code=entry[1];
                if (n<1 || n>19 || code<0 || code>=1<<n) return null;
                if (n>ROOT) {
                    int key=code>>>(n-ROOT);
                    widths[key]=Math.max(widths[key],n-ROOT);
                }
            }
            int size=SIZE;
            for (int width:widths) if (width>0) size+=1<<width;
            if (size>16384) return null;
            int[] map=new int[size];
            int free=SIZE;
            for (int i=0;i<SIZE;i++) if (widths[i]!=0) {
                map[i]=-((free<<5)|widths[i]);
                free+=1<<widths[i];
            }
            for (int i=0;i<source.length;i++) {
                int n=source[i][0],code=source[i][1],base=0,pad=ROOT-n;
                if (n>ROOT) {
                    int root=code>>>(n-ROOT);
                    base=(-map[root])>>>5;
                    pad+=widths[root];
                    code&=(1<<(n-ROOT))-1;
                }
                int low=base+(code<<pad),high=low+(1<<pad);
                for (int j=low;j<high;j++) {
                    if (map[j]!=0) return null;
                    map[j]=(i<<5)|n;
                }
            }
            return new Book(source,map);
        }
    }
    private static volatile Book[] books=new Book[0];
    private static synchronized Book add(int[][] source) {
        for (var book:books) if (book.source==source) return book;
        if (books.length>=12) return null;
        var book=Book.build(source);
        if (book==null) return null;
        var next=Arrays.copyOf(books,books.length+1);
        next[next.length-1]=book;
        books=next;
        return book;
    }
    private static Book find(int[][] source) {
        for (var book:books) if (book.source==source) return book;
        return add(source);
    }
    /** Return -1 without consuming a bit if a different JAAD supplies
     * an unfamiliar table. The original lookup then remains authoritative. */
    public int symbol(int[][] source) {
        var book=last;
        if (book==null || book.source!=source) {
            book=last=find(source);
            if (book==null) return -1;
        }
        int at=position>>>3,remaining=end-position;
        int prefix;
        if (remaining>=19 && at<=packet.length-4)
            prefix=(int)WORD.get(packet,at)<<(position&7);
        else {
            int n=Math.min(19,remaining);
            prefix=peekBits(n)<<(32-n);
        }
        int[] map=book.lookup;
        int leaf=map[prefix>>>(32-ROOT)];
        if (leaf<0) {
            int bits=(-leaf)&31;
            leaf=map[((-leaf)>>>5)+((prefix<<ROOT)>>>(32-bits))];
        }
        int n=leaf&31;
        if (n==0 || remaining<n) throw missing();
        position+=n;
        return leaf>>>5;
    }
}
