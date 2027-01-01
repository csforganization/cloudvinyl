package dev.limao.cloudvinyl.client;

import static dev.limao.cloudvinyl.client.RoomReverb.*;
import static dev.limao.cloudvinyl.client.RoomSampler.*;
import static dev.limao.cloudvinyl.client.AcousticSettings.Parameter.*;

/**
 * Connect a listener to one emitter. Specular returns use finite image
 * sources. Edge paths are verified poly-lines, not a flood fill. A small
 * number of next-event connections join the shared diffuse paths.
 */
final class AcousticPaths {
    enum Route { DIRECT, EDGE, REFLECTED, TRANSMITTED, UNKNOWN }
    record Result(Profile profile,Route route,float loss,int reflections,float extraMs,
                  double x,double y,double z,float steer,AcousticMaterial first,int layers,
                  float liquidMetres,float absorption,float wallMetres,float directHF,
                  float returnGain,float returnHF,double virtualX,double virtualY,double virtualZ) {
        float directGain() {return profile.directGain();}
    }
    static final int MAX_BENDS=BENDS.max;
    private static final double SPEED=343, MS=1000.0/SPEED, EPS=.002;
    // Keep every connected arrival within the same 208 ms early tap window.
    private final AcousticSettings settings;
    private final int maxExtra,maxBends,earlyPaths;
    // Soft per-source limits before starting another optional candidate.
    // Leave space under the shared 2048-read limit to finish both legs of
    // the last reflection, including the checks above liquid surfaces.
    private static final int EDGE_READS=896, RETURN_READS=1408;
    private static final class Probes implements Surface {
        Surface level;
        int reads;
        @Override public int at(int x,int y,int z) {reads++;return level.at(x,y,z);}
        @Override public double[] boxes(int surface) {return level.boxes(surface);}
    }
    private final VoxelRay ray=new VoxelRay();
    private final float wallLoss,edgeLevel,reflectionLevel,adaptation,decayScale;
    AcousticPaths() {this(AcousticSettings.DEFAULT);}
    AcousticPaths(AcousticSettings settings) {
        this.settings=settings;
        maxExtra=settings.get(EXTRA_DISTANCE);
        maxBends=settings.get(BENDS);
        earlyPaths=settings.get(EARLY_PATHS);
        wallLoss=settings.factor(OCCLUSION);
        edgeLevel=settings.factor(DIFFRACTION);
        reflectionLevel=settings.factor(REFLECTIONS);
        adaptation=settings.factor(ADAPTATION);
        decayScale=settings.factor(DECAY);
    }
    // Four specular or diffuse returns, plus a separate ground / early tap.
    private final float[] delay=new float[EARLY_PATHS.max],gain=new float[EARLY_PATHS.max];
    private int count;
    private double ex,ey,ez,sx,sy,sz,direct,via,px,py,pz;
    private float ground,bounce;
    private Route route;
    private final Probes blocks=new Probes();
    private AcousticSketch sketch;
    private boolean redirect;
    private int returns;
    private double weight,wx,wy,wz,highWeight;
    private double edgeWeight,edgeX,edgeY,edgeZ;
    private float aperture,edgeHz;
    private boolean submerged;
    private float directGain,directHF,directHz,returnGain;
    // Weight the first audible surface of a connected path, even for a
    // multi-bounce route. Accumulate offsets to retain world-border precision.
    private void arrival(double x,double y,double z,double length,float energy,float high) {
        if (energy<=0) return;
        double contribution=energy/Math.max(1,length*length);
        weight+=contribution;returns++;
        if (redirect && high>0) highWeight+=contribution*high*AcousticField.airHF(length,settings.factor(AIR_ABSORPTION));
        wx+=(x-ex)*contribution;wy+=(y-ey)*contribution;wz+=(z-ez)*contribution;
    }

