package dev.limao.cloudvinyl.client;

import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.*;
import com.mojang.blaze3d.platform.BlendFactor;
import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import dev.limao.cloudvinyl.CloudVinyl;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.rendertype.*;
import java.lang.reflect.Method;
import static dev.limao.cloudvinyl.client.StageOptics.*;

/**
 * One analytic integral per visible ray. Only a proxy hull enters the
 * renderer. Its vertex attributes carry all per-lamp data so equal render
 * types batch without a global, mutable uniform or a per-lamp texture.
 */
public final class BeamShader {
    private BeamShader() {}
    private static RenderType type;
    private static RenderType footprint,projector;
    private static boolean checked;
    private static final boolean IRIS=FabricLoader.getInstance().isModLoaded("iris");
    private static final boolean SHADOW_MOD=IRIS || FabricLoader.getInstance().isModLoaded("vitrail");
    private static RenderType head,shaft,mist,glow;
    // Reuse vanilla's four stable results until reload. Shadow renderers
    // may switch render types per pass, so always consult them directly.
    static RenderType head() {
        if (head==null || SHADOW_MOD) head=RenderTypes.entityCutout(SpotlightRenderer.HEAD,false);
        return head;
    }
    static RenderType shaft() {
        if (shaft==null || SHADOW_MOD) shaft=RenderTypes.beaconBeam(SpotlightRenderer.BEAM,true);
        return shaft;
    }
    static RenderType mist() {
        if (mist==null || SHADOW_MOD) mist=RenderTypes.beaconBeam(SpotlightRenderer.MIST,true);
        return mist;
    }
    static RenderType glow() {
        if (glow==null || SHADOW_MOD) glow=RenderTypes.beaconBeam(SpotlightRenderer.GLOW,true);
        return glow;
    }
    private static Boolean opaque;
    static boolean cullHousing(net.minecraft.resources.Identifier head) {
        // An external shadow pass has its own camera. Also retain both
        // sides for resource packs that can replace the opaque metal.
        if (SHADOW_MOD) return false;
        if (opaque==null) opaque=Minecraft.getInstance().getResourceManager().getResourceStack(head).size()==1;
        return opaque;
    }
    private static Method packEnabled,shadow;
    private static final java.util.ArrayList<SpotlightRenderer.State> deferred=new java.util.ArrayList<>();
    private static final java.util.ArrayList<PoseStack.Pose> poses=new java.util.ArrayList<>();
    private static net.minecraft.client.renderer.StagedVertexBuffer beams;
    private static Object api;
    private static boolean unknownIris,postFailed;
    private static long policyAt=Long.MIN_VALUE;
    private static boolean packed;
    // Check the running device. A Vulkan compatibility mod may expose
    // the Iris mod id without providing the OpenGL shader pack API.
    private static String backend;
    private static String backend() {
        if (backend!=null) return backend;
        var gpu=RenderSystem.tryGetDevice();
        if (gpu==null) return "";
        return backend=gpu.getDeviceInfo().backendName();
    }
    private static boolean shaderPack(long now) {
        if (!IRIS || !"OpenGL".equalsIgnoreCase(backend())) return false;
        if (unknownIris) return true;
        if (policyAt==now) return packed;
        policyAt=now;
        try {
            if (packEnabled==null) {
                var iris=Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                api=iris.getMethod("getInstance").invoke(null);
                shadow=iris.getMethod("isRenderingShadowPass");
                packEnabled=iris.getMethod("isShaderPackInUse");
            }
            packed=Boolean.TRUE.equals(packEnabled.invoke(api));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            unknownIris=true;
            return true;
        }
        return packed;
    }
    static String status() {
        if (postFailed) return "光影合成不可用 · 已回退";
        boolean vk="Vulkan".equalsIgnoreCase(backend());
        if (!Preferences.data.beamShader) return vk?"Vulkan · 分层雾光":"兼容模式 · 分层雾光";
        if (checked && type==null) return "着色器不可用 · 已回退";
        if (vk) return "Vulkan · 体积散射";
        if (shaderPack(net.minecraft.util.Util.getMillis()))
            return unknownIris?"光影接口不可用 · 已回退":"光影包 · 体积散射";
        return "光锥体积散射 · 无需光影包";
    }
    public static void reload() {
        checked=packed=unknownIris=postFailed=false;
        type=footprint=projector=null;backend=null;opaque=null;policyAt=Long.MIN_VALUE;
        head=shaft=mist=glow=null;
        world=false;deferred.clear();StageDepth.reset();
    }
    public static void close() {
        reload();poses.clear();
        if (beams!=null) {beams.close();beams=null;}
    }
    static boolean shadowPass() {
        if (!packed || unknownIris) return false;
        try {
            return Boolean.TRUE.equals(shadow.invoke(api));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            unknownIris=true;
            return false;
        }
    }
    private static final BeamView optics=new BeamView();
    private static boolean world;
    public static void beginWorld(org.joml.Matrix4fc projection) {
        deferred.clear();
        optics.begin(projection);
        StageDepth.begin();
        world=true;
    }
    public static boolean active() {return world && !deferred.isEmpty();}
    public static void depth(RenderTarget layer,boolean after) {StageDepth.capture(layer,after);}
    static boolean defer(PoseStack.Pose pose,SpotlightRenderer.State s) {
        if (!world || unknownIris || postFailed) return false;
        int i=deferred.size();
        if (poses.size()<=i) poses.add(new PoseStack.Pose());
        poses.get(i).set(pose);
        deferred.add(s);
        return true;
    }
    /** Batch all cones after terrain, clouds and optional shader composites,
     * while Minecraft still has the level projection and before the hand pass.
     * Both renderers share the frame's solid and translucent depth layers. */
    public static void afterWorld(org.joml.Matrix4fc view) {
        // showTime() can be frozen when Minecraft is paused. Iris hot
        // switching must still be visible to the next extraction.
        policyAt=Long.MIN_VALUE;
        world=false;
        if (deferred.isEmpty()) return;
        var stack=RenderSystem.getModelViewStack();
        stack.pushMatrix();
        try {
            stack.mul(view);
            boolean shifted=optics.shifted(stack);
            for (int i=0;i<deferred.size();i++)
                SpotlightRenderer.aimView(deferred.get(i),shifted?optics.atLens(poses.get(i).pose()):null);
            if (beams==null) beams=new net.minecraft.client.renderer.StagedVertexBuffer(()->"CloudVinyl light cones",16384);
            // Many packs replace beacon shaders with a hard emissive mask.
            // Keep the soft lens, projected footprint and compatibility fog
            // on vanilla programs after the pack has finished compositing.
            boolean analytic=type!=null && Preferences.data.beamShader;
            var shaft=analytic?type:shaft();
            var mist=analytic?null:mist();
            var glow=glow();
            var pool=ground(analytic);
            var a=append(shaft,analytic?BeamShader::draw:SpotlightRenderer::shaft);
            var b=analytic?null:append(mist,SpotlightRenderer::axial);
            var c=append(glow,SpotlightRenderer::halo);
            var d=append(pool,pool==projector?SpotlightRenderer::project:SpotlightRenderer::pool);
            beams.upload();
            render(shaft,a);
            if (!analytic) render(mist,b);
            render(glow,c);
            render(pool,d);
        } catch (RuntimeException | LinkageError ex) {
            CloudVinyl.LOG.warn("射灯与光影合成失败，改用兼容光束",ex);
            postFailed=true;type=null;
        } finally {
            stack.popMatrix();
            deferred.clear();
            if (beams!=null) {
                try {beams.endFrame();}
                catch (RuntimeException | LinkageError ex) {
                    CloudVinyl.LOG.warn("射灯绘制缓冲区不可用，改用兼容光束",ex);
                    postFailed=true;type=null;
                }
            }
        }
    }
    @FunctionalInterface private interface Layer {
        void draw(PoseStack.Pose p,VertexConsumer b,SpotlightRenderer.State s);
    }
    private static net.minecraft.client.renderer.StagedVertexBuffer.Draw append(RenderType layer,Layer draw) {
        var batch=beams.appendDraw(layer.format(),layer.primitiveTopology());
        var builder=beams.getVertexBuilder(batch);
        for (int i=0;i<deferred.size();i++) draw.draw(poses.get(i),builder,deferred.get(i));
        return batch;
    }
    private static void render(RenderType layer,net.minecraft.client.renderer.StagedVertexBuffer.Draw batch) {
        var info=beams.getExecuteInfo(batch);
        if (info!=null) StageDepth.draw(layer.prepare(),info);
    }
    /** Beacon transparency sorts individual quads. On overlapping projections
     * that swaps the top colour at every tessellation edge. Accumulate emitted
     * light without reordering primitives, preserving scene depth and alpha.
     * The standard textured program also works with the volume shader off. */
    static RenderType ground(boolean analytic) {
        if (analytic && projector!=null) return projector;
        if (footprint==null) footprint=surface(false);
        return footprint;
    }
    static boolean projects(RenderType layer) {return layer==projector;}
    private static RenderType surface(boolean custom) {
        String name=custom?"projector":"footprint";
        var id=CloudVinyl.id("core/projector");
        var vanilla=net.minecraft.client.renderer.RenderPipelines.BEACON_BEAM_TRANSLUCENT;
        var builder=RenderPipeline.builder()
            .withLocation(CloudVinyl.id("pipeline/"+name))
            .withVertexShader(custom?id:vanilla.getVertexShader()).withFragmentShader(custom?id:vanilla.getFragmentShader())
            .withVertexBinding(0,vanilla.getVertexFormatBinding(0))
            .withPrimitiveTopology(PrimitiveTopology.QUADS)
            .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL,false))
            .withColorTargetState(new ColorTargetState(new BlendFunction(BlendFactor.SRC_ALPHA,BlendFactor.ONE,
                    BlendFactor.ZERO,BlendFactor.ONE)));
        for (var layout:vanilla.getBindGroupLayouts()) builder.withBindGroupLayout(layout);
        var pipeline=builder.build();
        try {
            if (!RenderSystem.getDevice().precompilePipeline(pipeline,Minecraft.getInstance().getShaderManager()::getShader)
                    .isValid()) throw new IllegalStateException("invalid footprint pipeline");
        } catch (RuntimeException | LinkageError ex) {
            if (custom) throw ex;
            CloudVinyl.LOG.warn("地面光照叠加不可用，使用原版材质并保持整盏灯的绘制顺序",ex);
            pipeline=vanilla;
        }
        return RenderType.create("cloudvinyl_"+name,RenderSetup.builder(pipeline)
            .withTexture("Sampler0",SpotlightRenderer.SPOT).createRenderSetup());
    }
    static RenderType available(long now) {
        if (IRIS) shaderPack(now);
        if (!Preferences.data.beamShader || unknownIris || postFailed) return null;
        if (checked) return type;
        if (!RenderSystem.isOnRenderThread()) return null;
        checked=true;
        try {
            var id=CloudVinyl.id("core/airlight");
            var pipeline=RenderPipeline.builder()
                .withLocation(CloudVinyl.id("pipeline/airlight"))
                .withVertexShader(id).withFragmentShader(id)
                .withBindGroupLayout(BindGroupLayouts.GLOBALS)
                .withBindGroupLayout(BindGroupLayouts.MATRICES_PROJECTION)
                .withBindGroupLayout(BindGroupLayouts.FOG)
                .withVertexBinding(0,DefaultVertexFormat.ENTITY)
                .withPrimitiveTopology(PrimitiveTopology.QUADS)
                .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL,false))
                .withColorTargetState(new ColorTargetState(new BlendFunction(BlendFactor.SRC_ALPHA,BlendFactor.ONE,
                        BlendFactor.ZERO,BlendFactor.ONE))).build();
            // Only this optional pipeline may fail. A broken shader should
            // never cause Minecraft to reject an entire resource pack.
            var program=RenderSystem.getDevice().precompilePipeline(pipeline,Minecraft.getInstance().getShaderManager()::getShader);
            if (!program.isValid()) throw new IllegalStateException("invalid airlight program");
            type=RenderType.create("cloudvinyl_airlight",RenderSetup.builder(pipeline).createRenderSetup());
            CloudVinyl.LOG.info("射灯已启用单次绘制的体积散射 · {}",backend());
        } catch (RuntimeException | LinkageError ex) {
            CloudVinyl.LOG.warn("射灯着色器不可用，改用兼容光束",ex);
            return null;
        }
        try {
            projector=surface(true);
            CloudVinyl.LOG.info("射灯已启用透视投影 · {}",backend());
        } catch (RuntimeException | LinkageError ex) {
            CloudVinyl.LOG.warn("射灯投影着色器不可用，保留分片投影",ex);
        }
        return type;
    }

    /** The circular pupil is invariant to azimuth. Rotate the proxy until
     * the camera is on +Z, reducing the hull to at most two visible quads. */
    static void draw(PoseStack.Pose p,VertexConsumer b,SpotlightRenderer.State s) {
        var cone=s.cone;
        float length=cone.axisDepth();
        if (length<.02f) return;
        float slope=1.62f*cone.aim.spread();
        float distance=length+APERTURE/slope;
        int plane=Math.max(0,cone.receiver);
        float a=cone.slopeU[plane]*distance,d=cone.slopeV[plane]*distance;
        float tiltX=s.vz*a-s.vx*d,tiltZ=s.vx*a+s.vz*d;
        float tilt=(float)Math.hypot(tiltX,tiltZ);
        if (tilt>3.8f || slope*tilt>.76f) {tilt=tiltX=tiltZ=0;}
        float reach=Math.min(cone.range,(length+APERTURE*tilt)/(1-slope*tilt)+.025f);
        float w=APERTURE+.010f,r=w+slope*reach;
        int tint=s.tint|Math.clamp(Math.round(s.strength*255),0,255)<<24;
        float y=s.viewY,z=s.viewZ;
        boolean inside=y>-.15f && y<reach+.15f && z<w+y*slope+.15f;
        var hull=new Hull(p,b,s,tint,slope,tiltX,tiltZ,length,inside);
        if (inside) {
            // The eye crossed the hull. Its entry face would be clipped by
            // the near plane. Inward faces reconstruct the same ray instead.
            float q=.2f;
            hull.side(-q,y-q,z-q,q,y-q,z-q,q,y+q,z-q,-q,y+q,z-q);
            hull.side(q,y-q,z+q,-q,y-q,z+q,-q,y+q,z+q,q,y+q,z+q);
            hull.side(-q,y-q,z+q,-q,y-q,z-q,-q,y+q,z-q,-q,y+q,z+q);
            hull.side(q,y-q,z-q,q,y-q,z+q,q,y+q,z+q,q,y+q,z-q);
            hull.side(-q,y-q,z-q,-q,y-q,z+q,q,y-q,z+q,q,y-q,z-q);
            hull.side(-q,y+q,z+q,-q,y+q,z-q,q,y+q,z-q,q,y+q,z+q);
            return;
        }
        if (z>w+y*slope) hull.side(-w,0,w,w,0,w,r,reach,r,-r,reach,r);
        if (y<0) {
            hull.side(-w,0,-w,w,0,-w,w,0,w,-w,0,w);
            if (w+y*slope<0) {
                hull.side(-w,0,w,-r,reach,r,-r,reach,-r,-w,0,-w);
                hull.side(w,0,-w,r,reach,-r,r,reach,r,w,0,w);
                if (-z>w+y*slope) hull.side(w,0,-w,-w,0,-w,-r,reach,-r,r,reach,-r);
            }
        } else if (y>reach) hull.side(-r,reach,-r,-r,reach,r,r,reach,r,r,reach,-r);
    }
    private record Hull(PoseStack.Pose p,VertexConsumer b,SpotlightRenderer.State s,int color,
                        float slope,float tiltX,float tiltZ,float length,boolean inside) {
        void side(float x,float y,float z,float a,float d,float e,float h,float i,float j,float k,float l,float m) {
            vertex(x,y,z);vertex(a,d,e);vertex(h,i,j);vertex(k,l,m);
        }
        void vertex(float x,float y,float z) {
            var v=b.addVertex(p,s.vz*x+s.vx*z,y,-s.vx*x+s.vz*z).setColor(color);
            if (inside) {
                // All corners are exactly (+/-q,+/-q,+/-q) from the eye.
                // Encode their signs and keep the eye at float precision.
                // Subtracting two rounded positions over 0.2 blocks jitters
                // by several pixels even when the view is otherwise steady.
                v.setUv(s.viewY,s.viewZ).setUv1(x<0?-1:1,-Math.round(240*length))
                    .setUv2(y<s.viewY?-1:1,z<s.viewZ?-1:1);
            } else {
                // At the boundary use the unrounded eye for the direction
                // too. 500 units/block encodes the 0.158 rim exactly and
                // has room for the widest cone out to 128 blocks.
                v.setUv(y-s.viewY,z-s.viewZ).setUv1(Math.round(500*x),Math.round(240*length))
                    .setUv2(Math.round(192*s.viewY),Math.round(192*s.viewZ));
            }
            v.setNormal(tiltX*.25f,tiltZ*.25f,(slope-.18f)*8);
        }
    }
}
