package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.SpotlightEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import java.util.ArrayDeque;

/** Coordinates in the moving head's local frame. The emitter, cone and floor
 * projection all use exactly the same optical transform. */
final class StageOptics {
    private StageOptics() {}
    static final float PIVOT=1.125f/16,LENS=4.82f/16,APERTURE=.148f;
    private static final int[] PALETTE={0x40dcff,0x8761ff,0xff409a,0xffae56,0x41ffcb,0x488dff};
    static final int SECTORS=12;
    static final float[] U=new float[SECTORS],V=new float[SECTORS];
    static {
        for(int i=0;i<SECTORS;i++) {
            U[i]=(float)Math.cos(Math.PI*2*i/SECTORS);
            V[i]=(float)Math.sin(Math.PI*2*i/SECTORS);
        }
    }
    static int bank(BlockPos p) {return Math.floorMod(p.getX()*7+p.getY()*11+p.getZ()*17,23);}
    record Aim(float pan,float tilt,float spread) {}
    static float fixedSpread(BeatTrack.Pulse p,boolean calm) {return calm?.125f:.108f+.024f*p.level();}
    static Aim aim(Direction mount,SpotlightEntity.Mode mode,int bank,double time,BeatTrack.Pulse pulse,boolean calm) {
        if (mode==SpotlightEntity.Mode.FIXED) return new Aim(0,0,fixedSpread(pulse,calm));
        double t=time*(calm?.33:1),side=(bank&1)==0?1:-1;
        double phase=bank*(2*Math.PI/23),wave=t*1.57+phase;
        boolean wall=mount.getAxis()!=Direction.Axis.Y;
        double pan,tilt;
        if (wall) {
            // All four wall mounts use a local +Z tangent downwards.
            double x=Math.sin(wave)*(mode==SpotlightEntity.Mode.ORBIT?.68:.95);
            double z=.44+(mode==SpotlightEntity.Mode.ORBIT?.48*Math.cos(wave):.24*Math.sin(.62*t+phase));
            pan=Math.atan2(x,z);tilt=Math.atan(Math.hypot(x,z));
        } else if (mode==SpotlightEntity.Mode.ORBIT) {
            pan=phase+side*t*.94;
            tilt=.49+.17*Math.sin(t*1.5+phase);
        } else {
            pan=phase+side*Math.sin(t*.6+phase)*.73;
            tilt=.86*Math.sin(wave*.66);
        }
        float iris=calm?.106f:.083f+.032f*pulse.level()+.024f*pulse.flash()+.012f*pulse.highs();
        return new Aim((float)pan,(float)tilt,iris);
    }
    static int blend(int a,int b,float f) {
        int r=Math.round((a>>16&255)*(1-f)+(b>>16&255)*f);
        int g=Math.round((a>>8&255)*(1-f)+(b>>8&255)*f);
        int s=Math.round((a&255)*(1-f)+(b&255)*f);
        return r<<16|g<<8|s;
    }
    static int color(int bank,double time,BeatTrack.Pulse p,boolean calm) {
        double at=time*(calm?.118:.39)+(bank%3)*1.72;
        int i=(int)at%PALETTE.length;
        float f=(float)(at-Math.floor(at));
        f=f*f*(3-2*f);
        int color=blend(PALETTE[i],PALETTE[(i+1)%PALETTE.length],f);
        return blend(color,0xfff6e8,calm?.09f:.04f+.17f*p.flash()+.12f*p.highs());
    }
    /** Reserve the next frame for overdue lamps before any repeat work.
     * A ticket never owns a world or block entity, including after unload. */
    static final class Budget {
        static final class Ticket {
            private boolean queued,discarded,detail;
            private long frame;
            private int grant;
            void discard() {discarded=true;}
        }
        private final ArrayDeque<Ticket> pending=new ArrayDeque<>();
        private long frame;
        private int remaining;
        void clear() {pending.clear();remaining=0;}
        void begin(int rays) {
            frame++;
            remaining=rays;
            while (remaining>=13 && !pending.isEmpty()) {
                Ticket t=pending.removeFirst();
                t.queued=false;
                if (t.discarded) continue;
                t.frame=frame;
                t.grant=take(t.detail);
            }
        }
        private int take(boolean detail) {
            int n=detail && remaining>=25?25:13;
            remaining-=n;
            return n;
        }
        int claim(Ticket t,boolean detail) {
            if (t.discarded) return 0;
            if (t.frame==frame && t.grant!=0) {
                int n=t.grant;t.grant=0;
                return n;
            }
            if (remaining>=13) return take(detail);
            if (!t.queued) {
                pending.addLast(t);
                t.queued=true;t.detail=detail;
            }
            return 0;
        }
    }

