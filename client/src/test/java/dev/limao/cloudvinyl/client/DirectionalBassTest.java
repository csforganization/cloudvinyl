package dev.limao.cloudvinyl.client;
import java.nio.*;
import javax.sound.sampled.AudioFormat;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DirectionalBassTest {
    private static AudioFormat mono(boolean be) {return new AudioFormat(48000,16,1,true,be);}
    @Test void onlySigned16BitMonoAndRealDeviceActivation() {
        assertTrue(DirectionalBass.supports(mono(true)));
        assertFalse(DirectionalBass.supports(new AudioFormat(48000,16,2,true,false)));
        assertFalse(DirectionalBass.supports(new AudioFormat(48000,8,1,true,false)));
        assertFalse(DirectionalBass.supports(new AudioFormat(44100,16,1,false,false)));
        assertFalse(DirectionalBass.supports(null));
        DirectionalBass.device(0,true);DirectionalBass.enabled(true);
        assertFalse(DirectionalBass.active());
    }
    private static ByteBuffer tone(int hz,double peak,ByteOrder order) {
        var b=ByteBuffer.allocate(48000*2).order(order);
        for (int i=0;i<48000;i++) b.putShort((short)Math.round(peak*Math.sin(i*2*Math.PI*hz/48000)));
        return b.flip();
    }
    @Test void shelfCorrectsBassAndRetainsTrebleOnBothByteOrders() {
        for (boolean be:new boolean[]{true,false}) for (int hz:new int[]{40,120,1000,12000}) {
            var order=be?ByteOrder.BIG_ENDIAN:ByteOrder.LITTLE_ENDIAN;
            var dry=tone(hz,900,order);
            var original=dry.duplicate().order(order);
            var copy=new DirectionalBass(mono(be)).stream(dry.asReadOnlyBuffer(),true);
            assertEquals(dry,original);assertEquals(0,dry.position());assertEquals(order,copy.order());
            double d=0,w=0;
            for (int i=48000;i<96000;i+=2) {
                d+=Math.pow(dry.getShort(i),2);w+=Math.pow(copy.getShort(i),2);
            }
            double db=10*Math.log10(w/d);
            if (hz==40) assertTrue(db>10 && db<12);
            if (hz==120) assertTrue(db>6 && db<10);
            if (hz>=1000) assertEquals(0,db,.23);
        }
    }
    @Test void splitBuffersMatchWholeFramesAndLeaveGuardBytesIntact() {
        var data=tone(100,800,ByteOrder.LITTLE_ENDIAN);
        var joined=new DirectionalBass(mono(false)).stream(data,true);
        var filter=new DirectionalBass(mono(false));
        var pages=ByteBuffer.allocate(data.remaining());
        while (data.hasRemaining()) {
            int n=Math.min(466,data.remaining());
            var page=filter.stream(data.slice(data.position(),n).asReadOnlyBuffer(),true);
            pages.put(page);
            data.position(data.position()+n);
        }
        assertEquals(joined,pages.flip());
        var buf=ByteBuffer.allocate(32);
        for (int i=0;i<32;i++) buf.put(i,(byte)12);
        filter.apply(buf.position(3).limit(14),true);
        assertEquals(3,buf.position());assertEquals(14,buf.limit());assertEquals(ByteOrder.BIG_ENDIAN,buf.order());
        assertEquals(12,buf.get(2));assertEquals(12,buf.get(13));assertEquals(12,buf.clear().get(14));
    }
    @Test void peaksDoNotWrapAndTurningOffEndsInExactBypass() {
        var filter=new DirectionalBass(mono(false));
        var data=tone(30,32767,ByteOrder.LITTLE_ENDIAN);
        var boosted=filter.stream(data,true);
        for (int i=0;i<data.limit();i+=2)
            if (Math.abs(data.getShort(i))>30500) assertTrue(data.getShort(i)*boosted.getShort(i)>0);
        filter.stream(data,false);
        assertSame(data,filter.stream(data,false));
        assertNull(filter.stream(null,true));
    }
}
