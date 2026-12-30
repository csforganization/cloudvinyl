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
    private static final double MS=1000.0/343, EPS=.002;
    private final VoxelRay ray=new VoxelRay();
    private final float wallLoss,edgeLevel,reflectionLevel,adaptation,decayScale;
    AcousticPaths() {this(AcousticSettings.DEFAULT);}
    AcousticPaths(AcousticSettings settings) {
        wallLoss=settings.factor(OCCLUSION);
        edgeLevel=settings.factor(DIFFRACTION);
        reflectionLevel=settings.factor(REFLECTIONS);
        adaptation=settings.factor(ADAPTATION);
        decayScale=settings.factor(DECAY);
    }
    // Four specular or diffuse returns, plus a separate ground / early tap.
    private final float[] delay=new float[4],gain=new float[4];
    private int count;
    private double ex,ey,ez,sx,sy,sz,direct,via,px,py,pz;
    private float ground,bounce;
    private Route route;
    private Surface blocks;
    private AcousticSketch sketch;
    private boolean redirect;
    private int returns;
    private double weight,wx,wy,wz;
    private float aperture;
    private boolean submerged;
    private float directGain,directHF,directHz,returnGain,returnHF;
    // Weight the first audible surface of a connected path, even for a
    // multi-bounce route. Accumulate offsets to retain world-border precision.
    private void arrival(double x,double y,double z,double length,float energy) {
        if (energy<=0) return;
        double contribution=energy/Math.max(1,length*length);
        weight+=contribution;returns++;
        wx+=(x-ex)*contribution;wy+=(y-ey)*contribution;wz+=(z-ez)*contribution;
    }

    private static double distance(double x,double y,double z) {
        return Math.sqrt(x*x+y*y+z*z);
    }
    private boolean clear(double x,double y,double z,double bx,double by,double bz) {
        return ray.cast(blocks,x,y,z,bx,by,bz,false)==0;
    }
    private boolean choose(Route kind,double length,double x,double y,double z) {
        if (length<via && length>=direct-1e-5 && length-direct<32) {
            via=length;route=kind;px=x;py=y;pz=z;
            if (sketch!=null) sketch.bend(x,y,z);
            return true;
        }
        return false;
    }
    /** Rays must clear both edges of the cell containing the opening. */
    private void portal(double x,double y,double z,double dx,double dy,double dz) {
        double ax=x-dx,ay=y-dy,az=z-dz,bx=x+dx,by=y+dy,bz=z+dz;
        double approach=distance(ax-ex,ay-ey,az-ez);
        if (approach<.03) return;
        double length=approach+2*distance(dx,dy,dz)+distance(bx-sx,by-sy,bz-sz);
        if (length>=via || length-direct>24) return;
        if (!clear(ex,ey,ez,ax,ay,az)) return;
        float pass=ray.mediumHF();
        boolean span=dx!=0 || dy!=0 || dz!=0;
        if (span) {
            if (!clear(ax,ay,az,bx,by,bz)) return;
            pass*=ray.mediumHF();
        }
        if (!clear(bx,by,bz,sx,sy,sz) || !choose(Route.EDGE,length,ax,ay,az)) return;
        aperture=pass*ray.mediumHF();
        if (sketch!=null && span) sketch.point(bx,by,bz);
    }
    private static boolean opening(int block) {
        return block>=0 && (AcousticMaterial.permeable(block) || (block&(LEAVES|VoxelRay.OPEN))!=0);
    }
    private void around(int x,int y,int z,int face,double hx,double hy,double hz) {
        // Orthogonal elbow candidates also catch a long L-shaped corridor
        // where the opening is entirely out of line of sight of the source.
        if (Math.abs(ex-sx)>.8 && Math.abs(ez-sz)>.8) {
            portal(ex,ey,sz,0,0,0);
            portal(sx,ey,ez,0,0,0);
        }
        int axis=Math.abs(face);
        double d=-Math.signum(face)*.515;
        for (int side=0;side<4;side++) {
            int step=(side&1)==0?1:-1;
            int ax=axis!=1 && side<2?step:0;
            int az=(axis==1 && side<2 || axis==2 && side>=2)?step:0;
            int ay=side>=2 && axis!=2?step:0;
            int limit=ay==0?6:2;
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
                portal(mx,my,mz,axis==1?d:0,axis==2?d:0,axis==3?d:0);
                break;
            }
        }
        if (route==Route.EDGE) return;
        // A raised side window or an offset stairwell misses both scan
        // lines. Probe a small patch of the same face, with at most four
        // extra connections. Never infer a path from an empty cell alone.
        int remaining=4;
        for (int u=1;u<=(axis==2?3:5);u++) for (int v=1;v<=(axis==2?3:2);v++) {
            for (int side=0;side<4;side++) {
                int du=(side&1)==0?u:-u,dv=side<2?v:-v;
                int cx=x+(axis==1?0:du),cy=y+(axis==2?0:dv),cz=z+(axis==1?du:axis==2?dv:0);
                if (!opening(blocks.at(cx,cy,cz))) continue;
                portal(cx+.5,cy+.5,cz+.5,axis==1?d:0,axis==2?d:0,axis==3?d:0);
                if (--remaining==0) return;
            }
        }
    }
    private void add(double length,float pressure) {
        float ms=(float)((length-direct)*MS);
        if (ms<.6f || ms>208 || pressure<.035f) return;
        for (int i=0;i<count;i++) if (Math.abs(delay[i]-ms)<1.3f) {
            // Equal-delay symmetric walls must not double the amplitude.
            gain[i]=Math.min(.55f,Math.max(gain[i],pressure)+.17f*Math.min(gain[i],pressure));
            return;
        }
        int i=count;
        if (i==delay.length) {
            if (pressure<=gain[i-1]) return;
            i--;
        } else count++;
        while (i>0 && delay[i-1]>ms) {delay[i]=delay[i-1];gain[i]=gain[i-1];i--;}
        delay[i]=ms;gain[i]=pressure;
    }
    private void mirror(int axis,double plane,boolean floor) {
        double a=axis==1?ex:axis==2?ey:ez,b=axis==1?sx:axis==2?sy:sz;
        double ea=plane-a,sa=plane-b;
        if (ea*sa<.002) return;
        double length=Math.sqrt(direct*direct+4*ea*sa);
        if (length-direct>71) return;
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
        arrival(x,y,z,length,energy);
        if (sketch!=null) sketch.echo(x,y,z);
        if (floor && !redirect) {
            ground=strength;
            bounce=(float)Math.clamp((length-direct)*MS,1.2,24);
        } else {
            float weight=(float)((direct+18)/(length+18));
            add(length,(.05f+.59f*strength)*(.49f+.51f*weight));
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
        int remaining=route==Route.TRANSMITTED?8:3;
        boolean moved=distance(ex-field.originX,ey-field.originY,ez-field.originZ)>.01;
        // The fixed stride distributes candidates over the sphere. Always
        // check the final segment, including the cell next to the reflector.
        for (int i=0;i<field.paths && remaining>0;i++) {
            int offset=(i*7%field.paths)*field.order;
            int depth=field.order==1?0:1+i%(field.order-1);
            var node=field.nodes[offset+depth];
            if (node.energy<.09f) continue;
            var first=field.nodes[offset];
            double length=node.distance+distance(node.x-sx,node.y-sy,node.z-sz);
            if (moved) length+=distance(ex-first.x,ey-first.y,ez-first.z)-first.distance;
            if (length-direct>70) continue;
            remaining--;
            if (!clear(node.x,node.y,node.z,sx,sy,sz)) continue;
            float energy=node.energy*ray.mediumHF();
            if (moved && !clear(ex,ey,ez,first.x,first.y,first.z)) continue;
            arrival(first.x,first.y,first.z,length,energy);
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
        blocks=surface;sketch=drawing;
        try {
            ex=x;ey=y;ez=z;
            sx=bx+.5;sy=by+.5;sz=bz+.5;
            ray.emitter(bx,by,bz);
            direct=distance(sx-ex,sy-ey,sz-ez);
            via=Double.POSITIVE_INFINITY;
            count=0;ground=bounce=0;
            px=py=pz=0;
            returns=0;weight=wx=wy=wz=aperture=0;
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
            float pass=ray.high(submerged,wallLoss);
            directHF=(float)Math.pow(submerged?.15*pass:pass,effect);
            directHz=1650/(float)Math.sqrt(Math.max(1,wall*wallLoss))*(1-.42f*ray.damping(wallLoss)*effect);
            float loss=1-pass;
            if (!directOnly && hit>0) {
                if (sketch!=null) sketch.obstruction(ray);
                if (ray.face!=0 && edgeLevel>0) around(ray.x,ray.y,ray.z,ray.face,ray.hitX,ray.hitY,ray.hitZ);
            }
            if (!directOnly && reflectionLevel>0) {
                specular(ear,ox,oy,oz);
                connect(field);
            }
            float extra=Double.isFinite(via)?(float)((via-direct)*MS):0;
            float steer=0;
            double vx=px,vy=py,vz=pz;
            double directWeight=10*Math.pow(submerged?.25:.1,wall*wallLoss);
            if (route==Route.EDGE) {
                // A verified aperture is an additional arrival with its own
                // delay. It must not unfilter the voice passing through stone.
                aperture*=(float)((1+direct)/(1+via));
                double edgeWeight=4*aperture*edgeLevel;
                steer=(float)(effect*edgeWeight/(directWeight+edgeWeight+1e-12));
                arrival(px,py,pz,via,aperture);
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
            var usable=field!=null && field.ready?field:null;
            returnHF=(usable==null?1:usable.hfGain)*(submerged?.15f:1);
            Profile result=shape(base,loss,usable,extra,effect,strength);
            if (sketch!=null) sketch.point(sx,sy,sz);
            return new Result(result,route,loss,count,extra,px,py,pz,steer,first,layers,liquid,damp,wall,
                directHF,returnGain,returnHF,vx,vy,vz);
        } finally {
            // No client level, chunk, or mutable listener state reaches PCM.
            blocks=null;sketch=null;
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
            float late=(delay[i]-42)/spread;
            if (late<=0) continue;
            float original=gain[i];
            gain[i]=original/(1+late*late);
            scattered+=original*original-gain[i]*gain[i];
        }
        return scattered>0 && tail>0?(float)Math.sqrt(tail*tail+scattered):tail;
    }
    private Profile shape(Profile p,float loss,AcousticField field,float extra,float effect,float strength) {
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
        if (field!=null) {
            float absorption=field.absorption;
            // The room profile already models underwater damping. Scale the
            // return spectrum with the actual path-weighted material response.
            float colour=Math.clamp(field.hfGain,.04f,2);
            cutoff*=colour;
            tone*=colour;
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
        if (redirect) {
            // Replace abstract room taps with connected arrivals. Set the
            // signal level of the aperture independently of the room send.
            float send=wet*returnGain;
            boolean edge=route==Route.EDGE;
            float first=edge?.76f*aperture*effect*edgeLevel:0;
            float scale=returnGain*effect*reflectionLevel;
            float pre=Math.min(209,extra+taps.pre());
            taps=new Pattern(Math.max(.1f,extra),time(0,1),time(1,1),time(2,1),time(3,1),pre,
                first,level(0,0)*scale,-level(1,0)*scale,level(2,0)*scale,-level(3,0)*scale,send*taps.tail());
            wet=1;
            if (edge) tone=Math.max(tone,submerged?1450:8500);
        } else if (returns>0) {
            // Keep the listener's diffuse room bed. Apply the speaker send
            // to the measured early reflections separately from that bed.
            taps=new Pattern(taps.a(),taps.b(),taps.c(),taps.d(),taps.e(),taps.pre(),
                taps.g1()*returnGain,taps.g2()*returnGain,taps.g3()*returnGain,taps.g4()*returnGain,
                taps.g5()*returnGain,taps.tail());
        }
        return new Profile(p.space(),wet,decay,cutoff,tone,low,p.warmth(),taps,directGain,directHz);
    }
}
