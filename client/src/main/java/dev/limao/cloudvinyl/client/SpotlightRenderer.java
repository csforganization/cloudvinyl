package dev.limao.cloudvinyl.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import dev.limao.cloudvinyl.CloudVinyl;
import dev.limao.cloudvinyl.SpotlightBlock;
import dev.limao.cloudvinyl.SpotlightEntity;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.IdentityHashMap;
import java.util.Map;
import static dev.limao.cloudvinyl.client.StageOptics.*;

/** The moving head uses vanilla entity geometry. World light is batched
 * after transparency for both the analytic and layered paths. */
final class SpotlightRenderer implements BlockEntityRenderer<SpotlightEntity,SpotlightRenderer.State> {
    static final Identifier HEAD=CloudVinyl.id("textures/entity/spotlight.png");
    static final Identifier BEAM=CloudVinyl.id("textures/entity/shaft.png");
    static final Identifier MIST=CloudVinyl.id("textures/entity/mist.png");
    static final Identifier GLOW=CloudVinyl.id("textures/entity/glow.png");
    static final Identifier SPOT=CloudVinyl.id("textures/entity/pool.png");
    private static final int WHITE=0xffffffff,BRIGHT=0xf000f0;
    private static final Quaternionfc[] MOUNTS=new Quaternionfc[Direction.values().length];
    static {for (var face:Direction.values()) MOUNTS[face.ordinal()]=face.getRotation();}
    // mulPose consumes the quaternion immediately. Only the resulting
    // pose, never these temporaries, crosses the render queue.
    private static final ThreadLocal<Quaternionf> angles=ThreadLocal.withInitial(Quaternionf::new);
    private static final RoomSampler.World blocks=new RoomSampler.World();
    private static final VoxelRay ray=new VoxelRay();
    private static final LightGrid optical=new LightGrid(blocks);
    private static long geometry;
    static void changed() {geometry++;}
    private static final Map<SpotlightEntity,Cache> cache=new IdentityHashMap<>();
    private static final class Cache {
        final Budget.Ticket ticket=new Budget.Ticket();
        long at,revision;
        Cone cone;
        int run;
        SpotlightEntity.Mode mode;
        Direction mount;
    }
    private static long now;
    private static final Budget budget=new Budget();
    static void frame(long time) {now=time;budget.begin(ClientPlatform.ANDROID?128:416);}
    static void forget(SpotlightEntity lamp) {
        var old=cache.remove(lamp);
        if (old!=null) old.ticket.discard();
    }
    static void reset() {cache.clear();blocks.reset();budget.clear();optical.invalidate();}
    /** A delayed chunk rebuild (e.g. Sodium) may still submit an old
     * block entity after Fabric has already sent its unload event. */
    static void prune(ClientLevel level) {
        if (cache.isEmpty()) return;
        if (!Preferences.data.stageLights || !CloudClient.catalog.spotlights) {
            reset();
            return;
        }
        for (var it=cache.entrySet().iterator();it.hasNext();) {
            var entry=it.next();
            var lamp=entry.getKey();
            if (lamp.isRemoved() || lamp.getLevel()!=level || !lamp.active()) {
                entry.getValue().ticket.discard();
                it.remove();
            }
        }
    }
    static final class State extends BlockEntityRenderState {
        Direction mount;
        float pan,tilt,strength;
        boolean cull;
        float eyeX,eyeY,eyeZ,tiltY,tiltZ;
        float viewZ;
        float vx,vz,along,radial,drift,phase,sideWeight,viewY;
        int slices;
        int tint;
        Cone cone;
    }
    @Override public State createRenderState() {return new State();}
    @Override public boolean shouldRenderOffScreen() {return true;}
    @Override public int getViewDistance() {return Math.max(64,CloudClient.catalog.spotlightRange+24);}
    @Override public boolean shouldRender(SpotlightEntity lamp,Vec3 camera) {
        double range=lamp.active()?getViewDistance():52;
        return lamp.getBlockPos().distToCenterSqr(camera)<range*range;
    }
    @Override public void extractRenderState(SpotlightEntity lamp,State state,float partial,Vec3 camera,
                                             ModelFeatureRenderer.CrumblingOverlay cracks) {
        BlockEntityRenderer.super.extractRenderState(lamp,state,partial,camera,cracks);
        state.mount=lamp.getBlockState().getValue(SpotlightBlock.FACING);
        var show=DanceStage.show(lamp.run());
        if (lamp.isRemoved() || !lamp.active() || show==null || !CloudClient.catalog.spotlights || !Preferences.data.stageLights
                || !(lamp.getLevel() instanceof ClientLevel level)) {
            state.pan=0;state.tilt=.28f;state.cone=null;state.strength=0;state.tint=0x87aab6;
            forget(lamp);view(state,camera);return;
        }
        int bank=bank(state.blockPos);
        boolean calm=Preferences.data.calmLights;
        var p=show.pulse;
        state.strength=calm?.63f:.39f+.23f*p.level()+.30f*p.flash()+.08f*p.highs();
        state.tint=color(bank,show.time,p,calm);
        double d2=state.blockPos.distToCenterSqr(camera);
        boolean detail=!ClientPlatform.ANDROID && d2<28*28;
        int interval=d2>55*55?116:d2>28*28?55:ClientPlatform.ANDROID?50:21;
        int range=CloudClient.catalog.spotlightRange;
        var c=cache.computeIfAbsent(lamp,k->new Cache());
        boolean changed=c.run!=lamp.run() || c.mode!=lamp.mode() || c.mount!=state.mount ||
            c.cone!=null && c.cone.range!=range;
        if (changed) c.cone=null;
        // A fixed lamp can pulse in intensity without moving its iris. The
        // immutable snapshot stays valid until a block, chunk, or setting
        // changes. Periodically check again in worlds edited by other mods.
        boolean stable=c.cone!=null && c.mode==SpotlightEntity.Mode.FIXED && c.revision==geometry
            && (!detail || c.cone.rings==2) && c.cone.aim.spread()==fixedSpread(p,calm)
            && now>=c.at && now-c.at<500;
        int rays=!stable && (c.cone==null || now-c.at>=interval)?budget.claim(c.ticket,detail):0;
        if (rays>0) {
            var aim=aim(state.mount,lamp.mode(),bank,show.time,p,calm);
            optical.begin(now,geometry);
            blocks.bind(level);
            try {c.cone=trace(state.blockPos,state.mount,aim,range,rays==25,optical,ray);}
            finally {blocks.release();}
            c.at=now;c.revision=geometry;c.run=lamp.run();c.mode=lamp.mode();c.mount=state.mount;
        }
        state.cone=c.cone;
        if (c.cone!=null) {
            state.pan=c.cone.aim.pan();state.tilt=c.cone.aim.tilt();
            state.slices=d2>48*48?1:detail?5:3;
            state.drift=(float)((show.time*.087+bank*.317)%1);
        }
        view(state,camera);
    }
    private static void view(State state,Vec3 camera) {
        var at=state.blockPos;
        state.cull=at.distToCenterSqr(camera)>2.25 && BeamShader.cullHousing(HEAD);
        if (state.cull || state.cone!=null) {
            var eye=new Vector3f((float)(camera.x-at.getX()-.5-state.mount.getStepX()*PIVOT),
                (float)(camera.y-at.getY()-.5-state.mount.getStepY()*PIVOT),
                (float)(camera.z-at.getZ()-.5-state.mount.getStepZ()*PIVOT));
            var rotation=state.mount.getRotation().rotateY(state.pan);
            rotation.transformInverse(eye);
            state.eyeX=16*eye.x;state.eyeY=16*eye.y;state.eyeZ=16*eye.z;
            // Rotation about the hinge leaves the lens-local X unchanged.
            eye.rotateX(-state.tilt);
            state.tiltY=16*eye.y;state.tiltZ=16*eye.z;
        }
    }
    /** Resolve the angle once, when the actual world projection is known.
     * Without a shift reuse the housing's local eye (model units are 1/16). */
    static void aimView(State state,Vector3f eye) {
        float x=eye==null?state.eyeX/16:eye.x;
        float y=eye==null?state.tiltY/16-LENS:eye.y;
        float z=eye==null?state.tiltZ/16:eye.z;
        state.viewY=y;
        float transverse=(float)Math.sqrt(x*x+z*z);
        state.viewZ=transverse;
        state.vx=transverse>.0001f?x/transverse:1;
        state.vz=transverse>.0001f?z/transverse:0;
        float length=Math.max(.001f,(float)Math.sqrt(x*x+y*y+z*z));
        state.along=y/length;state.radial=transverse/length;
        state.phase=phase(state.along);
        state.sideWeight=smooth((state.radial-.055f)*2.7f);
    }
    @Override public void submit(State s,PoseStack pose,SubmitNodeCollector out,CameraRenderState camera) {
        // A ceiling lamp can be out of frame while its shaft and pool
        // occupy most of the display. Cull only the metal housing, using
        // an envelope that contains its full pan/tilt sweep on every mount.
        boolean housing=!s.cull || camera==null || camera.cullFrustum==null ||
            camera.isFrustumCaptured || camera.isPanoramicMode || camera.cullFrustum.isVisible(
                new AABB(s.blockPos.getX()-.25,s.blockPos.getY()-.25,s.blockPos.getZ()-.25,
                    s.blockPos.getX()+1.25,s.blockPos.getY()+1.25,s.blockPos.getZ()+1.25));
        if (!housing && s.cone==null) return;
        pose.pushPose();
        pose.translate(.5f,.5f,.5f);
        pose.mulPose(MOUNTS[s.mount.ordinal()]);
        pose.translate(0,PIVOT,0);
        var rotation=angles.get();
        if (s.pan!=0) pose.mulPose(rotation.rotationY(s.pan));
        if (housing) out.submitCustomGeometry(pose,BeamShader.head(),(p,b)->{
            var mesh=LampMesh.begin(p,s,false);
            // Spinning yoke, bearing housings and brass hinge caps.
            mesh.box(p,b,-5,-5.4f,-2,5,-4,2,0,s.lightCoords);
            for (int side=-1;side<=1;side+=2) {
                float x=side*5.2f;
                mesh.box(p,b,x-.81f,-4.65f,-1.7f,x+.81f,1.4f,1.7f,0,s.lightCoords);
                mesh.box(p,b,x-1,-1.48f,-1.48f,x+1,1.48f,1.48f,2,s.lightCoords);
            }
        });
        if (s.tilt!=0) pose.mulPose(rotation.rotationX(s.tilt));
        if (housing) out.submitCustomGeometry(pose,BeamShader.head(),(p,b)->{
            var mesh=LampMesh.begin(p,s,true);
            mesh.box(p,b,-4.38f,-3.6f,-3.75f,4.38f,2.9f,3.75f,1,s.lightCoords);
            mesh.box(p,b,-3.6f,-4.45f,-3,3.6f,-3.58f,3,0,s.lightCoords);
            mesh.box(p,b,-4,2.85f,-3.5f,4,3.55f,3.5f,2,s.lightCoords);
            mesh.box(p,b,-3.66f,3.54f,-3.33f,3.66f,4.72f,3.33f,0,s.lightCoords);
            int lens=s.strength>0?blend(s.tint,0xffffff,.54f):0x76a7b5;
            mesh.lens(p,b,0xff000000|lens,s.strength>0?BRIGHT:s.lightCoords);
        });
        if (s.cone!=null && s.strength>0) {
            // Extraction may have used a previous resource generation. Resolve
            // the pipeline on the render thread immediately before submission.
            var shader=BeamShader.available(now);
            if (BeamShader.shadowPass()) {pose.popPose();return;}
            pose.translate(0,LENS,0);
            if (BeamShader.defer(pose.last(),s)) {pose.popPose();return;}
            aimView(s,null);
            if (shader!=null) out.submitCustomGeometry(pose,shader,(p,b)->BeamShader.draw(p,b,s));
            else {
                if (s.sideWeight>.001f) out.submitCustomGeometry(pose,BeamShader.shaft(),(p,b)->shaft(p,b,s));
                if (s.sideWeight<.999f) out.submitCustomGeometry(pose,BeamShader.mist(),(p,b)->axial(p,b,s));
            }
            if (s.along>-.06f) out.submitCustomGeometry(pose,BeamShader.glow(),(p,b)->halo(p,b,s));
            if (s.cone.hasReceiver()) {
                var surface=BeamShader.ground(shader!=null);
                out.submitCustomGeometry(pose,surface,BeamShader.projects(surface)?(p,b)->project(p,b,s):(p,b)->pool(p,b,s));
            }
        }
        pose.popPose();
    }
    private static int alpha(int rgb,float a) {return rgb|Math.clamp(Math.round(a),0,255)<<24;}
    private static float smooth(float x) {
        x=Math.clamp(x,0f,1f);
        return x*x*(3-2*x);
    }
    /** Diffuse air plus a forward lobe of the Henyey-Greenstein phase function. */
    static float phase(float cosine) {
        float g=.53f,t=1+g*g-2*g*Math.clamp(cosine,-1f,1f);
        return .73f+.36f*(1-g*g)/(t*(float)Math.sqrt(t));
    }
    private static float air(float d) {return 1/(1+.088f*d+.0033f*d*d);}
    static void shaft(PoseStack.Pose p,VertexConsumer b,State s) {
        if (s.sideWeight<=.001f) return;
        // Integrate through the cone from back to front. A section follows
        // the camera's azimuth, so moving around a beam never reveals an X.
        // Axial and transverse slices crossfade at shallow viewing angles.
        var c=s.cone;
        float intensity=s.strength*s.sideWeight*s.phase;
        int layers=s.slices;
        float step=2f/layers;
        for (int j=0;j<layers;j++) {
            float z=(j+.5f)*step-1, half=(float)Math.sqrt(1-z*z);
            float u=s.vx*z-s.vz*half,v=s.vz*z+s.vx*half;
            float x=s.vx*z+s.vz*half,y=s.vz*z-s.vx*half;
            float cu=s.vx*z,cv=s.vz*z;
            float left=c.stop(u,v),right=c.stop(x,y),center=c.stop(cu,cv);
            if (center<=.01f) continue;
            float density=layers==1?1:step*(.68f/(1+5*z*z)+.71f/(1+18*z*z));
            float a=198*intensity*density;
            float drift=s.drift+j*.231f;
            int first=alpha(blend(s.tint,WHITE,.54f),a);
            int mid=alpha(blend(s.tint,WHITE,.13f),a*.87f*air(.26f*center));
            int last=alpha(s.tint,a*.72f*air(center));
            section(p,b,c,u,v,cu,cv,left,center,0,.26f,.005f,.5f,drift,first,mid);
            section(p,b,c,cu,cv,x,y,center,right,0,.26f,.5f,.995f,drift,first,mid);
            section(p,b,c,u,v,cu,cv,left,center,.26f,.91f,.005f,.5f,drift,mid,last);
            section(p,b,c,cu,cv,x,y,center,right,.26f,.91f,.5f,.995f,drift,mid,last);
            // Let the surface decal take over the last part of the illuminated
            // air. A slice ending on a step must never leave a hard silhouette.
            section(p,b,c,u,v,cu,cv,left,center,.91f,1,.005f,.5f,drift,last,s.tint);
            section(p,b,c,cu,cv,x,y,center,right,.91f,1,.5f,.995f,drift,last,s.tint);
        }
    }
    private static void section(PoseStack.Pose p,VertexConsumer b,Cone c,float u,float v,float x,float z,
                                float left,float right,float from,float to,float start,float end,float drift,int a,int d) {
        float nearL=left*from,nearR=right*from,farL=left*to,farR=right*to;
        float n=c.width(nearL),m=c.width(nearR),o=c.width(farR),q=c.width(farL);
        // For an eye on +Z, tangent right is +X. The emitting face points at the eye.
        beamVertex(p,b,u*n,nearL,v*n,start,drift+nearL*.115f,a);
        beamVertex(p,b,x*m,nearR,z*m,end,drift+nearR*.115f,a);
        beamVertex(p,b,x*o,farR,z*o,end,drift+farR*.115f,d);
        beamVertex(p,b,u*q,farL,v*q,start,drift+farL*.115f,d);
    }
    static void axial(PoseStack.Pose p,VertexConsumer b,State s) {
        if (s.sideWeight>=.999f) return;
        int count=s.slices*2+3;
        float length=s.cone.axisDepth();
        for (int i=0;i<SECTORS;i++) length=Math.min(length,s.cone.end(i));
        if (length<=.01f) return;
        float strength=s.phase*s.strength*(1-s.sideWeight)*Math.min(1,length*.48f);
        for (int i=0;i<count;i++) {
            float f=(i+.5f)/count;
            float d=length*f*f;
            float w=s.cone.width(d),z=d<s.viewY?w:-w;
            int color=alpha(blend(s.tint,WHITE,.28f*(1-f)),strength*265/count*air(d));
            beamVertex(p,b,-w,d,-z,0,0,color);
            beamVertex(p,b,-w,d,z,0,1,color);
            beamVertex(p,b,w,d,z,1,1,color);
            beamVertex(p,b,w,d,-z,1,0,color);
        }
    }
    static void halo(PoseStack.Pose p,VertexConsumer b,State s) {
        if (s.along<=-.06f) return;
        // The lens is a local source. Never draw the flare through its housing.
        float focus=smooth((s.along+.06f)*1.3f);
        float w=Math.min(.50f+.38f*focus,s.cone.depth[0]*.7f);
        if (w<=0 || focus<=0) return;
        float x=s.vz*w,z=-s.vx*w,up=s.radial*w,dx=-s.vx*s.along*w,dz=-s.vz*s.along*w;
        int color=alpha(blend(s.tint,WHITE,.25f),s.strength*229*focus);
        beamVertex(p,b,-x-dx,.026f-up,-z-dz,0,0,color);
        beamVertex(p,b, x-dx,.026f-up, z-dz,1,0,color);
        beamVertex(p,b, x+dx,.026f+up, z+dz,1,1,color);
        beamVertex(p,b,-x+dx,.026f+up,-z+dz,0,1,color);
    }
    private static void beamVertex(PoseStack.Pose p,VertexConsumer b,float x,float y,float z,float u,float v,int color) {
        var vtx=p.pose().transformPosition(x,y,z,new Vector3f());
        var n=p.transformNormal(0,1,0,new Vector3f());
        b.addVertex(vtx.x,vtx.y,vtx.z,color,u,v,OverlayTexture.NO_OVERLAY,BRIGHT,n.x,n.y,n.z);
    }
    /** On a planar receiver the outer ring completely defines the spot.
     * Keep the sampled silhouette, and let the fragment shader evaluate
     * the projective divide and distance falloff for every covered pixel. */
    static void project(PoseStack.Pose p,VertexConsumer b,State s) {
        var c=s.cone;
        if (c.receiver>=0) {
            var data=c.footprint.data;
            int slope=Math.round(c.aim.spread()*1.62f*65536);
            for (int k=0;k<c.footprint.size;k+=LightFootprint.STRIDE)
                projectVertex(p,b,data[k],data[k+1],data[k+2],data[k+3],data[k+4],slope,
                        alpha(s.tint,s.strength*196*data[k+5]));
            return;
        }
        if (c.mixed || c.faces[0]==0 || perpendicular(c)) {pool(p,b,s);return;}
        int first=1+(c.rings-1)*SECTORS;
        int slope=Math.round(c.aim.spread()*1.62f*65536);
        int color=alpha(s.tint,s.strength*196);
        for (int i=1;i<SECTORS-1;i+=2) {
            projectVertex(p,b,c,first,0,slope,color);
            projectVertex(p,b,c,first,i,slope,color);
            projectVertex(p,b,c,first,i+1,slope,color);
            projectVertex(p,b,c,first,i+2,slope,color);
        }
    }
    private static void projectVertex(PoseStack.Pose p,VertexConsumer b,Cone c,int first,int i,int slope,int color) {
        float d=c.depth[first+i],w=c.width(d);
        float u=U[i],v=V[i];
        projectVertex(p,b,u*w,d,v*w,.5f+u*.495f,.5f+v*.495f,slope,color);
    }
    private static float biased(float d) {return Math.max(0,d-(.0035f+.00028f*d));}
    private static void projectVertex(PoseStack.Pose p,VertexConsumer b,float x,float d,float z,
                                      float u,float v,int slope,int color) {
        // Negative UV2.x selects projective interpolation. Encoding 128
        // blocks at 240 units per block fits in signed 16-bit light data.
        int packed=slope<<16 | (-1-Math.round(d*240)&65535);
        var pos=p.pose().transformPosition(x,biased(d),z,new Vector3f());
        b.addVertex(pos.x,pos.y,pos.z,color,u,v,OverlayTexture.NO_OVERLAY,packed,0,1,0);
    }
    private static boolean perpendicular(Cone c) {
        return Math.abs(c.slopeU[0])+Math.abs(c.slopeV[0])<.00001f;
    }
    static void pool(PoseStack.Pose p,VertexConsumer b,State s) {
        var c=s.cone;
        if (!c.hasReceiver()) return;
        if (c.footprint!=null) {
            var data=c.footprint.data;
            float light=s.strength*196;
            for(int k=0;k<c.footprint.size;k+=LightFootprint.STRIDE) {
                float d=data[k+1],strength=light*data[k+5];
                if (c.receiver>=0) {strength/=1+.0019f*d*d;d=biased(d);}
                beamVertex(p,b,data[k],d,data[k+2],data[k+3],data[k+4],alpha(s.tint,strength));
            }
            return;
        }
        // A perpendicular projection has affine UVs. One quad covers the
        // entire soft disc, including the rim between the visibility rays.
        if (!c.mixed && c.faces[0]!=0 && perpendicular(c)) {
            float d=c.depth[0];
            point(p,b,s,d,-1,-1,1);point(p,b,s,d,1,-1,1);
            point(p,b,s,d,1,1,1);point(p,b,s,d,-1,1,1);
            return;
        }
        // Project only between coplanar samples. A wall and a floor can
        // receive separate pieces of a spot, never a floating diagonal quad.
        for (int i=0;i<SECTORS;i++) {
            int a=i+1,b1=(i+1)%SECTORS+1;
            triangle(p,b,s,0,a,b1);
            if (c.rings>1) {
                triangle(p,b,s,a,a+SECTORS,b1+SECTORS);
                triangle(p,b,s,a,b1+SECTORS,b1);
            }
        }
    }
    private static void triangle(PoseStack.Pose p,VertexConsumer b,State s,int i,int j,int k) {
        var c=s.cone;
        if (c.samePlane(i,j) && c.samePlane(i,k)) {
            // Beam UV basis is +X, +Z; the cross product faces the lens.
            contact(p,b,s,i);contact(p,b,s,j);contact(p,b,s,k);contact(p,b,s,k);
        } else if (c.samePlane(i,j)) clipped(p,b,s,i,j,k);
        else if (c.samePlane(j,k)) clipped(p,b,s,j,k,i);
        else if (c.samePlane(k,i)) clipped(p,b,s,k,i,j);
        else {
            corner(p,b,s,i,j,k);corner(p,b,s,j,k,i);corner(p,b,s,k,i,j);
        }
    }
    private static void clipped(PoseStack.Pose p,VertexConsumer b,State s,int i,int j,int k) {
        contact(p,b,s,i);contact(p,b,s,j);edge(p,b,s,j,k);edge(p,b,s,i,k);
        corner(p,b,s,k,i,j);
    }
    private static void corner(PoseStack.Pose p,VertexConsumer b,State s,int i,int j,int k) {
        if (s.cone.faces[i]==0) return;
        contact(p,b,s,i);edge(p,b,s,i,j);edge(p,b,s,i,k);contact(p,b,s,i);
    }
    private static void edge(PoseStack.Pose p,VertexConsumer b,State s,int i,int j) {
        var c=s.cone;
        // Complex receivers may have exceeded the tile budget. The range
        // plane still has an exact intersection even on a very steep edge.
        if (c.faces[j]==0 && c.depth[j]==c.range) {
            float q=1/c.width(c.depth[i]),end=c.projected(i,j),limit=1/c.width(c.range);
            if (q>limit && end<=limit) {
                float f=(q-limit)/(q-end);
                point(p,b,s,c.range,c.u(i)+f*(c.u(j)-c.u(i)),c.v(i)+f*(c.v(j)-c.v(i)),0);
                return;
            }
        }
        float split=c.split(i,j);
        float t=split<0?.5f:split;
        float d=c.surface(i,j,t);
        if (d<0 || split<0 && Math.abs(d-c.depth[i])>.9f) {t=0;d=c.depth[i];split=-1;}
        point(p,b,s,d,c.u(i)+t*(c.u(j)-c.u(i)),c.v(i)+t*(c.v(j)-c.v(i)),split<0?0:1);
    }
    private static void contact(PoseStack.Pose p,VertexConsumer b,State s,int n) {
        var c=s.cone;
        point(p,b,s,c.depth[n],c.u(n),c.v(n),1);
    }
    private static void point(PoseStack.Pose p,VertexConsumer b,State s,float d,float u,float v,float weight) {
        float w=s.cone.width(d);
        float a=weight*s.strength*196/(1+.0019f*d*d);
        beamVertex(p,b,u*w,biased(d),v*w,.5f+u*.495f,.5f+v*.495f,alpha(s.tint,a));
    }
}
