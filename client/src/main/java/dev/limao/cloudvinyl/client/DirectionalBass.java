package dev.limao.cloudvinyl.client;

import com.mojang.blaze3d.audio.SoundBuffer;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundSource;
import org.lwjgl.openal.ALC10;
import org.lwjgl.openal.SOFTHRTF;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import javax.sound.sampled.AudioFormat;
import java.util.concurrent.CompletableFuture;

/**
 * Low shelf before spatialisation. Fitted to the built-in HRTF's two-ear
 * response. No AL_GAIN writes, no second voice, no global output processing.
 */
public final class DirectionalBass {
    private static volatile boolean hrtf;
    private static volatile boolean requested=true;
    public static void enabled(boolean on) {requested=on;}
    public static boolean available() {return hrtf;}
    public static boolean active() {return hrtf && requested;}
    public static void device(long device,boolean directional) {
        hrtf=false;
        if (directional && device!=0) {
            try {
                hrtf=ALC10.alcIsExtensionPresent(device,"ALC_SOFT_HRTF") &&
                    ALC10.alcGetInteger(device,SOFTHRTF.ALC_HRTF_SOFT)==ALC10.ALC_TRUE;
            } catch (RuntimeException | LinkageError ignored) { hrtf=false; }
        }
    }
    public interface Voice { void cloudvinyl$spatial(boolean eligible); }
    public static boolean spatial(SoundInstance sound) {
        return !sound.isRelative() && sound.getAttenuation()==SoundInstance.Attenuation.LINEAR
            && sound.getSource()!=SoundSource.MUSIC && sound.getSource()!=SoundSource.UI;
    }
    public interface StaticPCM {void cloudvinyl$equalize();}
    public static CompletableFuture<SoundBuffer> load(SoundBufferLibrary library,Identifier path) {
        return library.getCompleteBuffer(path).thenApply(buffer->{
            if (buffer instanceof StaticPCM pcm) pcm.cloudvinyl$equalize();
            return buffer;
        });
    }
    public static boolean supports(AudioFormat f) {
        return f!=null && AudioFormat.Encoding.PCM_SIGNED.equals(f.getEncoding()) &&
            f.getSampleSizeInBits()==16 && f.getFrameSize()==2 && f.getChannels()==1 &&
            f.getSampleRate()>=8000 && f.getSampleRate()<=384000;
    }
    private final double b0,b1,b2,a1,a2,release;
    private final ByteOrder order;
    private double d1,d2,mix,headroom=1;
    private final double step;
    private ByteBuffer scratch;
    public DirectionalBass(AudioFormat f) {
        order=f.isBigEndian()?ByteOrder.BIG_ENDIAN:ByteOrder.LITTLE_ENDIAN;
        double rate=f.getSampleRate(),w=2*Math.PI*152/rate;
        double a=Math.pow(10,11.5/40),g=a+1,v=a-1,c=Math.cos(w);
        double b=Math.sqrt(a)*Math.sin(w)*Math.sqrt((a+1/a)*.25+2);
        double norm=1/(g+v*c+b);
        b0=a*(g-v*c+b)*norm;
        b1=2*a*(v-g*c)*norm;
        b2=a*(g-v*c-b)*norm;
        a1=-2*(v+g*c)*norm;
        a2=(g+v*c-b)*norm;
        release=1-Math.exp(-1/(rate*.105));
        step=1/(rate*.018);
        mix=1;
    }
    public ByteBuffer stream(ByteBuffer source,boolean enable) {
        if (source==null) return null;
        if (!enable && mix==0) return source;
        // A mod's AudioStream may hand out a shared or read-only page.
        // Never modify its data, byte order, position or limit.
        int n=source.remaining();
        if (scratch==null || scratch.capacity()<n) scratch=ByteBuffer.allocateDirect(n).order(order);
        scratch.clear().limit(n);
        scratch.put(0,source,source.position(),n);
        apply(scratch,enable);
        return scratch;
    }
    public void apply(ByteBuffer data,boolean enable) {
        if (data.isReadOnly()) return;
        var endian=data.order();
        data.order(order);
        double z1=d1,z2=d2,m=mix,gain=headroom;
        for (int i=data.position(),end=data.limit()-1;i<end;i+=2) {
            double x=data.getShort(i), y=b0*x+z1;
            z1=b1*x-a1*y+z2;
            z2=b2*x-a2*y;
            m=enable?Math.min(1,m+step):Math.max(0,m-step);
            // Reduce only the added component on hot material. A peak in
            // the dry signal always has priority over the compensation.
            double diff=(y-x)*m;
            gain+=(1-gain)*release;
            if (x+gain*diff>32767) gain=(32767-x)/diff;
            else if (x+gain*diff< -32768) gain=(-32768-x)/diff;
            data.putShort(i,(short)Math.round(x+gain*diff));
        }
        d1=Math.abs(z1)<1e-20?0:z1;
        d2=Math.abs(z2)<1e-20?0:z2;
        mix=m;headroom=gain;
        data.order(endian);
    }
}
