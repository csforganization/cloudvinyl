package dev.limao.cloudvinyl.client;

import org.joml.Vector3f;

import static dev.limao.cloudvinyl.client.StageOptics.*;

/**
 * Clip an oblique spot in projector coordinates. On a receiver plane
 * q = 1 / radius is affine in (u,v). Both the throw limit and the edges of
 * a missing voxel are therefore straight lines here, even at grazing angles.
 * All arrays belong to the extraction thread's scratch, never to a frame.
 */
final class ReceiverPlane {
    private static final int HOLES=4;
    private static final int CAPACITY=(SECTORS+2+4*HOLES+2)*2;
    private final float[] disc=new float[SECTORS*2],strip=new float[CAPACITY],band=new float[CAPACITY];
    private final float[][] work=new float[HOLES*3][CAPACITY];
    private final int[] ha=new int[HOLES],hb=new int[HOLES];
    private final float[] lines=new float[HOLES*4*3];
    private float base,du,dv,slope;
    private int holes,discSize;

    boolean build(LightFootprint.Scratch out,Cone c,int hit,RoomSampler.Surface world,int[] origin,
                  Vector3f lens,Vector3f right,Vector3f dir,Vector3f back) {
        int face=c.faces[hit],axis=Math.abs(face)-1,a=(axis+1)%3,b=(axis+2)%3;
        float plane=(float)(c.planes[hit]-origin[axis]);
        int n=(int)Math.floor(plane-Math.signum(face)*.0001f);
        slope=1.62f*c.aim.spread();
        du=c.slopeU[hit];dv=c.slopeV[hit];
        base=1/c.width(c.depth[hit])-du*c.u(hit)-dv*c.v(hit);
        float far=1/c.width(c.range);
        holes=0;
        int rim=0;
        for (int i=0;i<c.faces.length;i++) {
            if (c.samePlane(i,hit)) continue;
            if (c.faces[i]==0 && c.depth[i]<c.range) return false; // unknown chunk
            float u=c.u(i),v=c.v(i),q=base+du*u+dv*v;
            if (c.faces[i]==0 && q<=far+.000001f) continue;
            // One isolated blocker touching the outside of a wide spot
            // only clips the cap between the neighbouring rim rays.
            // Never extrapolate its wall through the bright interior.
            if (c.faces[i]!=0 && q<=1/c.width(c.depth[i]) &&
                    c.radius(i)==1 && c.width(c.depth[hit])>4.25f) {
                int sector=(i-1)%SECTORS;
                if (Integer.bitCount(rim)>=2 || (rim&(1<<((sector+1)%SECTORS) |
                        1<<((sector+SECTORS-1)%SECTORS)))!=0) return false;
                rim|=1<<sector;
                continue;
            }
            // Use the multi-plane path for nearer steps and real corners.
            if (q<=1/c.width(c.depth[i]) || q>=1/APERTURE) return false;
            float w=1/q,d=(w-APERTURE)/slope;
            int ta=(int)Math.floor(lens.get(a)+dir.get(a)*d+(right.get(a)*u+back.get(a)*v)*w);
            int tb=(int)Math.floor(lens.get(b)+dir.get(b)*d+(right.get(b)*u+back.get(b)*v)*w);
            int k=0;
            while (k<holes && (ha[k]!=ta || hb[k]!=tb)) k++;
            if (k<holes) continue;
            if (k==HOLES) return false;
            int x=ta+origin[a],y=tb+origin[b],z=n+origin[axis];
            // Only subtract bounded openings. Never extend the plane
            // beyond a ledge or an unloaded cell to fill a missing ray.
            if (LightFootprint.at(world,axis,z,x,y)!=0) return false;
            for (int j=0;j<4;j++) {
                int dx=j==0?-1:j==1?1:0,dy=j==2?-1:j==3?1:0;
                if (!LightFootprint.supports(LightFootprint.at(world,axis,z,x+dx,y+dy),face,plane-n)) return false;
            }
            ha[k]=ta;hb[k]=tb;holes++;
            for (int j=0;j<4;j++) {
                int t=j<2?a:b;
                float sign=(j&1)==0?1:-1;
                float delta=lens.get(t)-dir.get(t)*APERTURE/slope-((j<2?ta:tb)+(j&1));
                // q * (world coordinate - edge). Positive values are inside.
                int m=12*k+3*j;
                lines[m]=sign*(delta*base+dir.get(t)/slope);
                lines[m+1]=sign*(delta*du+right.get(t));
                lines[m+2]=sign*(delta*dv+back.get(t));
            }
        }
        float span=(float)Math.sqrt(du*du+dv*dv);
        float low=Math.max(far,base-span),high=base+span;
        if (high<low || high>=1/APERTURE) return false;
        discSize=0;
        for (int i=0;i<SECTORS;i++) if ((rim&(1<<i))==0) {
            disc[discSize++]=U[i];
            disc[discSize++]=V[i];
        }
        // Use short strips of nearly constant depth so the textured
        // fallback also has continuous UVs. Reserve the final strip for
        // fading at the exact range, independently of the ray spacing.
        float feather=1/c.width(c.range-fadeWidth(c));
        float start=Math.max(low,feather);
        if (low<feather && !piece(out,c,low,Math.min(high,feather))) return false;
        if (high>=start) {
            int parts=Math.clamp((int)Math.ceil((high-start)/(.10f*start)),1,8);
            float from=start;
            for (int i=1;i<=parts;i++) {
                float to=i==parts?high:start+(high-start)*i/parts;
                if (!piece(out,c,from,to)) return false;
                from=to;
            }
        }
        if (out.size==0) return false;
        c.receiver=hit;
        c.centreQ=base;
        return true;
    }

