package dev.limao.cloudvinyl.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import org.joml.Vector3f;

/** Rigid parts of a moving head share one normal per face direction and
 * eight corners per cuboid. No scratch storage escapes the draw callback. */
final class LampMesh {
    private static final ThreadLocal<LampMesh> local=ThreadLocal.withInitial(LampMesh::new);
    private final Vector3f[] corners=new Vector3f[8],normal=new Vector3f[6];
    private LampMesh() {
        for (int i=0;i<8;i++) corners[i]=new Vector3f();
        for (int i=0;i<6;i++) normal[i]=new Vector3f();
    }
    private float eyeX,eyeY,eyeZ;
    private boolean all;
    static LampMesh begin(PoseStack.Pose p,SpotlightRenderer.State s,boolean tilt) {
        var m=local.get();
        m.all=!s.cull;
        m.eyeX=s.eyeX;
        m.eyeY=tilt?s.tiltY:s.eyeY;
        m.eyeZ=tilt?s.tiltZ:s.eyeZ;
        for (int i=0;i<6;i++) p.transformNormal(i==4?1:i==5?-1:0,i==0?1:i==1?-1:0,i==2?1:i==3?-1:0,m.normal[i]);
        return m;
    }
    void box(PoseStack.Pose p,VertexConsumer b,float x,float y,float z,float X,float Y,float Z,int tile,int light) {
        var pose=p.pose();
        for (int i=0;i<8;i++) pose.transformPosition(((i&1)==0?x:X)/16,((i&2)==0?y:Y)/16,((i&4)==0?z:Z)/16,corners[i]);
        if (all || eyeY>=Y-.01f) face(b,0,2,6,7,3,tile,-1,light);
        if (all || eyeY<=y+.01f) face(b,1,4,0,1,5,tile,-1,light);
        if (all || eyeZ>=Z-.01f) face(b,2,6,4,5,7,tile,-1,light);
        if (all || eyeZ<=z+.01f) face(b,3,3,1,0,2,tile,-1,light);
        if (all || eyeX>=X-.01f) face(b,4,7,5,1,3,tile,-1,light);
        if (all || eyeX<=x+.01f) face(b,5,2,0,4,6,tile,-1,light);
    }
    void lens(PoseStack.Pose p,VertexConsumer b,int color,int light) {
        for (int i=0;i<4;i++)
            p.pose().transformPosition(i<2?-3f/16:3f/16,4.77f/16,i==1 || i==2?3f/16:-3f/16,corners[i]);
        face(b,0,0,1,2,3,3,color,light);
    }
    private void face(VertexConsumer b,int n,int i,int j,int k,int l,int tile,int color,int light) {
        float u=(tile+.005f)*.25f,v=(tile+.995f)*.25f;
        vertex(b,corners[i],normal[n],u,.005f,color,light);
        vertex(b,corners[j],normal[n],u,.995f,color,light);
        vertex(b,corners[k],normal[n],v,.995f,color,light);
        vertex(b,corners[l],normal[n],v,.005f,color,light);
    }
    private static void vertex(VertexConsumer b,Vector3f v,Vector3f n,float u,float w,int color,int light) {
        b.addVertex(v.x,v.y,v.z).setColor(color).setUv(u,w).setOverlay(OverlayTexture.NO_OVERLAY)
            .setLight(light).setNormal(n.x,n.y,n.z);
    }
}
