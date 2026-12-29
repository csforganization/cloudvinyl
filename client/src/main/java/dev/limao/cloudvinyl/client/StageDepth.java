package dev.limao.cloudvinyl.client;

import com.mojang.blaze3d.pipeline.*;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.*;
import dev.limao.cloudvinyl.CloudVinyl;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import java.util.IdentityHashMap;
import java.util.List;

/** Keep solid occlusion independent of the transparent terrain and sky.
 * In the usual path the world reuses the same depth attachment. If vanilla
 * renders transparency separately, preserve its layer before it is recycled.
 * All active lamps share one GPU snapshot, never read back to the CPU. */
final class StageDepth {
    private StageDepth() {}
    private static GpuTexture copy;
    private static GpuTextureView view;
    private static boolean captured,separate,failed;
    private static int idleFrames;
    private static final IdentityHashMap<RenderPipeline,RenderPipeline> programs=new IdentityHashMap<>();
    static void begin() {
        if (captured) idleFrames=0;
        else if (copy!=null && ++idleFrames>=180) release();
        captured=false;
    }
    static void reset() {
        failed=captured=false;
        programs.clear();
        release();
    }
    private static void release() {
        idleFrames=0;
        if (view!=null) {view.close();view=null;}
        if (copy!=null) {copy.close();copy=null;}
    }
    static void capture(RenderTarget layer,boolean after) {
        if (captured || failed || (layer!=null)!=after) return;
        var main=Minecraft.getInstance().gameRenderer.mainRenderTarget();
        var target=after?layer:main;
        var src=target.getDepthTexture();
        if (src==null || target.width!=main.width || target.height!=main.height) return;
        try {
            var gpu=RenderSystem.getDevice();
            int w=target.width,h=target.height;
            if (view==null || copy.getWidth(0)!=w || copy.getHeight(0)!=h || copy.getFormat()!=src.getFormat()) {
                release();
                copy=gpu.createTexture("CloudVinyl stage depth",GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_TEXTURE_BINDING|
                        GpuTexture.USAGE_RENDER_ATTACHMENT,src.getFormat(),w,h,1,1);
                view=gpu.createTextureView(copy);
            }
            gpu.createCommandEncoder().copyTextureToTexture(src,copy,0,0,0,0,0,w,h);
            captured=true;separate=after;
        } catch (RuntimeException | LinkageError ex) {
            failed=true;
            CloudVinyl.LOG.warn("无法保留舞台深度，改用场景深度",ex);
        }
    }
    private static RenderPipeline filtered(RenderPipeline base) {
        var shader=base.getFragmentShader();
        boolean textured=shader.equals(RenderPipelines.BEACON_BEAM_TRANSLUCENT.getFragmentShader());
        var builder=RenderPipeline.builder()
            .withLocation(CloudVinyl.id("pipeline/depth/"+base.getLocation().getPath()))
            .withVertexShader(base.getVertexShader())
            .withFragmentShader(textured?CloudVinyl.id("core/layer"):shader)
            .withShaderDefine("CLOUDVINYL_DEPTH")
            .withVertexBinding(0,base.getVertexFormatBinding(0))
            .withPrimitiveTopology(base.getPrimitiveTopology()).withCull(base.isCull())
            .withDepthStencilState(base.getDepthStencilState())
            .withColorTargetState(base.getColorTargetState());
        if (base.getLocation().equals(CloudVinyl.id("pipeline/footprint")) ||
                base.getLocation().equals(CloudVinyl.id("pipeline/projector")))
            builder.withShaderDefine("CLOUDVINYL_RECEIVER");
        for (var layout:base.getBindGroupLayouts()) builder.withBindGroupLayout(layout);
        var pipeline=builder.withBindGroupLayout(BindGroupLayouts.SAMPLER1).build();
        if (!RenderSystem.getDevice().precompilePipeline(pipeline,Minecraft.getInstance().getShaderManager()::getShader)
                .isValid()) throw new IllegalStateException("invalid spotlight depth filter "+shader);
        return pipeline;
    }
    static void draw(PreparedRenderType base,StagedVertexBuffer.ExecuteInfo info) {
        if (captured && !failed && RenderSystem.outputDepthTextureOverride==null && RenderSystem.outputColorTextureOverride==null) {
            var main=Minecraft.getInstance().gameRenderer.mainRenderTarget();
            var depth=main.getDepthTextureView();
            if (depth!=null && copy.getWidth(0)==main.width && copy.getHeight(0)==main.height) {
                try {
                    var pipeline=programs.computeIfAbsent(base.pipeline(),StageDepth::filtered);
                    var sampler=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
                    var medium=new PreparedRenderType.Texture("Sampler1",separate?view:depth,sampler);
                    var textures=base.textures().isEmpty()?List.of(medium):List.of(base.textures().getFirst(),medium);
                    var filtered=new PreparedRenderType(pipeline,base.outputTarget(),base.dynamicTransforms(),base.scissorState(),textures);
                    RenderSystem.outputDepthTextureOverride=separate?depth:view;
                    try {filtered.drawFromBuffer(info);}
                    finally {RenderSystem.outputDepthTextureOverride=null;}
                    return;
                } catch (RuntimeException | LinkageError ex) {
                    failed=true;
                    CloudVinyl.LOG.warn("射灯透光着色器不可用，改用场景深度",ex);
                }
            }
        }
        base.drawFromBuffer(info);
    }
}