    private boolean piece(LightFootprint.Scratch out,Cone c,float min,float max) {
        int n=clip(disc,discSize,strip,base-min,du,dv);
        n=clip(strip,n,band,max-base,-du,-dv);
        return subtract(out,c,band,n,0);
    }

    // Split the polygon into the four disjoint regions outside a hole.
    // Only the interior still needs clipping by its next boundary.
    private boolean subtract(LightFootprint.Scratch out,Cone c,float[] p,int n,int index) {
        if (n<6) return true;
        if (index<holes) {
            int start=index*3;
            for (int j=0;j<4 && n>=6;j++) {
                int m=12*index+3*j;
                float k=lines[m],x=lines[m+1],y=lines[m+2];
                float[] outside=work[start+2];
                int count=clip(p,n,outside,-k,-x,-y);
                if (!subtract(out,c,outside,count,index+1)) return false;
                float[] inside=work[start+(j&1)];
                n=clip(p,n,inside,k,x,y);
                p=inside;
            }
            return true;
        }
        for (int i=2;i+2<n;i+=4) {
            if (out.size+4*LightFootprint.STRIDE>out.vertices.length) return false;
            vertex(out,c,p,0);
            vertex(out,c,p,i);
            vertex(out,c,p,i+2);
            vertex(out,c,p,Math.min(i+4,n-2));
        }
        return true;
    }

    // Sutherland-Hodgman, retaining k + x*u + y*v >= 0. Sizes count floats.
    private static int clip(float[] p,int n,float[] dst,float k,float x,float y) {
        if (n<6) return 0;
        float u=p[n-2],v=p[n-1],a=k+x*u+y*v;
        int size=0;
        for (int i=0;i<n;i+=2) {
            float r=p[i],s=p[i+1],b=k+x*r+y*s;
            if (a<0 && b>0 || a>0 && b<0) {
                float t=a/(a-b);
                dst[size++]=u+t*(r-u);
                dst[size++]=v+t*(s-v);
            }
            if (b>=0) {dst[size++]=r;dst[size++]=s;}
            u=r;v=s;a=b;
        }
        return size;
    }

    private void vertex(LightFootprint.Scratch out,Cone c,float[] p,int i) {
        float u=p[i],v=p[i+1],w=1/(base+du*u+dv*v);
        float d=Math.clamp((w-APERTURE)/slope,0,c.range);
        float fade=Math.min(1,(c.range-d)/fadeWidth(c));
        // The GPU interpolates width and distance before sampling the
        // texture. Keep the same unbiased positions for the layered path.
        out.vertex(u*w,d,v*w,.5f+u*.495f,.5f+v*.495f,fade);
    }

    private static float fadeWidth(Cone c) {return Math.min(2,c.range*.1f);}
}
