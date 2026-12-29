package dev.limao.cloudvinyl.client;

import com.mojang.blaze3d.vertex.*;
import com.sun.management.ThreadMXBean;
import dev.limao.cloudvinyl.SpotlightEntity;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;
import java.util.zip.CRC32C;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/** Test-only replay inside a real client level. Writes the exact production
 * vertices into vanilla buffers, without GPU submission, sleep or network.
 * The first pass is warmup. A rolling checksum also catches missing draws. */
public final class StageBenchmark extends SubmitNodeStorage implements AutoCloseable {
    private static int pinned;
    private static double phase;
    private static final BeatTrack.Pulse steady=new BeatTrack.Pulse(.72f,.08f,.42f,0,0,0,0,500);
    public static void clock(Minecraft mc,double time) {
        phase=time;
        pinned=time<0?0:((SpotlightEntity)mc.level.getBlockEntity(new BlockPos(0,-49,1))).run();
    }
    public static void applyClock() {
        if (pinned==0) return;
        var show=DanceStage.show(pinned);
        if (show!=null) {show.time=phase;show.pulse=steady;}
    }
    private static final int LAMPS=64, FRAMES=240;
    private static final ThreadMXBean CPU=ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    private final PoseStack.Pose[] poses=new PoseStack.Pose[LAMPS*8];
    private final RenderType[] types=new RenderType[poses.length];
    private final CustomGeometryRenderer[] jobs=new CustomGeometryRenderer[poses.length];
    private final ByteBufferBuilder buffer=new ByteBufferBuilder(2*1024*1024);
    private int submitted;
    private final CRC32C digest=new CRC32C(),lighting=new CRC32C();
    private long vertices,tiles,faces;
    private final SpotlightEntity[] lamps=new SpotlightEntity[LAMPS];
    private final SpotlightRenderer.State[] states=new SpotlightRenderer.State[LAMPS];
    private final SpotlightRenderer renderer=new SpotlightRenderer();
    private final PoseStack stack=new PoseStack();
    private final Vec3 camera=new Vec3(.5,-57.38,-10);
    private final CameraRenderState view;
    private final long[] extract=new long[FRAMES],draw=new long[FRAMES],total=new long[FRAMES];
    private long extractHeap,drawHeap;

