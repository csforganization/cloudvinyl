package dev.limao.cloudvinyl.client;

import java.util.Arrays;

/** Reusable per-level table of non-overlapping local boxes. In bits 12..23,
 * axis zero and a nonzero shape number identify these compound shapes. */
final class AcousticGeometry {
    static final int MASK=1023;
    private final double[][] data=new double[MASK+1][];
    private int size;
    int store(double[] boxes) {
        if (size==MASK) return 0;
        data[++size]=boxes;
        return size<<14;
    }
    double[] get(int surface) {return data[(surface>>14)&MASK];}
    void clear() {Arrays.fill(data,0,size+1,null);size=0;}
}
