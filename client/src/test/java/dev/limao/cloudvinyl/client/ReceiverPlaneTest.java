package dev.limao.cloudvinyl.client;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static dev.limao.cloudvinyl.client.StageOptics.*;
import static org.junit.jupiter.api.Assertions.*;

class ReceiverPlaneTest {
    private static final int STONE=AcousticMaterial.STONE.code;
    private static final boolean[] RESOLUTIONS={false,true};
    private static final int S=LightFootprint.STRIDE;

    private static Cone floor(int height,Aim aim,boolean detailed,RoomSampler.Surface world) {
        return trace(new BlockPos(0,height,0),Direction.DOWN,aim,32,detailed,world,new VoxelRay());
    }
    private static void valid(Cone c) {
        assertTrue(c.mixed);
        assertNotNull(c.footprint);
        assertTrue(c.receiver>=0);
        assertTrue(c.footprint.size>0 && c.footprint.size<=128*4*S);
        assertEquals(0,c.footprint.size%(4*S));
        float[] a=c.footprint.data;
        assertEquals(c.footprint.size,a.length);
        for (int i=0;i<a.length;i+=S) {
            float d=a[i+1];
            assertTrue(d>=0 && d<=c.range);
            for(int j=3;j<S;j++) assertTrue(a[i+j]>=0 && a[i+j]<=1);
            float u=a[i]/c.width(d),v=a[i+2]/c.width(d);
            assertEquals(.5f+.495f*u,a[i+3],.00002f);
            assertEquals(.5f+.495f*v,a[i+4],.00002f);
            assertEquals(d,c.stop(u,v),.0001f);
        }
    }

    // Check the actual two triangles of each submitted quad. Projector UV
    // and the world receiver are related by a homography, so the interiors
    // are equivalent. Never count a degenerate triangle as covering a point.
    private static double cross(float[] p,int i,int j,double u,double v) {
        return (p[j+3]-p[i+3])*(v-p[i+4])-(p[j+4]-p[i+4])*(u-p[i+3]);
    }
    private static boolean inside(float[] p,int i,int j,int k,double u,double v) {
        double a=cross(p,i,j,u,v),b=cross(p,j,k,u,v),c=cross(p,k,i,u,v);
        return a>=-1e-8 && b>=-1e-8 && c>=-1e-8 && a+b+c>1e-8;
    }
    private static boolean contains(Cone c,double u,double v) {
        double x=.5+u*.495,z=.5+v*.495;
        float[] p=c.footprint.data;
        for(int i=0;i<p.length;i+=4*S)
            if (inside(p,i,i+S,i+2*S,x,z) || inside(p,i+2*S,i+3*S,i,x,z)) return true;
        return false;
    }

    @Test void throwLimitClipsTheActualEllipseWithNoMissingInterior() {
        for(boolean detail:RESOLUTIONS) for(float tilt:new float[]{.76f,.8f,.835f,.86f}) {
            int[] reads={0};
            Cone c=floor(20,new Aim(0,tilt,.125f),detail,(x,y,z)->{reads[0]++;return y<0?STONE:0;});
            valid(c);
            assertTrue(reads[0]<(detail?1350:720));
            int lit=0,unlit=0;
            for(int a=-47;a<=47;a++) for(int b=-47;b<=47;b++) {
                float u=a/50f,v=b/50f;
                if (u*u+v*v>.88f) continue;
                float q=c.centreQ+u*c.slopeU[c.receiver]+v*c.slopeV[c.receiver];
                if (Math.abs(q-1/c.width(32))<.00001) continue;
                boolean in=q>1/c.width(32);
                assertEquals(in,contains(c,u,v));
                if (in) lit++;else unlit++;
            }
            assertTrue(lit>500 && unlit>10, "the test must include the cut");
            boolean end=false,bright=false;
            for(int i=1;i<c.footprint.size;i+=S) {
                if (c.footprint.data[i]>31.999f && c.footprint.data[i+4]<.001f) end=true;
                if (c.footprint.data[i]<29.99f && c.footprint.data[i+4]==1) bright=true;
            }
            assertTrue(end && bright);
        }
    }

