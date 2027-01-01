package dev.limao.cloudvinyl.client;

/** Optional client-thread snapshot of accepted paths, in listener-to-source
 * order. Never sent to audio or over the network. The default cost is null. */
final class AcousticSketch {
    private static final int TURNS=Math.max(AcousticPaths.MAX_BENDS,AcousticSettings.Parameter.BOUNCES.max);
    final double[] path=new double[3*(TURNS+2)],echoes=new double[6*3];
    int points,count;
    double hitX,hitY,hitZ;
    boolean hit;
    void start(double x,double y,double z) {
        count=points=0;hit=false;
        point(x,y,z);
    }
    void obstruction(VoxelRay ray) {
        hit=true;hitX=ray.hitX;hitY=ray.hitY;hitZ=ray.hitZ;
    }
    void bend(double x,double y,double z) {points=1;point(x,y,z);}
    void point(double x,double y,double z) {
        int i=3*points++;
        path[i]=x;path[i+1]=y;path[i+2]=z;
    }
    void echo(double x,double y,double z) {
        int i=3*count++;
        echoes[i]=x;echoes[i+1]=y;echoes[i+2]=z;
    }
}