    private StageBenchmark(Minecraft mc,boolean fixed,boolean floor) {
        view=floor?new CameraRenderState():null;
        if (floor) {
            // Crop the render camera to a horizontal strip looking across
            // the floor. Every ceiling housing is now outside the frustum.
            var projection=new Matrix4f().setOrtho(-12,12,-4,4,.01f,40);
            view.cullFrustum=new Frustum(new Matrix4f().rotateY((float)Math.PI),projection);
            view.cullFrustum.prepare(camera.x,camera.y,camera.z);
            if (!view.cullFrustum.pointInFrustum(.5,-60,0) || view.cullFrustum.pointInFrustum(.5,-49,0))
                throw new IllegalStateException("Invalid floor frustum");
        }
        for (int i=0;i<poses.length;i++) poses[i]=new PoseStack.Pose();
        for (int i=0;i<LAMPS;i++) {
            var p=new BlockPos(i/8*2-7,-49,i%8*2-7);
            if (!(mc.level.getBlockEntity(p) instanceof SpotlightEntity lamp) || !lamp.active()
                || (lamp.mode()==SpotlightEntity.Mode.FIXED)!=fixed) throw new IllegalStateException("Wrong lamp at "+p);
            lamps[i]=lamp;
        }
    }
    @Override public void submitCustomGeometry(PoseStack pose,RenderType type,CustomGeometryRenderer job) {
        poses[submitted].set(pose.last());
        types[submitted]=type;
        jobs[submitted++]=job;
    }
    @Override public void close() {
        buffer.close();
        SpotlightRenderer.reset();
    }
    private void replay(int frame) {
        var show=DanceStage.show(lamps[0].run());
        double t=frame/60.;
        float bass=(float)Math.exp(-10*(t%.5));
        show.time=t;
        show.pulse=new BeatTrack.Pulse(.21f+.71f*bass,.24f,bass,0,0,0,0,500);
        long heap=CPU.getCurrentThreadAllocatedBytes(),start=CPU.getCurrentThreadCpuTime();
        SpotlightRenderer.frame(100000+frame*1000L/60);
        for (int n=0;n<LAMPS;n++) {
            states[n]=renderer.createRenderState();
            renderer.extractRenderState(lamps[n],states[n],0,camera,null);
        }
        long split=CPU.getCurrentThreadCpuTime(),allocated=CPU.getCurrentThreadAllocatedBytes();
        submitted=0;
        for (var s:states) renderer.submit(s,stack,this,view);
        long nanos=CPU.getCurrentThreadCpuTime()-split;
        long bytes=CPU.getCurrentThreadAllocatedBytes()-allocated;
        // Reproduce grouping by RenderType. Allocation by the test collector
        // and checksum are outside the measured geometry loop.
        var housing=BeamShader.head();
        for (int i=0;i<submitted;i++) {
            var type=types[i];
            if (type==null) continue;
            var builder=new BufferBuilder(buffer,type.primitiveTopology(),type.format());
            long h=CPU.getCurrentThreadAllocatedBytes(),at=CPU.getCurrentThreadCpuTime();
            for (int j=i;j<submitted;j++) if (types[j]==type) {
                jobs[j].render(poses[j],builder);types[j]=null;
            }
            nanos+=CPU.getCurrentThreadCpuTime()-at;
            bytes+=CPU.getCurrentThreadAllocatedBytes()-h;
            try(var mesh=builder.build()) {
                if (mesh!=null) {
                    vertices+=mesh.drawState().vertexCount();
                    // ENTITY and BLOCK store three normal bytes followed
                    // by one unwritten padding byte. It is not vertex data.
                    var data=mesh.vertexBuffer();
                    int stride=type.format().getVertexSize();
                    if (type.format()==DefaultVertexFormat.ENTITY || type.format()==DefaultVertexFormat.BLOCK) {
                        for (int k=stride-1;k<data.limit();k+=stride) data.put(k,(byte)0);
                    }
                    if (type!=housing) lighting.update(data.duplicate());
                    digest.update(data);
                }
            }
        }
        for (var state:states) if (state.cone!=null) {
            var c=state.cone;
            if (c.footprint!=null) tiles+=c.footprint.size/24;
            for (int f:c.faces) if (f!=0) faces++;
        }
        extract[frame]=split-start;draw[frame]=nanos;total[frame]=extract[frame]+draw[frame];
        extractHeap+=allocated-heap;drawHeap+=bytes;
    }
    private static String stats(long[] samples,long heap) {
        Arrays.sort(samples);
        return String.format(Locale.ROOT,"{\"medianUs\":%.3f,\"p95Us\":%.3f,\"meanBytes\":%.1f}",
            samples[FRAMES/2]*.001,samples[FRAMES*95/100-1]*.001,heap/(double)FRAMES);
    }
    public static String run(Minecraft mc,String mode) {
        var prefs=Preferences.data;
        boolean enabled=prefs.stageLights,calm=prefs.calmLights,shader=prefs.beamShader;
        if (!CPU.isThreadCpuTimeEnabled()) CPU.setThreadCpuTimeEnabled(true);
        if (!CPU.isThreadAllocatedMemoryEnabled()) CPU.setThreadAllocatedMemoryEnabled(true);
        SpotlightRenderer.reset();
        try (var b=new StageBenchmark(mc,mode.startsWith("fixed"),mode.equals("floor"))) {
            var show=DanceStage.show(b.lamps[0].run());
            var pulse=show.pulse;
            double time=show.time;
            prefs.stageLights=!mode.equals("off");
            prefs.beamShader=!mode.equals("layered");
            prefs.calmLights=mode.equals("fixed-calm");
            try {for (int n=0;n<FRAMES;n++) b.replay(n);}
            finally {show.time=time;show.pulse=pulse;}
            return "{\"mode\":\""+mode+"\",\"frames\":"+FRAMES+",\"lamps\":"+LAMPS+
                ",\"vertices\":"+b.vertices+",\"tiles\":"+b.tiles+",\"hits\":"+b.faces+",\"crc\":"+b.digest.getValue()+",\"lightingCrc\":"+b.lighting.getValue()+
                ",\"extract\":"+stats(b.extract,b.extractHeap)+",\"draw\":"+stats(b.draw,b.drawHeap)+
                ",\"total\":"+stats(b.total,b.extractHeap+b.drawHeap)+"}";
        } finally {prefs.stageLights=enabled;prefs.calmLights=calm;prefs.beamShader=shader;}
    }
}