    @Test void aMovingSpotKeepsTheFloorWhileItsCentreRayEntersAndLeavesAPit() {
        for(boolean detail:RESOLUTIONS) {
            int detected=0,missed=0;
            for(int phase=-32;phase<=32;phase++) {
                var aim=new Aim(phase*.003f,.75f,.125f);
                Cone c=floor(17,aim,detail,(x,y,z)->y<0 && !(x==0 && z==-16 && y==-1)?STONE:0);
                if (!c.mixed) {
                    // Between rays, the fragment shader checks scene depth.
                    assertEquals(2,c.faces[0]);
                    missed++;
                    continue;
                }
                detected++;
                valid(c);
                assertEquals(2,c.faces[c.receiver]);
                assertEquals(17.5-PIVOT,(c.axisDepth()+LENS)*Math.cos(.75),.0001);
                var r=Direction.DOWN.getRotation().rotateY(aim.pan()).rotateX(aim.tilt());
                int pit=0,lit=0;
                for(int a=-22;a<=22;a++) for(int b=-22;b<=22;b++) {
                    float u=a/25f,v=b/25f;
                    if (u*u+v*v>.8f) continue;
                    float d=c.stop(u,v),w=c.width(d);
                    var p=r.transform(new Vector3f(w*u,d+LENS,w*v));
                    float dx=Math.abs(p.x)-.5f,dz=Math.abs(p.z+16)-.5f;
                    if (Math.abs(dx)<.001 || Math.abs(dz)<.001) continue;
                    boolean hole=dx<0 && dz<0;
                    assertEquals(!hole,contains(c,u,v));
                    if (hole) pit++;else lit++;
                }
                assertTrue(pit>5 && lit>1200);
            }
            assertTrue(detected>10 && missed>10);
        }
    }

    @Test void normalsAndLocalPositionsAreStableAtTheWorldBorder() {
        for (Direction mount:Direction.values()) for(boolean detail:RESOLUTIONS) {
            float[] ref=null;
            for (var pos:new BlockPos[]{BlockPos.ZERO,new BlockPos(29_999_912,-37,-29_999_915)}) {
                Cone c=trace(pos,mount,new Aim(0,0,.125f),32,detail,(x,y,z)-> {
                    int a=x-pos.getX(),b=y-pos.getY(),d=z-pos.getZ();
                    int along=a*mount.getStepX()+b*mount.getStepY()+d*mount.getStepZ();
                    return along>=23 && !(along==23 && a*a+b*b+d*d==23*23)?STONE:0;
                },new VoxelRay());
                valid(c);
                assertEquals(22.5-PIVOT-LENS,c.axisDepth(),.0001);
                assertFalse(contains(c,0,0));
                assertTrue(contains(c,.3,.3));
                if (ref!=null) assertArrayEquals(ref,c.footprint.data,.00002f);
                ref=c.footprint.data;
            }
        }
    }

    @Test void fourSeparateRecessesShareOneBoundedMeshWithoutMutatingOldFrames() {
        var aim=new Aim(0,0,.125f);
        int[] reads={0};
        Cone c=floor(22,aim,true,(x,y,z)-> {
            reads[0]++;
            return y<0 && !(y==-1 && Math.abs(x)+Math.abs(z)==2 && x*z==0)?STONE:0;
        });
        valid(c);
        assertTrue(reads[0]<730);
        assertTrue(contains(c,0,0));
        for(int i=0;i<SECTORS;i+=3) {
            assertFalse(contains(c,U[i]*.46f,V[i]*.46f));
            assertTrue(contains(c,U[i]*.74f,V[i]*.74f));
        }
        float[] saved=c.footprint.data.clone();
        for(int i=0;i<80;i++) floor(20,new Aim(.01f*i,.8f,.125f),false,(x,y,z)->y<0?STONE:0);
        assertArrayEquals(saved,c.footprint.data);
    }

    @Test void anUnloadedColumnOrAnOpenLedgeCannotBecomeAnInfiniteFloor() {
        for(boolean detail:RESOLUTIONS) for(int outside:new int[]{-1,0}) {
            Cone c=floor(22,new Aim(0,0,.125f),detail,(x,y,z)->x>=2?outside:y<0?STONE:0);
            assertTrue(c.mixed);
            assertEquals(-1,c.receiver);
            assertNull(c.footprint);
        }
    }

    @Test void outerOccluderAndPitDoNotEraseTheBrightCentre() {
        for(boolean detail:RESOLUTIONS) {
            Cone c=floor(22,new Aim(0,0,.125f),detail,(x,y,z)->
                (y<0 && !(y==-1 && x==0 && z==0)) || (x==4 && z==0 && y==3)?STONE:0);
            assertTrue(c.depth[c.rings==1?1:13]<20);
            valid(c);
            assertFalse(contains(c,0,0));
            assertTrue(contains(c,.7,0));
            assertFalse(contains(c,.95,0));
            assertTrue(contains(c,-.95,0));
        }
    }
}
