package dev.limao.cloudvinyl.client;

import net.minecraft.client.Minecraft;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import java.util.Locale;

/** Render last published results through vanilla per-tick gizmos. No world access. */
final class AcousticDebug {
    private static Vec3 point(double[] data,int index) {
        int i=index*3;return new Vec3(data[i],data[i+1],data[i+2]);
    }
    private static void line(Vec3 from,Vec3 to,int argb,float width) {
        if (from.distanceToSqr(to)>.00001) Gizmos.line(from,to,argb,width).setAlwaysOnTop();
    }
    static void draw(AcousticScene.Source source) {
        var path=source.result;
        var trace=source.sketch;
        if (trace==null || trace.points<2 || path==null || path.route()==AcousticPaths.Route.UNKNOWN) return;
        int color=switch (path.route()) {
            case DIRECT -> 0xff4ff8a2;
            case TRANSMITTED -> path.liquidMetres()>0?0xff59c7ff:0xffff8068;
            case EDGE -> 0xffffce4d;
            default -> 0xffbd9cff;
        };
        Vec3 ear=point(trace.path,0),box=point(trace.path,trace.points-1);
        for (int i=0;i<trace.count;i++) {
            Vec3 bounce=point(trace.echoes,i);
            line(ear,bounce,0xbca796ff,1.3f);
            line(bounce,box,0xbca796ff,1.3f);
            Gizmos.point(bounce,0xffcec2ff,4).setAlwaysOnTop();
        }
        if (trace.hit) {
            Vec3 p=new Vec3(trace.hitX,trace.hitY,trace.hitZ);
            Gizmos.point(p,0xffff6d5f,7).setAlwaysOnTop();
            if (trace.points>2) {
                line(ear,p,0xc0ff8068,1.5f);
                line(p,box,0xafff8068,1.5f);
            }
        }
        Vec3 last=ear;
        for (int i=1;i<trace.points;i++) {
            Vec3 p=point(trace.path,i);
            line(last,p,color,3.2f);
            Gizmos.point(p,color,7).setAlwaysOnTop();
            last=p;
        }
        String route=Component.translatable("cloudvinyl.route."+path.route().name().toLowerCase(Locale.ROOT)).getString();
        // The obstruction is measured along the red line. Keep its loss
        // separate from the gain and travel time of the yellow arrival.
        String label=route;
        if (path.route()==AcousticPaths.Route.EDGE || path.route()==AcousticPaths.Route.REFLECTED)
            label+=" ×"+(trace.points-2);
        if (path.route()==AcousticPaths.Route.EDGE)
            label+=String.format(Locale.ROOT," %.1f dB",20*Math.log10(Math.max(1e-30,path.profile().pattern().g1())));
        if (path.extraMs()>.1f) label+=" · +"+Math.round(path.extraMs())+" ms";
        if (path.wallMetres()>0) {
            if (path.route()!=AcousticPaths.Route.TRANSMITTED)
                label+=" | "+Component.translatable("cloudvinyl.route.transmitted").getString();
            label+=String.format(Locale.ROOT," %.2f m · %.1f dB",path.wallMetres(),20*Math.log10(Math.max(1e-30,path.directGain())));
        }
        label+=" · HF −"+Math.round((1-path.directHF())*100)+"%";
        // World-up lies along the view ray when looking straight at a roof.
        // Offset in screen-up instead, and keep distant losses legible.
        var listener=Minecraft.getInstance().getSoundManager().getListenerTransform();
        float size=Math.max(TextGizmo.Style.DEFAULT_SCALE,.045f*(float)box.distanceTo(listener.position()));
        Vec3 anchor=box.add(listener.up().scale(.55+size));
        Gizmos.billboardText(label,anchor,TextGizmo.Style.forColorAndCentered(color).withScale(size)).setAlwaysOnTop();
    }

    static void field(AcousticField field) {
        if (field==null) return;
        Vec3 ear=new Vec3(field.originX,field.originY,field.originZ);
        for (int i=0;i<field.paths;i++) {
            Vec3 last=ear;
            for (int k=0;k<field.order;k++) {
                var node=field.nodes[i*field.order+k];
                if (node.energy<.035f) break;
                Vec3 end=new Vec3(node.x,node.y,node.z);
                int alpha=24+Math.round(68*node.energy);
                line(last,end,(alpha<<24)|0x73c1e6,1);
                last=end;
            }
        }
    }
}
