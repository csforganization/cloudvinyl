package dev.limao.cloudvinyl.client;

import net.minecraft.core.BlockPos;
import org.joml.Vector3f;
import java.util.Arrays;
import static dev.limao.cloudvinyl.client.StageOptics.*;

/**
 * A step or a wall can be a thin stripe in projector space. A polar fan
 * cannot represent it when the middle of that stripe falls between rays.
 * For nearby discontinuities, walk the actual illuminated voxel faces and
 * project the iris onto them. No side effects, chunk loads or additional rays.
 */
final class LightFootprint {
    static final int STRIDE=6; // local XYZ, projected UV, incidence & falloff
    private static final int MAX_TESTS=320, MAX_TILES=128, MAX_PLANES=8;
    final float[] data;
    final int size;
    private LightFootprint(Scratch q) {
        // The renderer can retain old frames. Only publish the finished
        // vertices, never a mutable work buffer or its spare capacity.
        size=q.size;
        data=Arrays.copyOf(q.vertices,size);
    }
    static final class Scratch {
        final float[] vertices=new float[MAX_TILES*4*STRIDE];
        int size;
        void vertex(float x,float y,float z,float u,float v,float brightness) {
            vertices[size++]=x;vertices[size++]=y;vertices[size++]=z;
            vertices[size++]=u;vertices[size++]=v;vertices[size++]=brightness;
        }
        final int[] planes=new int[MAX_PLANES],hits=new int[MAX_PLANES],queue=new int[MAX_TESTS],seen=new int[1024];
        final ReceiverPlane receiver=new ReceiverPlane();
        int count,end;
        void offer(int a,int b) {
            if (end>=MAX_TESTS) return;
            int key=(a+32768)<<16 | (b+32768);
            int slot=(key*0x9e3779b9)>>>22;
            while (seen[slot]!=0) {
                if (seen[slot]==key) return;
                slot=(slot+1)&1023;
            }
            seen[slot]=key;
            queue[end++]=key;
        }
    }
    private static final ThreadLocal<Scratch> buffers=ThreadLocal.withInitial(Scratch::new);

    static int at(RoomSampler.Surface world,int axis,int n,int a,int b) {
        return switch(axis) {
            case 0->world.at(n,a,b);
            case 1->world.at(b,n,a);
            default->world.at(a,b,n);
        };
    }
    private static boolean full(int s) {return s>0 && (s&0xfff000)==0;}
    static boolean supports(int s,int face,double edge) {
        if (s<=0) return false;
        double boundary;
        if (full(s)) boundary=face>0?1:0;
        else if (((s>>>12)&3)==Math.abs(face)) boundary=((s>>>(face>0?19:14))&31)*.0625;
        else return false;
        return Math.abs(edge-boundary)<.0001;
    }

