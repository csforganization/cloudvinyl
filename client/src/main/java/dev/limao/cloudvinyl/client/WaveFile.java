package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.music.PlaybackPlan.Incompatible;
import java.io.*;
import java.nio.*;

/** Little endian, uncompressed PCM. Skip ancillary chunks without allocating their contents. */
record WaveFile(int rate,int channels,int bits,int start,int length) {
    int frame() {return channels*(bits/8);}
    int sample(ByteBuffer b) {
        return switch (bits) {
            case 8 -> ((b.get()&255)-128)<<8;
            case 16 -> b.getShort();
            case 24 -> {b.get();yield b.getShort();}
            case 32 -> b.getInt()>>16;
            default -> throw new Incompatible();
        };
    }
    static WaveFile parse(InputStream source) throws IOException {
        var in=new DataInputStream(source);
        if (in.readInt()!=0x52494646) throw new Incompatible();
        int total=Integer.reverseBytes(in.readInt())+8;
        if (in.readInt()!=0x57415645) throw new Incompatible();
        int rate=0,channels=0,bits=0;
        for (int at=12;at<4*1024*1024;) {
            int tag=in.readInt(),size=Integer.reverseBytes(in.readInt());
            at+=8;
            if (size<0 || total<at || size>total-at) throw new Incompatible();
            if (tag==0x64617461) {
                if (rate==0 || size==0 || size%(channels*bits/8)!=0) throw new Incompatible();
                return new WaveFile(rate,channels,bits,at,size);
            }
            if (size>4*1024*1024-at) throw new Incompatible();
            int skip=size+(size&1);
            at+=skip;
            if (tag==0x666d7420) {
                if (size<16 || size>128 || rate!=0) throw new Incompatible();
                var fmt=ByteBuffer.wrap(in.readNBytes(size)).order(ByteOrder.LITTLE_ENDIAN);
                int type=fmt.getShort()&65535;
                channels=fmt.getShort();
                rate=fmt.getInt();
                int bytes=fmt.getInt(),stride=fmt.getShort();
                bits=fmt.getShort();
                if (type==0xfffe && size>=40 && fmt.getInt(24)==1) type=1;
                if (type!=1 || rate<8000 || rate>192000 || (channels!=1 && channels!=2) ||
                    bits<8 || bits>32 || bits%8!=0 || stride!=bits*channels/8 || bytes!=rate*stride) throw new Incompatible();
                skip-=size;
            }
            in.skipNBytes(skip);
        }
        throw new Incompatible();
    }
}
