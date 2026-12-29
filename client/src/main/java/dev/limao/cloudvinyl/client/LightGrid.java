package dev.limao.cloudvinyl.client;

import net.minecraft.core.BlockPos;
import java.util.Arrays;

/** Adjacent rays and lamps traverse many of the same columns. Each bit is
 * an exact observation, not a guess about a whole vertical span. Only
 * transparent cells and plain cubes are reusable. Shape indices never
 * outlive the query on the backing world. */
final class LightGrid implements RoomSampler.Surface {
    private static final int SIZE=32*32;
    private static final int SOLID=AcousticMaterial.STONE.code;
    private final long[] key=new long[SIZE],empty=new long[SIZE],full=new long[SIZE];
    private final RoomSampler.Surface source;
    private long last,version;
    private boolean valid;
    LightGrid(RoomSampler.Surface source) {this.source=source;}
    void invalidate() {valid=false;}
    void begin(long now,long revision) {
        if (valid && revision==version && now>=last && now-last<50) return;
        valid=true;last=now;version=revision;
        Arrays.fill(empty,0);
        Arrays.fill(full,0);
    }
    @Override public int at(int x,int y,int z) {
        int i=(x&31)|((z&31)<<5);
        long k=BlockPos.asLong(x,y>>6,z),bit=1L<<y;
        if (key[i]==k) {
            if ((empty[i]&bit)!=0) return 0;
            if ((full[i]&bit)!=0) return SOLID;
        } else {
            key[i]=k;empty[i]=full[i]=0;
        }
        int s=source.at(x,y,z);
        if (s<0) return s;
        if (s>0) {
            var material=AcousticMaterial.of(s);
            if (material!=AcousticMaterial.GLASS && material!=AcousticMaterial.ICE && material!=AcousticMaterial.WATER) {
                int shape=s&0x00fffc00;
                if (shape==0) full[i]|=bit;
                return shape|SOLID;
            }
        }
        empty[i]|=bit;
        return 0;
    }
    @Override public double[] boxes(int s) {return source.boxes(s);}
}
