package dev.limao.cloudvinyl.client;

import static dev.limao.cloudvinyl.client.RoomSampler.*;
import static dev.limao.cloudvinyl.client.AcousticSettings.Parameter.*;

/**
 * Reverse paths are shared by every record. Each ray has a fixed low-discrepancy
 * direction and a bounded number of bounces. A path that escapes through a hole
 * contributes no more energy. Missing chunks contribute no observations.
 */
final class AcousticField {
    final int paths,order,reach;
    private final int maxLength;
    private final float scatter,airLoss;
    private final double[] dirX,dirY,dirZ;
    static final class Node {
        double x,y,z,distance;
        float energy,high;
    }
    static double airHF(double metres,float loss) {return Math.pow(.99,metres*loss);}
    private final VoxelRay ray=new VoxelRay();
    final Node[] nodes;
    private int complete,valid,hits,continued,lateFaces,escapes;
    double originX,originY,originZ;
    private float pressure,span,journeys,absorbed,scattered,highs,materialWeight,lateWeight;
    private float surviving,repeatEnergy,repeatSpan;
    // Refreshed as a unit. These values never depend on the number of boxes.
    float closure,returnEnergy,flight,absorption,roughness,hfGain,lateGain;
    float decaySec,diffuse,confidence;
    boolean ready;
    AcousticField() {this(AcousticSettings.DEFAULT);}
    AcousticField(AcousticSettings settings) {
        paths=settings.get(RAYS);order=settings.get(BOUNCES);reach=settings.get(RANGE);
        maxLength=settings.get(PATH_LENGTH);scatter=settings.factor(SCATTER);airLoss=settings.factor(AIR_ABSORPTION);
        dirX=new double[paths];dirY=new double[paths];dirZ=new double[paths];
        for (int i=0;i<paths;i++) {
            // Redistribute every resolution over both hemispheres. A prefix
            // of the high quality set would sample only the horizon.
            double y=(i%2==0?1:-1)*(i/2+.5)/(paths/2);
            double r=Math.sqrt(1-y*y),theta=(i+.5)*2.399963229728653;
            dirX[i]=Math.cos(theta)*r;dirY[i]=y;dirZ[i]=Math.sin(theta)*r;
        }
        nodes=new Node[paths*order];
        for (int i=0;i<nodes.length;i++) nodes[i]=new Node();
        ray.diffuse();
    }
    void start(double x,double y,double z) {
        originX=x;originY=y;originZ=z;
        complete=valid=hits=continued=lateFaces=escapes=0;
        pressure=span=journeys=absorbed=scattered=highs=materialWeight=lateWeight=0;
        surviving=repeatEnergy=repeatSpan=0;
        ready=false;
    }
    boolean moved(double x,double y,double z) {
        return !within(x,y,z,1.5);
    }
    boolean within(double x,double y,double z,double radius) {
        double dx=x-originX,dy=y-originY,dz=z-originZ;
        return dx*dx+dy*dy+dz*dz<=radius*radius;
    }
    boolean done() {return complete==paths;}
    void advance(Surface surface,int count) {
        int end=Math.min(paths,complete+count);
        while (complete<end) {
            int index=complete,offset=index*order;
            double x=originX,y=originY,z=originZ;
            double vx=dirX[index],vy=dirY[index],vz=dirZ[index];
            double distance=0;
            float energy=1,spectrum=1;
            int steps=0,late=0;
            float sum=0,loss=0,diffusion=0,high=0,weights=0,journey=0,later=0;
            float retained=0,repeated=0;
            boolean unknown=false,escaped=false;
            for (int i=0;i<order;i++) {
                double range=Math.min(reach,maxLength-distance);
                if (range<.05) break;
                ray.boundaries=(index+i)%3!=0;
                int hit=ray.cast(surface,x,y,z,x+vx*range,y+vy*range,z+vz*range,false);
                if (hit<=0) {
                    unknown=hit<0;
                    // Running out of total path length is not an opening.
                    escaped=hit==0 && range==reach;
                    break;
                }
                double dx=ray.hitX-x,dy=ray.hitY-y,dz=ray.hitZ-z;
                distance+=Math.sqrt(dx*dx+dy*dy+dz*dz);
                // The reflected ray starts just outside the touched face.
                x=ray.hitX-vx*.002;y=ray.hitY-vy*.002;z=ray.hitZ-vz*.002;
                int axis=Math.abs(ray.face);
                if (axis==1) vx=-vx;
                else if (axis==2) vy=-vy;
                else vz=-vz;
                var material=AcousticResponse.of(hit);
                float r=Math.min(1,material.roughness*scatter);
                // Deterministic cosine-like scattering in the outward hemisphere.
                // Keep the lobe stable when a stationary room is resampled.
                if (r>0) {
                    int j=(index*11+i*7+3)%paths;
                    double nx=dirX[j],ny=dirY[j],nz=dirZ[j];
                    if (axis==1) nx=Math.copySign(Math.abs(nx)+.10,ray.face);
                    else if (axis==2) ny=Math.copySign(Math.abs(ny)+.10,ray.face);
                    else nz=Math.copySign(Math.abs(nz)+.10,ray.face);
                    double k=r*.74;
                    vx+=(nx-vx)*k;vy+=(ny-vy)*k;vz+=(nz-vz)*k;
                    double inv=1/Math.sqrt(vx*vx+vy*vy+vz*vz);
                    vx*=inv;vy*=inv;vz*=inv;
                }
                // Channel weights each hit by cumulative journey squared,
                // with a 1 m floor. Path energy is tracked independently.
                journey+=(float)distance;
                float weight=1/Math.max(1,(float)(distance*distance));
                weights+=weight;
                // The 50-100 ms band in Channel is defined by cumulative
                // journey, not by the distance since the most recent hit.
                if (distance>17 && distance<=34) {
                    later+=material.reflection*weight;
                    late++;
                }
                diffusion+=r*weight;loss+=material.absorption*weight;
                high+=material.hfGain*weight;
                // Scatter already changes direction. Each reflection pays
                // the table absorption once, not again at every mix stage.
                float reflect=material.reflection*ray.mediumHF();
                retained+=reflect;
                energy*=reflect;
                spectrum*=material.hfGain;
                if (i>0) repeated+=energy;
                sum+=energy;
                var node=nodes[offset+i];
                node.x=x;node.y=y;node.z=z;node.distance=distance;node.energy=energy;node.high=spectrum;
                steps++;
            }
            complete++;
            for (int i=unknown?0:steps;i<order;i++) nodes[offset+i].energy=0;
            if (!unknown) {
                valid++;
                if (escaped) escapes++;
                if (steps>0) {
                    hits++;
                    surviving+=retained;repeatEnergy+=repeated;
                    repeatSpan+=distance-nodes[offset].distance;
                    continued+=steps-1;
                    pressure+=sum;absorbed+=loss;scattered+=diffusion;highs+=high;materialWeight+=weights;
                    span+=distance;journeys+=journey;
                    lateWeight+=later;lateFaces+=late;
                }
            }
        }
        if (done() && valid>=paths/2) {
            closure=(hits+.5f*continued)/((1+.5f*(order-1))*valid);
            returnEnergy=pressure/(valid*order);
            int faces=Math.max(1,hits+continued);
            flight=span/faces;
            absorption=absorbed/Math.max(.0001f,materialWeight);
            roughness=scattered/Math.max(.0001f,materialWeight);
            hfGain=materialWeight==0?1:(float)Math.sqrt(airHF(journeys/faces,airLoss)*highs/materialWeight);
            float capture=(hits+continued)/(2f*valid*order);
            lateGain=lateFaces==0?0:20*(float)Math.sqrt(lateWeight/lateFaces)*capture;
            // Estimate the free path between surfaces. The first segment
            // starts at the ear, often very close to the floor. Only rely
            // on it when there are too few subsequent flights to average.
            float mean=flight;
            if (continued>0) mean+=Math.min(1,continued/(float)valid)*(repeatSpan/continued-flight);
            // Eyring approximation. Each mean flight takes mean/343 s.
            // A 60 dB energy drop is 1e-6. Escaping segments retain zero,
            // unloaded chunks and unfinished paths make no observation.
            float survival=Math.clamp(surviving/(faces+escapes),.001f,.999f);
            decaySec=(float)Math.clamp(Math.log(1e-6)*mean/(343*Math.log(survival)),.12,3.4);
            // For one bounce, require confirmed hits covering more than a
            // hemisphere. Unknown cells above a floor cannot count as a roof.
            diffuse=order>1?repeatEnergy/(valid*(order-1)):returnEnergy*Math.max(0,2f*hits/paths-1);
            confidence=valid/(float)paths;
            ready=true;
        }
    }
}
