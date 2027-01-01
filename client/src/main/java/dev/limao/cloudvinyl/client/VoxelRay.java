package dev.limao.cloudvinyl.client;

import static dev.limao.cloudvinyl.client.RoomSampler.*;
import static dev.limao.cloudvinyl.client.AcousticMaterial.*;

/**
 * Finite voxel segment, traversed in order. All coordinates stay double even
 * at the world border. No allocations in the inner loop. Compound shapes
 * reuse the non-overlapping boxes of Minecraft's cached collision shape.
 */
final class VoxelRay {
    static final int THIN=1<<10, OPEN=1<<11, POROUS=OPEN;
    static int panel(int axis,int min,int max) {return (axis<<12)|(min<<14)|(max<<19);}

    private static final double EPS=1e-9;
    private int boxX,boxY,boxZ;
    int x,y,z,face,material,layers;
    double hitX,hitY,hitZ,thickness,liquidMetres;
    double knownFraction;
    float foliage,absorption,depth,colour,amount;
    private float mediumAmount,mediumAbsorption;
    private int previousType;
    AcousticMaterial first;
    boolean boundaries;
    private double entry,occupied,fluidEnd,compoundEnd;
    // End of the last solid interval along the finite segment, in [0,1].
    // Gaps between slabs or floors count towards the span, never thickness.
    double solidEnd;
    private int normal;
    private AcousticMaterial fluid;

    void emitter(int x,int y,int z) { boxX=x;boxY=y;boxZ=z; }
    void diffuse() { boxY=Integer.MIN_VALUE; }
    // Log-domain accumulation: retain real thickness even after HF reaches
    // the mixer noise floor. Air gaps never count towards the solid path.
    float mediumHF() {return depth==0?1-foliage:(1-foliage)*(float)Math.exp(-depth);}
    float high(boolean submerged) {return high(submerged,1);}
    float high(boolean submerged,float wallLoss) {
        double rate=submerged?Math.log(2):Math.log(4);
        return mediumHF()*(float)Math.exp(-wallLoss*Math.max(0,rate*thickness+colour));
    }
    float loss() {return 1-high(false);}
    float damping() {return amount>0?absorption/amount:0;}
    // When reducing wall loss, leave the contribution from water, lava
    // and permeable grilles unchanged, including their filter frequency.
    float damping(float wallLoss) {
        if (wallLoss==1 || thickness==0) return damping();
        float total=mediumAmount+wallLoss*(amount-mediumAmount);
        return total>0?(mediumAbsorption+wallLoss*(absorption-mediumAbsorption))/total:0;
    }
    private void record(int surface,double metres,boolean crosses) {
        if (layers==0) first=AcousticMaterial.of(surface);
        if (crosses) layers++;
        amount+=(float)metres;
        float loss=AcousticResponse.of(surface).absorption*(float)metres;
        absorption+=loss;
        if (AcousticMaterial.permeable(surface)) {
            mediumAmount+=(float)metres;mediumAbsorption+=loss;
        }
    }
    private void medium(AcousticMaterial value,double metres,double enter,double exit) {
        if (metres<=EPS) return;
        boolean crossing=fluid!=value || enter>fluidEnd+EPS;
        record(value.code,metres,crossing);
        depth+=(float)(value==WATER?.085*metres+(crossing?.18:0):.37*metres+(crossing?.38:0));
        liquidMetres+=metres;fluidEnd=exit;fluid=value;
    }
    private void compound(double[] boxes,double start,double stop,int n,
                          double ox,double oy,double oz,double dx,double dy,double dz) {
        entry=stop;occupied=0;compoundEnd=start;
        outer: for (int i=0;i<boxes.length;i+=6) {
            double near=start,far=stop;
            int face=n;
            for (int j=0;j<3;j++) {
                double d=j==0?dx:j==1?dy:dz,o=j==0?ox:j==1?oy:oz;
                double min=boxes[i+j],max=boxes[i+j+3];
                if (d==0) {
                    if (o<min || o>=max) continue outer;
                } else {
                    double t=((d<0?max:min)-o)/d;
                    if (t>near) {near=t;face=d<0?j+1:-j-1;}
                    far=Math.min(far,((d<0?min:max)-o)/d);
                    if (far<=near+EPS) continue outer;
                }
            }
            if (near<entry) {entry=near;normal=face;}
            compoundEnd=Math.max(compoundEnd,far);
            occupied+=far-near;
        }
    }