    private static double distance(double x,double y,double z) {
        return Math.sqrt(x*x+y*y+z*z);
    }
    private boolean clear(double x,double y,double z,double bx,double by,double bz) {
        return ray.cast(blocks,x,y,z,bx,by,bz,false)==0;
    }
    private boolean choose(Route kind,double length,double x,double y,double z) {
        if (length<via && length>=direct-1e-5 && length-direct<=maxExtra) {
            via=length;route=kind;px=x;py=y;pz=z;
            if (sketch!=null) sketch.bend(x,y,z);
            return true;
        }
        return false;
    }
    /** Connect the two ends of a window, tunnel or stairwell. */
    private void portal(int normal,double entry,double exit,double x,double y,double z) {
        link(normal,normal==0?entry:x,normal==1?entry:y,normal==2?entry:z,
             normal==0?exit:x,normal==1?exit:y,normal==2?exit:z);
    }
    // A short opening between two jambs radiates sound from the adjoining
    // space. A free edge, a deep shaft or an unknown cell is not a doorway.
    private boolean framed(int normal,double x,double y,double z) {
        int ix=(int)Math.floor(x),iy=(int)Math.floor(y),iz=(int)Math.floor(z);
        for (int sign=-1;sign<=1;sign+=2) {
            for (int i=1;i<=6;i++) {
                int block=blocks.at(normal==0?ix:ix+i*sign,iy,normal==0?iz+i*sign:iz);
                if (block<0) return false;
                if (!opening(block)) break;
                if (i==6) return false;
            }
        }
        return true;
    }
    // Elbows, both ends of openings and stair-step edges share this scratch space.
    private final double[][] bends=new double[MAX_BENDS][3];
    private int blockedLeg;
    private int link(int portalAxis,double ax,double ay,double az,double bx,double by,double bz) {
        bends[0][0]=ax;bends[0][1]=ay;bends[0][2]=az;
        bends[1][0]=bx;bends[1][1]=by;bends[1][2]=bz;
        return link(portalAxis,ax==bx && ay==by && az==bz?1:2);
    }
    /** Verify the middle first. A positive result identifies a blocking
     * voxel in ray for the next lateral probe. Cast into every bend so
     * none can be hidden inside a partial block. */
    private int link(int portalAxis,int n) {
        if (n>maxBends) return 0;
        double ax=bends[0][0],ay=bends[0][1],az=bends[0][2];
        double bx=bends[n-1][0],by=bends[n-1][1],bz=bends[n-1][2];
        double approach=distance(ax-ex,ay-ey,az-ez);
        if (approach<.03 || blocks.reads>=EDGE_READS) return 0;
        double span=0;
        for (int i=1;i<n;i++) {
            double[] a=bends[i-1],b=bends[i];
            span+=distance(b[0]-a[0],b[1]-a[1],b[2]-a[2]);
        }
        double length=approach+span+distance(bx-sx,by-sy,bz-sz);
        if ((length-via)*MS>4 || length-direct>maxExtra) return 0;
        float pass=1;
        int hit;
        for (int i=1;i<n;i++) {
            double[] a=bends[i-1],b=bends[i];
            hit=ray.cast(blocks,a[0],a[1],a[2],b[0],b[1],b[2],false);
            if (hit!=0) {blockedLeg=i;return hit;}
            pass*=ray.mediumHF();
        }
        hit=ray.cast(blocks,sx,sy,sz,bx,by,bz,false);
        if (hit!=0) {blockedLeg=n;return hit;}
        pass*=ray.mediumHF();
        hit=ray.cast(blocks,ex,ey,ez,ax,ay,az,false);
        if (hit!=0) {blockedLeg=0;return hit;}
        pass*=ray.mediumHF();
        // Vanilla applies spreading over the direct radius. Only pay for
        // the extra travel here. For an exposed rim use the Fresnel number
        // N(f)=2 * excess distance * f / c, referenced to bass for pressure
        // and to the 1 kHz wavelength for the return filter. A short framed
        // aperture retains the incident room spectrum instead.
        boolean window=(portalAxis==0 || portalAxis==2) && span<=1+3*EPS &&
            framed(portalAxis,(ax+bx)*.5,(ay+by)*.5,(az+bz)*.5);
        double excess=window?0:2*Math.max(0,length-direct)/SPEED;
        pass*=(float)((1+direct)/(1+length)/Math.sqrt(1+80*excess));
        // Nearly simultaneous paths share one tap. Weight the direction by
        // energy and arrival time so a listener underneath the centre of a
        // platform does not hear an arbitrary jump from one side to another.
        double delta=(length-via)*MS;
        if (delta<0) {
            double scale=Math.exp(delta);
            edgeWeight*=scale;edgeX*=scale;edgeY*=scale;edgeZ*=scale;
        }
        double w=pass*pass*Math.exp(-Math.max(0,delta));
        edgeWeight+=w;
        edgeX+=(ax-ex)*w;edgeY+=(ay-ey)*w;edgeZ+=(az-ez)*w;
        if (choose(Route.EDGE,length,ax,ay,az)) {
            aperture=pass;
            edgeHz=(float)((submerged?1450:8500)/Math.sqrt(1+1000*excess))*settings.factor(EDGE_TONE);
            if (sketch!=null) for (int i=1;i<n;i++) sketch.point(bends[i][0],bends[i][1],bends[i][2]);
        }
        return 0;
    }
    private static boolean opening(int block) {
        return block>=0 && (AcousticMaterial.permeable(block) || (block&(LEAVES|VoxelRay.OPEN))!=0);
    }
    // Scratch coordinates belong to the tick-thread tracer, never to the
    // published result. Index by face normal, scan axis and remaining axis.
    private final double[] near=new double[3],far=new double[3];
    private double ear(int axis) {return axis==0?ex:axis==1?ey:ez;}
    private double source(int axis) {return axis==0?sx:axis==1?sy:sz;}
    private void contact(int i,int normal,int lateral,double a,double u) {
        bends[i][normal]=a;bends[i][lateral]=u;
    }
    // Trace just inside the widest storey. Tighten the two bends to the
    // actual extent of its lip and keep an extra bend at either end only
    // when the line to that lip would pass through the narrower storey.
    private boolean stepped(int normal,int lateral,int step,double direction,double first,double last) {
        if (blocks.reads>=EDGE_READS) return false;
        double inset=step*2*EPS;
        double dx=lateral==0?inset:0,dy=lateral==1?inset:0,dz=lateral==2?inset:0;
        if (ray.cast(blocks,near[0]-dx,near[1]-dy,near[2]-dz,far[0]-dx,far[1]-dy,far[2]-dz,true)<=0)
            return false;
        double a=near[normal],b=far[normal],edge=near[lateral];
        double lo=(normal==0?ray.hitX:normal==1?ray.hitY:ray.hitZ)-direction*EPS;
        double hi=a+(b-a)*ray.solidEnd+direction*EPS;
        boolean lower=direction*(lo-a)>EPS,upper=direction*(b-hi)>EPS;
        if (!lower && !upper) return false;
        int n=0;
        double h=ear(normal),u=ear(lateral),k=source(normal),v=source(lateral);
        if (lower && step*(u+(edge-u)*(a-h)/(lo-h)-first)<0)
            contact(n++,normal,lateral,a,first);
        contact(n++,normal,lateral,lo,edge);
        contact(n++,normal,lateral,hi,edge);
        if (upper && step*(v+(edge-v)*(b-k)/(hi-k)-last)<0)
            contact(n++,normal,lateral,b,last);
        while (n<=maxBends && blocks.reads<EDGE_READS) {
            unfold(n,normal,lateral);
            int hit=link(-1,n);
            if (hit==0) return true;
            // A further ledge may hide the next corner. Only insert a
            // measured support on the obstructed leg and recheck the path.
            if (hit<0 || n==maxBends || !ledge(n,normal,lateral,step,direction,edge)) break;
            n++;
        }
        // A less tightly wrapped, two-corner route may still be clear.
        return false;
    }
    private void unfold(int n,int normal,int lateral) {
        int other=3-normal-lateral;
        double h=ear(normal),u=ear(lateral),k=source(normal),v=source(lateral);
        double length=0;
        for (int i=0;i<n;i++) {
            double[] p=bends[i];
            length+=Math.hypot(p[normal]-h,p[lateral]-u);
            h=p[normal];u=p[lateral];p[other]=length;
        }
        length+=Math.hypot(k-h,v-u);
        double slope=(source(other)-ear(other))/length;
        for (int i=0;i<n;i++) bends[i][other]=ear(other)+bends[i][other]*slope;
    }
    private final double[] probe=new double[3],target=new double[3];
    private double hit(int axis) {return axis==0?ray.hitX:axis==1?ray.hitY:ray.hitZ;}
    private boolean ledge(int n,int normal,int lateral,int step,double direction,double outside) {
        if (blocks.reads>=EDGE_READS) return false;
        int i=blockedLeg,other=3-normal-lateral;
        double a=i==0?ear(normal):bends[i-1][normal],b=i==n?source(normal):bends[i][normal];
        double u=i==0?ear(lateral):bends[i-1][lateral],v=i==n?source(lateral):bends[i][lateral];
        if (direction*(b-a)<=2*EPS || Math.abs(v-u)<=EPS) return false;
        // Measure the outermost lateral face at the collision. A small
        // inward offset handles exact voxel boundaries in either direction.
        probe[other]=target[other]=hit(other);
        probe[normal]=target[normal]=hit(normal)+(i==n?-direction:direction)*EPS;
        probe[lateral]=outside;
        target[lateral]=hit(lateral)-step*EPS;
        if (ray.cast(blocks,probe[0],probe[1],probe[2],target[0],target[1],target[2],true)<=0) return false;
        double lip=hit(lateral)+step*EPS;
        if (step*(lip-outside)>EPS || blocks.reads>=EDGE_READS) return false;
        // Approach that lip from the narrower end. This second cast finds
        // the actual near edge of a slab or compound shape, not its cell.
        boolean rising=step*(v-u)>0;
        probe[lateral]=target[lateral]=lip-step*2*EPS;
        probe[normal]=rising?a:b;target[normal]=rising?b:a;
        if (ray.cast(blocks,probe[0],probe[1],probe[2],target[0],target[1],target[2],true)<=0) return false;
        double corner=hit(normal)+(rising?-direction:direction)*EPS;
        if (direction*(corner-a)<=EPS || direction*(b-corner)<=EPS ||
            step*(lip-u-(v-u)*(corner-a)/(b-a))<=0) return false;
        // Rotate the preallocated slots. No allocation while tracing.
        double[] free=bends[n];
        System.arraycopy(bends,i,bends,i+1,n-i);
        bends[i]=free;
        contact(i,normal,lateral,corner,lip);
        return true;
    }
    private void rim(int normal,int lateral,int step,double direction) {
        int other=3-normal-lateral;
        double a=near[normal],b=far[normal];
        double u=near[lateral],v=far[lateral];
        double p=near[other],q=far[other];
        int start=(int)Math.floor(step>0?Math.max(u,v):Math.min(u,v));
        int limit=settings.get(lateral==1?VERTICAL:HORIZONTAL);
        int attempts=0,mx=0,my=0,mz=0,front=0,back=0;
        // Scan just inside the two physical faces. Find a common open
        // column, then run the actual geometry test just outside both rims.
        for (int i=1;i<=limit && blocks.reads<EDGE_READS;i++) {
            int next=start+step*i;
            // A wider intermediate storey may overhang both outer faces.
            // Skip the rest of that obstruction before trying another path.
            if (attempts>0 && !opening(blocks.at(lateral==0?next:mx,lateral==1?next:my,lateral==2?next:mz)))
                continue;
            near[normal]=a+direction*EPS;far[normal]=b-direction*EPS;
            near[other]=p;far[other]=q;
            near[lateral]=far[lateral]=next+.5;
            boolean clearA=opening(cell(near)),clearB=opening(cell(far));
            if (clearA && front==0) front=i;
            if (clearB && back==0) back=i;
            if (!clearA || !clearB) continue;
            double edge=next+.5-step*(.5-EPS);
            near[lateral]=far[lateral]=edge;
            near[normal]=a-direction*EPS;
            far[normal]=b+direction*EPS;
            // Unfold the two parallel edges. The shortest path has one
            // slope along the free axis across all three segments.
            double first=distance(a-ear(normal),edge-ear(lateral),0);
            double last=distance(b-source(normal),edge-source(lateral),0);
            double slope=(source(other)-ear(other))/(first+Math.abs(b-a)+last);
            near[other]=ear(other)+first*slope;far[other]=source(other)-last*slope;
            if ((front!=i || back!=i) &&
                stepped(normal,lateral,step,direction,edge+step*(front-i),edge+step*(back-i))) break;
            if (link(-1,near[0],near[1],near[2],far[0],far[1],far[2])<=0 || ++attempts>=settings.get(RIM_ATTEMPTS)) break;
            mx=ray.x;my=ray.y;mz=ray.z;
        }
        near[normal]=a;far[normal]=b;
        near[lateral]=u;far[lateral]=v;
        near[other]=p;far[other]=q;
    }
    private int cell(double[] p) {
        return blocks.at((int)Math.floor(p[0]),(int)Math.floor(p[1]),(int)Math.floor(p[2]));
    }
    private void around(int x,int y,int z,int face,double hx,double hy,double hz,double end) {
        // Orthogonal elbow candidates also catch a long L-shaped corridor
        // where the opening is entirely out of line of sight of the source.
        if (Math.abs(ex-sx)>.8 && Math.abs(ez-sz)>.8) {
            link(-1,ex,ey,sz,ex,ey,sz);
            link(-1,sx,ey,ez,sx,ey,ez);
        }
        if (maxBends<2) return;
        int axis=Math.abs(face);
        double direction=-Math.signum(face);
        near[0]=hx;near[1]=hy;near[2]=hz;
        far[0]=ex+end*(sx-ex);far[1]=ey+end*(sy-ey);far[2]=ez+end*(sz-ez);
        int normal=axis-1;
        double entry=near[normal]-direction*EPS,exit=far[normal]+direction*EPS;
        if (axis==2 || Math.abs(far[normal]-near[normal])>1+EPS) {
            for (int k=0;k<3;k++) if (k!=normal) {
                rim(normal,k,1,direction);
                rim(normal,k,-1,direction);
            }
            if (route==Route.EDGE) {
                // A nearby stairwell can be off both axes and much shorter
                // than a valid route all the way around the building.
                if (axis==2) offsets(x,y,z,normal,entry,exit);
                return;
            }
        }
        for (int side=0;side<4 && blocks.reads<EDGE_READS;side++) {
            int step=(side&1)==0?1:-1;
            int ax=axis!=1 && side<2?step:0;
            int az=(axis==1 && side<2 || axis==2 && side>=2)?step:0;
            int ay=side>=2 && axis!=2?step:0;
            int limit=settings.get(ay==0?OPENING_RANGE:OPENING_HEIGHT);
            for (int i=1;i<=limit;i++) {
                int cx=x+ax*i,cy=y+ay*i,cz=z+az*i;
                int block=blocks.at(cx,cy,cz);
                if (block<0) break;
                if (!opening(block)) continue;
                // The lateral candidate is centered inside the aperture. A
                // vertical candidate must also clear the top of the barrier.
                double mx=axis==1||ax!=0?cx+.5:Math.clamp(hx,cx+.1,cx+.9);
                double my=axis==2||ay!=0?cy+.5:Math.clamp(hy,cy+.16,cy+.84);
                double mz=axis==3||az!=0?cz+.5:Math.clamp(hz,cz+.1,cz+.9);
                portal(normal,entry,exit,mx,my,mz);
                break;
            }
        }
        if (route!=Route.EDGE) offsets(x,y,z,normal,entry,exit);
    }
    private void offsets(int x,int y,int z,int normal,double entry,double exit) {
        int axis=normal+1;
        // A raised side window or an offset stairwell misses both scan
        // lines. Never infer a path from an empty cell alone.
        int remaining=settings.get(OPENING_CHECKS);
        if (remaining==0) return;
        int width=settings.get(axis==2?SHAFT_RANGE:OPENING_RANGE);
        int height=axis==2?width:settings.get(OPENING_HEIGHT);
        for (int u=1;u<=width;u++) for (int v=1;v<=height;v++) {
            for (int side=0;side<4;side++) {
                if (blocks.reads>=EDGE_READS) return;
                int du=(side&1)==0?u:-u,dv=side<2?v:-v;
                int cx=x+(axis==1?0:du),cy=y+(axis==2?0:dv),cz=z+(axis==1?du:axis==2?dv:0);
                if (!opening(blocks.at(cx,cy,cz))) continue;
                portal(normal,entry,exit,cx+.5,cy+.5,cz+.5);
                if (--remaining==0) return;
            }
        }
    }
    private void add(double length,float pressure) {
        float ms=(float)((length-direct)*MS);
        if (ms>208 || !redirect && (ms<.6f || pressure<.035f)) return;
        // With an obstructed source even a weak bounce can be the only
        // arrival. Attenuate it over the additional travel to the listener.
        if (redirect) pressure*=(float)((1+direct)/(1+length));
        for (int i=0;i<count;i++) if (Math.abs(delay[i]-ms)<1.3f) {
            // Equal-delay symmetric walls must not double the amplitude.
            gain[i]=Math.min(.55f,Math.max(gain[i],pressure)+.17f*Math.min(gain[i],pressure));
            return;
        }
        int i=count;
        if (i==earlyPaths) {
            if (pressure<=gain[i-1]) return;
            i--;
        } else count++;
        while (i>0 && delay[i-1]>ms) {delay[i]=delay[i-1];gain[i]=gain[i-1];i--;}
        delay[i]=ms;gain[i]=pressure;
    }
    private void mirror(int axis,double plane,boolean floor) {
        if (blocks.reads>=RETURN_READS) return;
        double a=axis==1?ex:axis==2?ey:ez,b=axis==1?sx:axis==2?sy:sz;
        double ea=plane-a,sa=plane-b;
        if (ea*sa<.002) return;
        double length=Math.sqrt(direct*direct+4*ea*sa);
        if (length-direct>maxExtra) return;
        double f=ea/(ea+sa);
        double x=axis==1?plane:ex+(sx-ex)*f;
        double y=axis==2?plane:ey+(sy-ey)*f;
        double z=axis==3?plane:ez+(sz-ez)*f;
        double n=Math.copySign(EPS,ea);
        double dx=axis==1?n:0,dy=axis==2?n:0,dz=axis==3?n:0;
        int hit=ray.cast(blocks,ex,ey,ez,x+dx,y+dy,z+dz,false);
        if (hit<=0 || Math.abs(ray.face)!=axis ||
            Math.abs((axis==1?ray.hitX:axis==2?ray.hitY:ray.hitZ)-plane)>.008) return;
        var response=AcousticResponse.of(hit);
        float energy=response.reflection*ray.mediumHF();
        if (!clear(x-dx,y-dy,z-dz,sx,sy,sz)) return;
        energy*=ray.mediumHF();
        float strength=energy*(1-.5f*response.roughness);
        if (strength<.02f) return;
        arrival(x,y,z,length,energy,response.hfGain);
        if (sketch!=null) sketch.echo(x,y,z);
        if (floor && !redirect) {
            ground=strength;
            bounce=(float)Math.clamp((length-direct)*MS,1.2,24);
        } else {
            float weight=redirect?1:(float)(.49+.51*(direct+18)/(length+18));
            add(length,(.05f+.59f*strength)*weight);
        }
        if (redirect && (route==Route.TRANSMITTED || route==Route.REFLECTED))
            choose(Route.REFLECTED,length,x-dx,y-dy,z-dz);
    }
    private void specular(Room ear,int originX,int originY,int originZ) {
        // Distances are relative to the cell where the room was surveyed.
        // Paths update faster than surveys. Recentring them on the moving
        // listener would move the physical walls by a block between scans.
        double x=originX+.5,y=originY+.5,z=originZ+.5;
        var walls=ear.distances();
        if (walls.east()>0) mirror(1,x+walls.east(),false);
        if (walls.west()>0) mirror(1,x-walls.west(),false);
        if (walls.south()>0) mirror(3,z+walls.south(),false);
        if (walls.north()>0) mirror(3,z-walls.north(),false);
        if (ear.ground()>0) mirror(2,y-ear.floor(),true);
        if (ear.enclosure()>0) mirror(2,y+ear.height()-ear.floor(),false);
    }
    private void connect(AcousticField field) {
        if (field==null || !field.ready || field.moved(ex,ey,ez)) return;
        // The image sources already cover first-order returns. Connecting
        // arbitrary points on a flat floor adds spurious delayed copies.
        // Keep the one-bounce search for obstructed sources.
        if (field.order==1 && !redirect) return;
        int remaining=settings.get(route==Route.TRANSMITTED?BLOCKED_CONNECTIONS:CONNECTIONS);
        float minimum=settings.factor(MIN_ENERGY);
        // With even ray counts 14, 28 and 42 a stride of seven repeats nodes.
        int stride=field.paths%7==0?5:7;
        boolean moved=distance(ex-field.originX,ey-field.originY,ez-field.originZ)>.01;
        // The fixed stride distributes candidates over the sphere. Always
        // check the final segment, including the cell next to the reflector.
        for (int i=0;i<field.paths && remaining>0 && blocks.reads<RETURN_READS;i++) {
            int offset=(i*stride%field.paths)*field.order;
            int depth=field.order==1?0:1+i%(field.order-1);
            var node=field.nodes[offset+depth];
            if (node.energy<minimum) continue;
            var first=field.nodes[offset];
            double length=node.distance+distance(node.x-sx,node.y-sy,node.z-sz);
            if (moved) length+=distance(ex-first.x,ey-first.y,ez-first.z)-first.distance;
            if (length-direct>maxExtra) continue;
            remaining--;
            if (!clear(node.x,node.y,node.z,sx,sy,sz)) continue;
            float energy=node.energy*ray.mediumHF();
            if (moved && !clear(ex,ey,ez,first.x,first.y,first.z)) continue;
            arrival(first.x,first.y,first.z,length,energy,node.high);
            add(length,.27f*energy);
            if (redirect && (route==Route.TRANSMITTED || route==Route.REFLECTED)) {
                if (choose(Route.REFLECTED,length,first.x,first.y,first.z) && sketch!=null) {
                    for (int j=1;j<=depth;j++) {
                        var mid=field.nodes[offset+j];sketch.point(mid.x,mid.y,mid.z);
                    }
                }
            }
        }
    }

