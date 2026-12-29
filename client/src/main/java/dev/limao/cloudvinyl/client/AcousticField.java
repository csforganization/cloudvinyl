package dev.limao.cloudvinyl.client;

import static dev.limao.cloudvinyl.client.RoomSampler.*;

/**
 * Reverse paths are shared by every record. Each ray has a fixed low-discrepancy
 * direction and up to three surface bounces. A path that escapes through a hole
 * contributes no more energy. Missing chunks contribute no observations.
 */
final class AcousticField {
    static final int PATHS=24, ORDER=3;
    private static final double[] X=new double[PATHS],Y=new double[PATHS],Z=new double[PATHS];
    static {
        for (int i=0;i<PATHS;i++) {
            // Interlace upper and lower hemispheres in every small batch.
            double y=(i%2==0?1:-1)*(i/2+.5)/(PATHS/2);
            double r=Math.sqrt(1-y*y),theta=(i+.5)*2.399963229728653;
            X[i]=Math.cos(theta)*r;Y[i]=y;Z[i]=Math.sin(theta)*r;
        }
    }
    static final class Node {
        double x,y,z,distance;
        float energy;
    }
    private final VoxelRay ray=new VoxelRay();
    final Node[] nodes=new Node[PATHS*ORDER];
    private int complete,valid,hits,continued,lateFaces;
    double originX,originY,originZ;
    private float pressure,span,journeys,absorbed,scattered,highs,materialWeight,lateWeight;
    // Refreshed as a unit. These values never depend on the number of boxes.
    float closure,returnEnergy,flight,absorption,roughness,hfGain,lateGain;
    boolean ready;
    AcousticField() {
        for (int i=0;i<nodes.length;i++) nodes[i]=new Node();
        ray.diffuse();
    }
    void start(double x,double y,double z) {
        originX=x;originY=y;originZ=z;
        complete=valid=hits=continued=lateFaces=0;
        pressure=span=journeys=absorbed=scattered=highs=materialWeight=lateWeight=0;
        ready=false;
    }
    boolean moved(double x,double y,double z) {
        return !within(x,y,z,1.5);
    }
    boolean within(double x,double y,double z,double radius) {
        double dx=x-originX,dy=y-originY,dz=z-originZ;
        return dx*dx+dy*dy+dz*dz<=radius*radius;
    }
    boolean done() {return complete==PATHS;}
    void advance(Surface surface,int count) {
        int end=Math.min(PATHS,complete+count);
        while (complete<end) {
            int index=complete,offset=index*ORDER;
            double x=originX,y=originY,z=originZ;
            double vx=X[index],vy=Y[index],vz=Z[index];
            double distance=0;
            float energy=1;
            int steps=0,late=0;
            float sum=0,loss=0,diffusion=0,high=0,weights=0,journey=0,later=0;
            boolean unknown=false;
            for (int i=0;i<ORDER;i++) {
                double range=Math.min(50,94-distance);
                if (range<.05) break;
                ray.boundaries=(index+i)%3!=0;
                int hit=ray.cast(surface,x,y,z,x+vx*range,y+vy*range,z+vz*range,false);
                if (hit<=0) {unknown=hit<0;break;}
                double dx=ray.hitX-x,dy=ray.hitY-y,dz=ray.hitZ-z;
                distance+=Math.sqrt(dx*dx+dy*dy+dz*dz);
                // The reflected ray starts just outside the touched face.
                x=ray.hitX-vx*.002;y=ray.hitY-vy*.002;z=ray.hitZ-vz*.002;
                int axis=Math.abs(ray.face);
                if (axis==1) vx=-vx;
                else if (axis==2) vy=-vy;
                else vz=-vz;
                var material=AcousticResponse.of(hit);
                float r=material.roughness;
                // Deterministic cosine-like scattering in the outward hemisphere.
                // Keep the lobe stable when a stationary room is resampled.
                if (r>0) {
                    int j=(index*11+i*7+3)%PATHS;
                    double nx=X[j],ny=Y[j],nz=Z[j];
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
                energy*=material.reflection*ray.mediumHF();
                sum+=energy;
                var node=nodes[offset+i];
                node.x=x;node.y=y;node.z=z;node.distance=distance;node.energy=energy;
                steps++;
            }
            complete++;
            for (int i=unknown?0:steps;i<ORDER;i++) nodes[offset+i].energy=0;
            if (!unknown) {
                valid++;
                if (steps>0) {
                    hits++;
                    continued+=steps-1;
                    pressure+=sum;absorbed+=loss;scattered+=diffusion;highs+=high;materialWeight+=weights;
                    span+=distance;journeys+=journey;
                    lateWeight+=later;lateFaces+=late;
                }
            }
        }
        if (done() && valid>=PATHS/2) {
            closure=(hits+.5f*continued)/(2*valid);
            returnEnergy=pressure/(valid*ORDER);
            int faces=Math.max(1,hits+continued);
            flight=span/faces;
            absorption=absorbed/Math.max(.0001f,materialWeight);
            roughness=scattered/Math.max(.0001f,materialWeight);
            hfGain=materialWeight==0?1:(float)Math.sqrt(Math.pow(.99,journeys/faces)*highs/materialWeight);
            float capture=(hits+continued)/(2f*valid*ORDER);
            lateGain=lateFaces==0?0:20*(float)Math.sqrt(lateWeight/lateFaces)*capture;
            ready=true;
        }
    }
}
