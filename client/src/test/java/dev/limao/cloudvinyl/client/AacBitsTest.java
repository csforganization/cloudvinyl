package dev.limao.cloudvinyl.client;

import net.sourceforge.jaad.aac.EOSException;
import net.sourceforge.jaad.aac.huffman.Huffman;
import net.sourceforge.jaad.aac.syntax.BitStream;
import org.junit.jupiter.api.Test;
import java.util.Arrays;
import java.util.Random;
import static org.junit.jupiter.api.Assertions.*;

class AacBitsTest {
    private static int expected(byte[] bytes,int position,int count) {
        int bits=0;
        for (int j=position;j<position+count;j++) bits=(bits<<1)|((bytes[j/8]>>>(7-j%8))&1);
        return bits;
    }
    @Test void packedReadsMatchAnIndependentBitReaderEvenAtPacketEnd() {
        var data=new byte[93];
        new Random(19).nextBytes(data);
        var bits=new AacBits();
        for (int size:new int[]{1,3,4,5,9,67,93}) {
            for (int at=0;at<=8*size;at++) {
                for (int width=0;width<=Math.min(32,8*size-at);width++) {
                    bits.start(data,size).skipBits(at);
                    int value=expected(data,at,width);
                    assertEquals(value,bits.peekBits(width));
                    assertEquals(at,bits.getPosition());
                    assertEquals(value,bits.readBits(width));
                    assertEquals(at+width,bits.getPosition());
                }
            }
        }
    }
    @Test void anOldLongFrameCannotSupplyTheTailOfTheNextOne() {
        byte[] bytes=new byte[2048];
        Arrays.fill(bytes,(byte)-1);
        var bits=new AacBits().start(bytes,bytes.length);
        assertEquals(-1,bits.readBits(32));
        bits.start(bytes,1);
        assertTrue(bits.readBool());
        assertThrows(EOSException.class,()->bits.readBits(8));
        assertEquals(7,bits.getBitsLeft());
        bits.byteAlign();
        assertThrows(EOSException.class,bits::readBit);
        assertThrows(EOSException.class,()->bits.skipBits(-1));
        assertThrows(EOSException.class,()->bits.readSubStream(1));
        assertEquals(8,bits.getPosition());
    }
    @Test void substreamsHaveAbsoluteOffsetsAndIndependentLimits() {
        var data=new byte[16];
        new Random(55).nextBytes(data);
        var ref=BitStream.open(data);
        var own=new AacBits().start(data,data.length);
        ref.skipBits(3);own.skipBits(3);
        var expected=ref.readSubStream(77);
        var child=own.readSubStream(77);
        assertEquals(80,own.getPosition());
        assertEquals(expected.getPosition(),child.getPosition());
        for (int n:new int[]{1,2,13,19,7,23,12}) assertEquals(expected.readBits(n),child.readBits(n));
        assertThrows(EOSException.class,child::readBool);
        assertEquals(ref.readBits(16),own.readBits(16));
        assertEquals(ref.getBitsLeft(),own.getBitsLeft());
    }

    private static Object table(String name) throws Exception {
        var f=Huffman.class.getField(name);
        f.setAccessible(true);
        return f.get(null);
    }
    @Test void everyJaadCodeAndEveryShorterPrefixAtAllBitAlignments() throws Exception {
        var books=Arrays.copyOf((int[][][])table("CODEBOOKS"),12);
        books[11]=(int[][])table("HCB_SF");
        var bits=new AacBits();
        var data=new byte[8];
        var random=new Random(1024);
        int tested=0;
        for (var book:books) for (int row=0;row<book.length;row++) {
            int length=book[row][0],code=book[row][1];
            for (int offset=0;offset<8;offset++) {
                random.nextBytes(data);
                for (int i=0;i<length;i++) {
                    int b=offset+i,mask=128>>>(b&7);
                    if (((code>>>(length-i-1))&1)!=0) data[b/8]|=(byte)mask;
                    else data[b/8]&=(byte)~mask;
                }
                bits.start(data,data.length).skipBits(offset);
                assertEquals(row,bits.symbol(book));
                assertEquals(offset+length,bits.getPosition());
                bits.start(data,data.length).skipBits(offset);
                var exact=(AacBits)bits.readSubStream(length);
                assertEquals(row,exact.symbol(book));
                assertEquals(0,exact.getBitsLeft());
                for (int truncated=0;truncated<length;truncated++) {
                    bits.start(data,data.length).skipBits(offset);
                    var shortPacket=(AacBits)bits.readSubStream(truncated);
                    assertThrows(EOSException.class,()->shortPacket.symbol(book));
                    assertEquals(offset,shortPacket.getPosition());
                }
                tested++;
            }
        }
        assertTrue(tested>9000);
    }
    @Test void unknownTableLeavesTheCursorAtTheBeginning() {
        var bits=new AacBits().start(new byte[5],5);
        bits.skipBit();
        assertEquals(-1,bits.symbol(new int[][]{{24,0}}));
        assertEquals(1,bits.getPosition());
    }
}