    static LightFootprint build(Cone c,RoomSampler.Surface world,BlockPos pos,Vector3f lens,
                                Vector3f right,Vector3f dir,Vector3f back) {
        var q=buffers.get();
        q.count=0;
        float longest=0;
        for(int i=0;i<c.faces.length;i++) {
            if (c.faces[i]==0) continue;
            longest=Math.max(longest,c.depth[i]);
            int j=0;
            while(j<q.count && !c.samePlane(q.planes[j],i)) j++;
            if (j==q.count) {
                if (j==MAX_PLANES) return null;
                q.hits[j]=0;
                q.planes[q.count++]=i;
            }
            q.hits[j]++;
        }
        if (q.count==0 || !c.mixed) return null;
        int[] origin={pos.getX(),pos.getY(),pos.getZ()};
        q.size=0;
        // Extending a sampled pit wall or a range miss across a whole
        // sector can remove several intact blocks. Clip the actual plane
        // before considering the bounded, multi-surface tile walk.
        int best=0;
        for (int i=1;i<q.count;i++) if (q.hits[i]>q.hits[best]) best=i;
        if (q.receiver.build(q,c,q.planes[best],world,origin,lens,right,dir,back)) return new LightFootprint(q);
        if (c.width(longest)>4.25f) return null;
        float shift=APERTURE/(1.62f*c.aim.spread());
        var apex=new Vector3f(lens).fma(-shift,dir);
        q.size=0;
        int checks=0;
        for(int index=0;index<q.count;index++) {
            int point=q.planes[index],face=c.faces[point],axis=Math.abs(face)-1,sign=Integer.signum(face);
            int a=(axis+1)%3,b=(axis+2)%3;
            float plane=(float)(c.planes[point]-origin[axis]);
            int n=(int)Math.floor(plane-sign*.0001f);
            float incident=(apex.get(axis)-plane)*sign;
            if (incident<=.001f) continue;
            q.end=0;
            Arrays.fill(q.seen,0);
            for(int i=0;i<c.faces.length;i++) if (c.samePlane(point,i)) {
                float d=c.depth[i],w=c.width(d),x=c.u(i)*w,z=c.v(i)*w;
                q.offer((int)Math.floor(lens.get(a)+dir.get(a)*d+right.get(a)*x+back.get(a)*z),
                        (int)Math.floor(lens.get(b)+dir.get(b)*d+right.get(b)*x+back.get(b)*z));
            }
            for(int j=0;j<q.end;j++) {
                if (++checks>MAX_TESTS || q.size>=q.vertices.length) return null;
                int key=q.queue[j],ta=(key>>>16)-32768,tb=(key&65535)-32768;
                float da=ta+.5f-lens.get(a),db=tb+.5f-lens.get(b),dn=plane-lens.get(axis);
                float x=right.get(axis)*dn+right.get(a)*da+right.get(b)*db;
                float y=dir.get(axis)*dn+dir.get(a)*da+dir.get(b)*db;
                float z=back.get(axis)*dn+back.get(a)*da+back.get(b)*db;
                float radius=c.width(y+.71f)+.71f;
                if (y<-.71f || y>c.range+.71f || x*x+z*z>radius*radius) continue;
                int block=at(world,axis,n+origin[axis],ta+origin[a],tb+origin[b]);
                if (!supports(block,face,plane-n)) continue;
                if (full(block) && full(at(world,axis,n+origin[axis]+sign,ta+origin[a],tb+origin[b]))) continue;
                q.offer(ta-1,tb);q.offer(ta+1,tb);q.offer(ta,tb-1);q.offer(ta,tb+1);
                // At normal incidence a block is a single quad. Subdivide
                // glancing projections where UV changes fastest across it.
                int sub=y<1.25f?2:1;
                if (q.size+sub*sub*4*STRIDE>q.vertices.length) return null;
                for(int u=0;u<sub;u++) for(int v=0;v<sub;v++) {
                    float l=(float)u/sub-.5f,h=(float)v/sub-.5f;
                    for(int k=0;k<4;k++) {
                        float du=l+(k==1 || k==2?1f/sub:0);
                        float dv=h+((k>=2)==(sign>0)?1f/sub:0);
                        float px=x+right.get(a)*du+right.get(b)*dv;
                        float py=y+dir.get(a)*du+dir.get(b)*dv;
                        float pz=z+back.get(a)*du+back.get(b)*dv;
                        float w=c.width(Math.max(py,0));
                        float strength=0;
                        if (py>0 && py<=c.range && !shadowed(q,c,world,origin,apex,point,axis,plane,ta+.5f+du,tb+.5f+dv)) {
                            float grazing=Math.min(1,incident/(py+shift));
                            strength=(float)Math.sqrt(grazing)/(1+.0019f*py*py);
                        }
                        // Lift along the receiving normal, including grazing light.
                        float bias=sign*(.002f+.00017f*py);
                        q.vertex(px+bias*right.get(axis),py+bias*dir.get(axis),pz+bias*back.get(axis),
                            .5f+px*.495f/w,.5f+pz*.495f/w,strength);
                    }
                }
            }
        }
        return q.size==0?null:new LightFootprint(q);
    }
    /** Intersect the candidate against the other sampled planes. A plane
     * can cast a shadow only where the matching voxel is really present. */
    private static boolean shadowed(Scratch q,Cone c,RoomSampler.Surface world,int[] origin,
                                    Vector3f eye,int point,int axis,float n,float a,float b) {
        for(int i=0;i<q.count;i++) {
            int sample=q.planes[i];
            if (sample==point) continue;
            int face=c.faces[sample],s=Math.abs(face)-1;
            float p=(float)(c.planes[sample]-origin[s]);
            int turn=(s+3-axis)%3;
            float delta=(turn==0?n:turn==1?a:b)-eye.get(s);
            if (Math.abs(delta)<.0001f) continue;
            float t=(p-eye.get(s))/delta;
            if (t<=0 || t>=.9999f) continue;
            int x=(s+1)%3,y=(s+2)%3;
            int ta=(int)Math.floor(eye.get(x)+t*((turn==0?a:turn==1?b:n)-eye.get(x)));
            int tb=(int)Math.floor(eye.get(y)+t*((turn==0?b:turn==1?n:a)-eye.get(y)));
            int cell=(int)Math.floor(p-Integer.signum(face)*.0001f);
            int block=at(world,s,cell+origin[s],ta+origin[x],tb+origin[y]);
            if (supports(block,face,p-cell)) return true;
        }
        return false;
    }
}