    /** -1 missing, 0 no solid hit, otherwise first reflector. Transmission
     * integrates all crossed media up to the source. */
    int cast(Surface world,double ax,double ay,double az,double bx,double by,double bz,boolean transmission) {
        knownFraction=0;
        double dx=bx-ax,dy=by-ay,dz=bz-az;
        int ix=(int)Math.floor(ax),iy=(int)Math.floor(ay),iz=(int)Math.floor(az);
        int sx=dx<0?-1:1,sy=dy<0?-1:1,sz=dz<0?-1:1;
        double rx=dx==0?Double.POSITIVE_INFINITY:Math.abs(1/dx);
        double ry=dy==0?Double.POSITIVE_INFINITY:Math.abs(1/dy);
        double rz=dz==0?Double.POSITIVE_INFINITY:Math.abs(1/dz);
        double tx=dx==0?rx:(dx<0?ax-ix:ix+1-ax)*rx;
        double ty=dy==0?ry:(dy<0?ay-iy:iy+1-ay)*ry;
        double tz=dz==0?rz:(dz<0?az-iz:iz+1-az)*rz;
        double start=0,length=0;
        int nextFace=0;
        material=layers=0;previousType=-1;
        thickness=liquidMetres=solidEnd=fluidEnd=foliage=depth=absorption=amount=colour=0;
        mediumAmount=mediumAbsorption=0;
        first=fluid=UNTAGGED;
        for (int step=0;step<232;step++) {
            double stop=Math.min(1,Math.min(tx,Math.min(ty,tz)));
            if (stop-start>EPS && (ix!=boxX || iy!=boxY || iz!=boxZ)) {
                int surface=world.at(ix,iy,iz);
                if (surface<0) {knownFraction=start; return -1;}
                if (surface>0) {
                    if (length==0) length=Math.sqrt(dx*dx+dy*dy+dz*dz);
                    AcousticMaterial value=AcousticMaterial.of(surface);
                    int axis=(surface>>12)&3;
                    normal=nextFace;
                    entry=start;
                    double exit=stop;
                    if (axis!=0) {
                        double origin=axis==1?ax-ix:axis==2?ay-iy:az-iz;
                        double delta=axis==1?dx:axis==2?dy:dz;
                        double lo=((surface>>14)&31)*.0625,hi=((surface>>19)&31)*.0625;
                        if (value.liquid() && hi<1 && origin+Math.max(delta*start,delta*stop)>=hi) {
                            int top=world.at(ix,iy+1,iz);
                            if (top<0) return -1;
                            if (top>0 && (AcousticMaterial.of(top)==value || value==WATER && (top&WET)!=0)) hi=1;
                        }
                        if (delta==0) {
                            if (origin<lo || origin>=hi) exit=entry;
                        } else {
                            double near=((delta<0?hi:lo)-origin)/delta;
                            if (near>entry) {entry=near;normal=delta<0?axis:-axis;}
                            exit=Math.min(exit,((delta<0?lo:hi)-origin)/delta);
                        }
                    }
                    occupied=Math.max(0,exit-entry);
                    if (axis==0 && (surface&0xffc000)!=0) {
                        double[] boxes=world.boxes(surface);
                        if (boxes!=null) {
                            compound(boxes,start,stop,nextFace,ax-ix,ay-iy,az-iz,dx,dy,dz);
                            exit=compoundEnd;
                        }
                    }
                    boolean leaf=(surface&LEAVES)!=0;
                    if ((surface&WET)!=0) medium(WATER,length*(stop-start-(leaf?0:occupied)),start,stop);
                    if (occupied>EPS) {
                        double metres=length*occupied;
                        boolean hit=entry>EPS || normal!=0;
                        if (leaf) {
                            foliage=Math.min(.25f,foliage+.05f*AcousticResponse.of(surface).absorption*(float)metres);
                        } else if (value.liquid()) {
                            // A subset of diffuse paths reflects at the first liquid
                            // boundary. Other paths continue to the floor below it.
                            boolean crossing=fluid!=value || entry>fluidEnd+EPS;
                            if (boundaries && hit && crossing) {
                                face=normal;hitX=ax+entry*dx;hitY=ay+entry*dy;hitZ=az+entry*dz;
                                return surface;
                            }
                            if (boundaries && exit<stop-EPS && dy>0) {
                                face=-2;hitX=ax+exit*dx;hitY=ay+exit*dy;hitZ=az+exit*dz;
                                return surface;
                            }
                            medium(value,metres,entry,exit);
                        } else if (value==GRILLE) {
                            record(surface,metres,true);
                            depth+=.035f+(float)metres*.45f*AcousticResponse.of(surface).absorption;
                        } else if (hit || transmission) {
                            if (material==0) {
                                material=surface;
                                face=normal;x=ix;y=iy;z=iz;
                                hitX=ax+entry*dx;hitY=ay+entry*dy;hitZ=az+entry*dz;
                                if (!transmission) return surface;
                            }
                            thickness+=metres;
                            // Sloped entries into adjacent cells of one material
                            // are one layer. Integrate the occupied length in each.
                            int type=surface&0x3f0000ff;
                            record(surface,metres,previousType!=type || entry>solidEnd+EPS);
                            colour+=AcousticResponse.of(surface).colour*(float)metres;
                            previousType=type;solidEnd=exit;
                        }
                    }
                }
            }
            if (stop>=1-EPS) return material;
            if (tx<=stop+EPS) {ix+=sx;tx+=rx;nextFace=-sx;}
            if (ty<=stop+EPS) {iy+=sy;ty+=ry;nextFace=-sy*2;}
            if (tz<=stop+EPS) {iz+=sz;tz+=rz;nextFace=-sz*3;}
            start=stop;
        }
        return -1;
    }
}