    /** Scalar distance and local hit plane for the centre and two rings.
     * No world, player or block entity is captured by submitted geometry. */
    static final class Cone {
        final Aim aim;
        final float[] depth;
        final int[] faces;
        final double[] planes;
        // Reciprocal width varies linearly in projector UV space on a plane.
        // These slopes allow exact clipping where a wall meets a floor.
        final float[] slopeU,slopeV;
        final int rings;
        boolean mixed;
        // A ray through a recessed tile can hit a vertical side, even if
        // the entire rest of the cone ends on the floor. Do not extend
        // the side of that one tile across the volume.
        int receiver=-1;
        float centreQ;
        LightFootprint footprint;
        final int range;
        Cone(Aim aim,int range,boolean detailed) {
            this.aim=aim;this.range=range;rings=detailed?2:1;
            depth=new float[rings*SECTORS+1];
            faces=new int[depth.length];planes=new double[depth.length];
            slopeU=new float[depth.length];slopeV=new float[depth.length];
        }
        boolean samePlane(int a,int b) {
            return faces[a]!=0 && faces[a]==faces[b] && Math.abs(planes[a]-planes[b])<.0001;
        }
        boolean hasReceiver() {return mixed || faces[0]!=0;}
        float radius(int point) {return point==0?0:(1+(point-1)/SECTORS)/(float)rings;}
        float u(int point) {return point==0?0:U[(point-1)%SECTORS]*radius(point);}
        float v(int point) {return point==0?0:V[(point-1)%SECTORS]*radius(point);}
        // Include the penumbra in the visibility rays, not just the bright core.
        float width(float distance) {return APERTURE+1.62f*aim.spread*distance;}
        void plane(int i,int face,double coordinate,double offset,float normal,float u,float v) {
            faces[i]=face;planes[i]=coordinate;
            double denom=offset+normal*APERTURE/(1.62*aim.spread);
            if (Math.abs(denom)<1e-6) return;
            slopeU[i]=(float)(u/denom);slopeV[i]=(float)(v/denom);
        }
        float projected(int i,int j) {
            return 1/width(depth[i])+slopeU[i]*(u(j)-u(i))+slopeV[i]*(v(j)-v(i));
        }
        // Intersection of two visible receivers along a projected edge.
        // Parallel ledges, silhouettes and missing chunks use a soft edge.
        float split(int i,int j) {
            if (faces[j]==0 || Math.abs(faces[i])==Math.abs(faces[j])) return -1;
            float a=1/width(depth[i])-projected(j,i),b=1/width(depth[j])-projected(i,j);
            return a>=0 && b>=0 && a+b>.00001f?a/(a+b):-1;
        }
        float surface(int i,int j,float weight) {
            float q=1/width(depth[i]);
            float factor=q+weight*(projected(i,j)-q);
            if (factor<1/width(range)-.00001f || factor>1/APERTURE) return -1;
            return Math.clamp((1/factor-APERTURE)/(1.62f*aim.spread),0f,(float)range);
        }
        float axisDepth() {
            return receiver<0?depth[0]:onPlane(centreQ);
        }
        private float onPlane(float q) {
            return q<=1/width(range)?range:Math.max(0,(1/q-APERTURE)/(1.62f*aim.spread));
        }
        float stop(float u,float v) {
            if (receiver>=0) return onPlane(centreQ+u*slopeU[receiver]+v*slopeV[receiver]);
            float r=(float)Math.sqrt(u*u+v*v);
            if (r<.001f) return depth[0];
            double sector=Math.atan2(v,u)*(SECTORS/(2*Math.PI))+SECTORS;
            int i=(int)sector, a=i%SECTORS,b=(a+1)%SECTORS;
            float f=(float)(sector-i);
            // Preserve the plane across the receiving surface. Discontinuities
            // shorten the slice, so its halo never floats beyond a corner.
            float x=end(a),y=end(b);
            float limit=samePlane(a+1,b+1)?x+f*(y-x):Math.min(x,y);
            if (rings==2 && (!samePlane(0,a+1) || !samePlane(0,b+1)))
                return Math.min(depth[0],Math.min(limit,Math.min(depth[a+1],depth[b+1])));
            return depth[0]+Math.min(1,r)*(limit-depth[0]);
        }
        float end(int sector) {
            if (receiver>=0) return stop(U[sector],V[sector]);
            // Large depth discontinuities must not form long triangles through
            // a wall. Keep the illuminated volume on the near side.
            int edge=1+(rings-1)*SECTORS+sector;
            float t=depth[edge];
            if (!samePlane(0,edge)) t=Math.min(t,depth[0]);
            if (rings==2 && !samePlane(edge,sector+1)) t=Math.min(t,depth[sector+1]);
            return t;
        }
    }
    static Cone trace(BlockPos pos,Direction mount,Aim aim,int range,boolean detailed,RoomSampler.Surface world,VoxelRay ray) {
        var cone=new Cone(aim,range,detailed);
        Quaternionf rotation=mount.getRotation().rotateY(aim.pan).rotateX(aim.tilt);
        var dir=rotation.transform(new Vector3f(0,1,0));
        var right=rotation.transform(new Vector3f(1,0,0));
        var back=rotation.transform(new Vector3f(0,0,1));
        double cx=pos.getX()+.5+mount.getStepX()*PIVOT+dir.x*LENS;
        double cy=pos.getY()+.5+mount.getStepY()*PIVOT+dir.y*LENS;
        double cz=pos.getZ()+.5+mount.getStepZ()*PIVOT+dir.z*LENS;
        ray.emitter(pos.getX(),pos.getY(),pos.getZ());
        for (int i=0;i<cone.depth.length;i++) {
            float u=cone.u(i),v=cone.v(i);
            double x=u*right.x+v*back.x,y=u*right.y+v*back.y,z=u*right.z+v*back.z;
            double reach=cone.width(range);
            int hit=ray.cast(world,cx+x*APERTURE,cy+y*APERTURE,cz+z*APERTURE,
                cx+dir.x*range+x*reach,cy+dir.y*range+y*reach,cz+dir.z*range+z*reach,false);
            if (hit<=0) {
                cone.depth[i]=hit==0?range:(float)(range*ray.knownFraction);
                continue;
            }
            cone.depth[i]=(float)Math.clamp((ray.hitX-cx)*dir.x+(ray.hitY-cy)*dir.y+(ray.hitZ-cz)*dir.z,0,range);
            switch (Math.abs(ray.face)) {
                case 1->cone.plane(i,ray.face,ray.hitX,ray.hitX-cx,dir.x,right.x,back.x);
                case 2->cone.plane(i,ray.face,ray.hitY,ray.hitY-cy,dir.y,right.y,back.y);
                case 3->cone.plane(i,ray.face,ray.hitZ,ray.hitZ-cz,dir.z,right.z,back.z);
            }
        }
        for (int i=1;i<cone.faces.length;i++) {
            if ((cone.faces[0]!=0 || cone.faces[i]!=0) && !cone.samePlane(0,i)) {cone.mixed=true;break;}
        }
        if (cone.mixed) {
            Vector3f lens=new Vector3f((float)(cx-pos.getX()),(float)(cy-pos.getY()),(float)(cz-pos.getZ()));
            cone.footprint=LightFootprint.build(cone,world,pos,lens,right,dir,back);
        }
        return cone;
    }
}