    Result trace(Surface surface,AcousticField field,Room ear,Profile base,float strength,
                 double x,double y,double z,int bx,int by,int bz) {
        return trace(surface,field,ear,base,strength,x,y,z,bx,by,bz,null);
    }
    Result trace(Surface surface,AcousticField field,Room ear,Profile base,float strength,
                 double x,double y,double z,int bx,int by,int bz,AcousticSketch drawing) {
        return trace(surface,field,ear,base,strength,x,y,z,bx,by,bz,drawing,
            (int)Math.floor(x),(int)Math.floor(y),(int)Math.floor(z));
    }
    Result trace(Surface surface,AcousticField field,Room ear,Profile base,float strength,
                 double x,double y,double z,int bx,int by,int bz,AcousticSketch drawing,int ox,int oy,int oz) {
        return resolve(surface,field,ear,base,strength,x,y,z,bx,by,bz,drawing,false,ox,oy,oz);
    }
    Result firstPage(Surface surface,Profile base,float strength,double x,double y,double z,int bx,int by,int bz) {
        return resolve(surface,null,Room.OPEN,base,strength,x,y,z,bx,by,bz,null,true,0,0,0);
    }
    private Result resolve(Surface surface,AcousticField field,Room ear,Profile base,float strength,
                           double x,double y,double z,int bx,int by,int bz,AcousticSketch drawing,boolean directOnly,
                           int ox,int oy,int oz) {
        blocks.level=surface;blocks.reads=0;sketch=drawing;
        try {
            ex=x;ey=y;ez=z;
            sx=bx+.5;sy=by+.5;sz=bz+.5;
            ray.emitter(bx,by,bz);
            direct=distance(sx-ex,sy-ey,sz-ez);
            via=Double.POSITIVE_INFINITY;
            count=0;ground=bounce=0;
            px=py=pz=0;
            returns=0;weight=wx=wy=wz=highWeight=aperture=0;
            edgeWeight=edgeX=edgeY=edgeZ=0;
            submerged=base.space()==Space.WATER;
            if (sketch!=null) sketch.start(ex,ey,ez);
            int hit=ray.cast(blocks,ex,ey,ez,sx,sy,sz,true);
            if (hit<0) return new Result(base,Route.UNKNOWN,0,0,0,0,0,0,0,AcousticMaterial.UNTAGGED,
                0,0,0,0,1,0,1,0,0,0);
            redirect=hit>0;
            route=hit==0 && ray.layers==0?Route.DIRECT:Route.TRANSMITTED;
            int layers=ray.layers;
            float liquid=(float)ray.liquidMetres,wall=(float)ray.thickness,damp=ray.damping();
            var first=ray.first;
            // Apply the speaker's wall term to amplitude. Vanilla already
            // handles distance, record gain and HRTF, so avoid a second rolloff.
            // Fade optical depth, not raw PCM, below the default strength.
            float effect=Math.min(1,strength/.65f);
            double baseDecay=submerged?.5:.25;
            directGain=(float)Math.pow(.5*Math.pow(baseDecay,.1),wall*wallLoss*effect);
            float pass=ray.high(submerged,wallLoss*settings.factor(WALL_HIGH));
            directHF=(float)Math.pow(submerged?.15*pass:pass,effect);
            directHz=1650/(float)Math.sqrt(Math.max(1,wall*wallLoss))*(1-.42f*ray.damping(wallLoss)*effect);
            float loss=1-pass;
            if (!directOnly && hit>0) {
                if (sketch!=null) sketch.obstruction(ray);
                if (ray.face!=0 && edgeLevel>0 && maxBends>0)
                    around(ray.x,ray.y,ray.z,ray.face,ray.hitX,ray.hitY,ray.hitZ,ray.solidEnd);
            }
            if (!directOnly && reflectionLevel>0) {
                specular(ear,ox,oy,oz);
                connect(field);
            }
            float extra=Double.isFinite(via)?(float)((via-direct)*MS):0;
            float steer=0;
            double vx=px,vy=py,vz=pz;
            // A blocked source may be audible via a single ceiling patch.
            // Use the materials on connected bounces for the early filter,
            // before adding the separately filtered aperture to the send.
            var usable=field!=null && field.ready?field:null;
            float colour=redirect && weight>0?(float)Math.sqrt(highWeight/weight):usable==null?1:usable.hfGain;
            double directWeight=10*Math.pow(submerged?.25:.1,wall*wallLoss);
            if (route==Route.EDGE) {
                // A verified aperture is an additional arrival with its own
                // delay. It must not unfilter the voice passing through stone.
                double edge=4*aperture*edgeLevel;
                steer=(float)(effect*edge/(directWeight+edge+1e-12));
                if (edgeWeight>0) {
                    vx=ex+edgeX/edgeWeight;vy=ey+edgeY/edgeWeight;vz=ez+edgeZ/edgeWeight;
                }
                arrival(px,py,pz,via,aperture*aperture,0);
            } else if (route==Route.REFLECTED && weight>0) {
                vx=ex+wx/weight;vy=ey+wy/weight;vz=ez+wz/weight;
                double indirect=weight/returns*Math.max(1,direct*direct)*reflectionLevel;
                steer=(float)(effect*indirect/(directWeight+indirect));
            }
            // Channel's mean reflected energy and speaker response. Bound the
            // send as on a unity-gain auxiliary low-pass filter.
            double mean=returns==0?0:weight/returns;
            double reverb=Math.sqrt(-Math.expm1(Math.log(.001)*mean));
            if (submerged) reverb=Math.min(1,reverb*1.3);
            returnGain=(float)Math.min(1,3*Math.sqrt(reverb));
            // The scene may retain bulk material statistics during a sweep.
            // connect() still requires nearby, verified reflection points.
            float returnHF=colour*(submerged?.15f:1);
            Profile result=shape(base,loss,usable,extra,effect,strength,colour);
            if (sketch!=null) sketch.point(sx,sy,sz);
            return new Result(result,route,loss,count,extra,px,py,pz,steer,first,layers,liquid,damp,wall,
                directHF,returnGain,returnHF,vx,vy,vz);
        } finally {
            // No client level, chunk, or mutable listener state reaches PCM.
            blocks.level=null;sketch=null;
        }
    }
    private float time(int index,float fallback) { return index<count?delay[index]:fallback; }
    private float level(int index,float fallback) { return index<count?gain[index]:fallback; }
    private float diffuseLate(float tail,float roughness) {
        // In a large hall a strong isolated 100-200 ms return sounds like
        // a second attack. Gradually scatter that energy into the existing
        // diffuse network. Do not move the measured early taps or direct PCM.
        float spread=52-30*roughness,scattered=0;
        for (int i=0;i<count;i++) {
            float late=(delay[i]-settings.get(LATE_START))/spread;
            if (late<=0) continue;
            float original=gain[i];
            gain[i]=original/(1+late*late);
            scattered+=original*original-gain[i]*gain[i];
        }
        return scattered>0 && tail>0?(float)Math.sqrt(tail*tail+scattered):tail;
    }
    private Profile shape(Profile p,float loss,AcousticField field,float extra,float effect,float strength,float colour) {
        var taps=p.pattern();
        float wet=p.wet();
        float follow=field==null || submerged?0:adaptation*field.confidence;
        if (wet==0 && loss<=0 && !redirect && (follow==0 || field.diffuse==0)) return p;
        float decay=p.decaySec(),cutoff=p.cutoffHz(),tone=p.toneHz(),tail=taps.tail();
        float closed=field==null?1:field.closure;
        float energy=field==null?.35f:field.returnEnergy;
        float low=1-directHF;
        // No reflected path crosses a closed partition. Feeding the listener's
        // late field from the clean input here would short-circuit the wall.
        if (redirect && route==Route.TRANSMITTED || reflectionLevel==0 && route!=Route.EDGE) {
            return new Profile(p.space(),0,decay,cutoff,tone*directHF,low,p.warmth(),
                Profile.DRY.pattern(),directGain,directHz);
        }
        tone*=Math.clamp(colour,.04f,2);
        if (field!=null) {
            float absorption=field.absorption;
            // The late field still decays against the whole room lining.
            cutoff*=Math.clamp(field.hfGain,.04f,2);
            // Enclosed profiles already include the lining in their decay
            // time and in the energy of each measured bounce. Applying the
            // average absorption a third time makes a timber hall too dry.
            switch (p.space()) {
                case FIELD,FOREST,CLIFF,WATER -> decay*=1-.23f*absorption;
            }
            tail*=1-.26f*absorption+.09f*field.roughness;
        }
        switch (p.space()) {
            case FIELD,CLIFF,FOREST -> {
                boolean trees=p.space()==Space.FOREST;
                float scatter=trees?.90f:.19f;
                float g=ground>0?.23f+.43f*ground:0;
                float scale=field==null?1:Math.clamp(.60f+1.7f*closed,.71f,1.22f);
                if (count==0 && !trees) tail=0;
                taps=new Pattern(bounce>0?bounce:taps.a(),time(0,taps.b()),time(1,taps.c()),time(2,taps.d()),time(3,taps.e()),taps.pre(),
                    g,level(0,taps.g2()*scatter),-level(1,-taps.g3()*scatter),level(2,taps.g4()*scatter),-level(3,-taps.g5()*scatter),tail*scale);
            }
            case WATER -> {
                float depth=.85f+.3f*closed;
                decay*=depth;
                taps=new Pattern(taps.a(),taps.b(),taps.c(),taps.d(),taps.e(),taps.pre(),
                    taps.g1(),taps.g2(),taps.g3(),taps.g4(),taps.g5(),tail*depth);
            }
            case HALL,ROOM,TUNNEL,CAVE -> {
                // Late energy decays quickly at a wide opening and persists
                // after repeated hard bounces. Keep long axial tunnel echoes.
                if (field!=null) {
                    // Escaping rays determine decay more than the volume of a
                    // single return. A wide opening still shortens the tail.
                    float live=Math.clamp(.63f*closed+.48f*energy,0,1);
                    float length=Math.clamp((field.flight-6)/18,0,1);
                    decay*=Math.clamp(.64f+.44f*live+.06f*length,.67f,1.12f);
                    tail*=Math.clamp(.52f+.65f*live+.08f*length,.58f,1.18f);
                    cutoff*=.78f+.34f*live;
                    // A cavity keeps its distinct rock echoes. Feed the
                    // measured late band into its diffuse field in energy
                    // space, without moving or amplifying the first attack.
                    if (p.space()==Space.CAVE) tail*=(float)Math.sqrt(1+field.lateGain);
                }
                if (p.space()==Space.HALL) tail=diffuseLate(tail,field==null?.35f:field.roughness);
                float first=Math.min(taps.a(),time(0,taps.a()));
                boolean axial=p.space()==Space.TUNNEL;
                int offset=count>0 && first==delay[0]?1:0;
                taps=new Pattern(first,time(offset,taps.b()),axial?taps.c():time(offset+1,taps.c()),
                    time(offset+2,taps.d()),axial?taps.e():time(offset+3,taps.e()),taps.pre(),
                    offset==1?gain[0]:taps.g1(),Math.copySign(level(offset,Math.abs(taps.g2())),taps.g2()),
                    axial?taps.g3():Math.copySign(level(offset+1,Math.abs(taps.g3())),taps.g3()),
                    level(offset+2,taps.g4()),axial?taps.g5():-level(offset+3,-taps.g5()),tail);
            }
        }
        if (follow>0) {
            // A closed hall already accounts for material losses and diffuses
            // late wall hits above. Ease in the second, ray-based estimate
            // there so it doesn't wash out that tail at the default setting.
            // Open halls retain the linear response. Both endpoints are exact.
            if (p.space()==Space.HALL) follow*=1-closed*(1-adaptation*adaptation);
            // Blend the absolute diffuse send, so even spaces with the same
            // coarse label respond to the measured gaps and repeated hits.
            // Keep the verified early delays, including the floor and edges.
            float size=Math.clamp((field.flight-3)/12,0,1);
            float measuredWet=strength*(.22f+.22f*closed)*(float)Math.sqrt(energy);
            float measuredTail=strength*(.32f+.90f*size)*(float)Math.sqrt(field.diffuse*closed);
            float send=wet*taps.tail();
            send+=follow*(measuredTail-send);
            wet+=follow*(measuredWet-wet);
            decay+=follow*(field.decaySec-decay);
            float pre=taps.pre()+follow*(Math.clamp(field.flight*(float)MS,2,55)-taps.pre());
            taps=new Pattern(taps.a(),taps.b(),taps.c(),taps.d(),taps.e(),pre,
                taps.g1(),taps.g2(),taps.g3(),taps.g4(),taps.g5(),wet>0?send/wet:0);
        }
        decay=Math.clamp(decay*decayScale,.08f,4f);
        wet*=reflectionLevel;
        float early=settings.factor(EARLY_GAIN),late=settings.factor(TAIL_GAIN);
        tone*=settings.factor(EARLY_TONE);
        cutoff*=settings.factor(TAIL_TONE);
        float pre=Math.min(209,taps.pre()*settings.factor(PRE_DELAY));
        if (redirect) {
            // Replace abstract room taps with connected arrivals. Set the
            // signal level of the aperture independently of the room send.
            boolean edge=route==Route.EDGE;
            float first=edge?.76f*aperture*effect*edgeLevel:0;
            float scale=returnGain*effect*reflectionLevel;
            // Excite the listener's diffuse field with the energy that
            // actually entered the room. An extra faint reflection must
            // not switch a deeply shadowed source to a full-strength tail.
            float reflected=0;
            for (int i=0;i<count;i++) reflected+=gain[i]*gain[i];
            float diffracted=first*first;
            float send=wet*returnGain*(float)Math.min(1,Math.sqrt(diffracted+reflected*effect*effect));
            if (edge) {
                // The two DSP backends share one return filter. Weight its
                // colour by the energies of the actual early arrivals.
                reflected*=scale*scale*early*early;
                tone=edgeHz+(tone-edgeHz)*reflected/Math.max(1e-12f,reflected+diffracted);
            }
            pre=Math.min(209,Math.min(extra,time(0,extra))+pre);
            scale*=early;
            taps=new Pattern(Math.max(.1f,extra),time(0,1),time(1,1),time(2,1),time(3,1),pre,
                first,level(0,0)*scale,-level(1,0)*scale,level(2,0)*scale,-level(3,0)*scale,send*taps.tail()*late);
            wet=1;
        } else if (returns>0 || early!=1 || late!=1 || earlyPaths<EARLY_PATHS.max || pre!=taps.pre()) {
            // Keep the listener's diffuse room bed independent of early gain.
            // The first slot is reserved for the ground or first arrival.
            float gain=returns>0?early*returnGain:early;
            taps=new Pattern(taps.a(),taps.b(),taps.c(),taps.d(),taps.e(),pre,
                taps.g1()*gain,taps.g2()*gain,earlyPaths>=2?taps.g3()*gain:0,
                earlyPaths>=3?taps.g4()*gain:0,earlyPaths>=4?taps.g5()*gain:0,taps.tail()*late);
        }
        return new Profile(p.space(),wet,decay,cutoff,tone,low,p.warmth(),taps,directGain,directHz);
    }
}
