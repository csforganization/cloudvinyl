package dev.limao.cloudvinyl.client;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import static dev.limao.cloudvinyl.client.RoomReverb.*;

/** Optional client-only DSP. Never resolves a library via PATH or a network request. */
final class NativeReverb {
    enum Backend {
        JAVA("Java"), SSE2("SSE2"), AVX2("AVX2"), NEON("NEON");
        final String label;
        Backend(String label) {this.label=label;}
    }
    private static final int ABI=0x43560200, HEADER=512;
    private static final System.Logger LOG=System.getLogger("CloudVinyl");
    private static native int probe();
    private static native int render(int kernel,ByteBuffer voice,ByteBuffer field,
                                     ByteBuffer samples,int frames,float[] change);
    private static Backend detected;
    private static volatile Backend selected=Backend.JAVA;
    static Backend backend() {return selected;}

    static String platform(String os,String arch,boolean android) {
        os=os.toLowerCase(Locale.ROOT);
        String cpu=switch(arch.toLowerCase(Locale.ROOT)) {
            case "amd64","x86_64","x64" -> "x86_64";
            case "x86","i386","i486","i586","i686" -> "x86";
            case "arm64","aarch64","arm64-v8a" -> "arm64";
            default -> "unknown";
        };
        String family=os.startsWith("windows")?"windows":os.startsWith("mac")||os.equals("darwin")?"macos":
            android||os.contains("android")?"android":os.startsWith("linux")?"linux":"unknown";
        return family+"-"+cpu;
    }
    static String platform() {
        return platform(System.getProperty("os.name",""),System.getProperty("os.arch",""),ClientPlatform.ANDROID);
    }
    private static void verify(byte[] bytes,NativeBinaries lib) throws Exception {
        String sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        if (!sha.equals(lib.sha256())) throw new IOException("SHA-256 mismatch");
    }
    private static void load(NativeBinaries lib) throws Exception {
        byte[] bytes;
        try (var in=NativeReverb.class.getResourceAsStream("/dev/limao/cloudvinyl/natives/"+lib.file())) {
            if (in==null) throw new IOException("Missing embedded DSP");
            bytes=in.readNBytes(131073);
        }
        verify(bytes,lib);
        // Windows keeps a DLL locked while mapped. Reuse one digest-named
        // copy inside this game's own cache and verify it on every launch.
        boolean windows=lib.file().endsWith(".dll");
        Path dir=windows?Files.createDirectories(Path.of(".fabric","cloudvinyl-native")):
            Files.createTempDirectory("cloudvinyl-");
        Path path=dir.resolve(windows?lib.sha256()+".dll":lib.file()).toAbsolutePath();
        try {
            try { Files.write(path,bytes,StandardOpenOption.CREATE_NEW); }
            catch (FileAlreadyExistsException e) { if (!windows) throw e; }
            if (!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS) || Files.size(path)!=bytes.length)
                throw new IOException("Invalid local DSP");
            verify(Files.readAllBytes(path),lib);
            System.load(path.toString());
        } finally {
            if (!windows) {
                try { Files.deleteIfExists(path);Files.deleteIfExists(dir); }
                catch (IOException ex) { dir.toFile().deleteOnExit();path.toFile().deleteOnExit(); }
            }
        }
    }
    /** Called on client initialization and user input, never in the mixer. */
    static synchronized void enable(boolean value) {
        if (!value) {selected=Backend.JAVA;return;}
        if (detected==null) {
            try {
                var lib=NativeBinaries.find(platform());
                if (lib==null || ByteOrder.nativeOrder()!=ByteOrder.LITTLE_ENDIAN)
                    throw new UnsupportedOperationException("Platform");
                load(lib);
                int result=probe();
                if ((result&~255)!=ABI || (result&255)==0 || (result&255)>=Backend.values().length)
                    throw new UnsupportedOperationException("Unsupported DSP ABI or CPU");
                Backend candidate=Backend.values()[result&255];
                selfTest(candidate);
                detected=candidate;
                LOG.log(System.Logger.Level.INFO,"云胶唱片 · 环境混响自检通过，使用 "+candidate.label);
            } catch (Exception | LinkageError | OutOfMemoryError e) { fail(e); }
        }
        selected=detected;
    }
    static synchronized void fail(Throwable cause) {
        if (detected!=Backend.JAVA)
            LOG.log(System.Logger.Level.WARNING,"云胶唱片 · 原生混响不可用，已切换到 Java（"+cause.getClass().getSimpleName()+"）");
        detected=selected=Backend.JAVA;
    }
    private static void selfTest(Backend backend) {
        Room hall=new Room(Space.HALL,1,.73f,24,36,14,8,1,1.5f,.6f,0,Walls.NONE);
        Profile p=Profile.between(hall,hall,12,false,.75f);
        var expected=new RoomReverb(8000,p);
        var nativeDsp=new NativeReverb(8000,backend);
        var a=buffer(4096);
        var b=buffer(4096);
        int noise=86214;
        while (a.hasRemaining()) {
            noise=noise*1664525+1013904223;
            a.putShort((short)(noise>>16));
        }
        b.put(a.duplicate().flip());
        if (!expected.process(a,p) || !nativeDsp.process(b,p) || a.flip().mismatch(b.flip())!=-1)
            throw new IllegalStateException("DSP self-test");
    }

    // One voice and at most one late field per physical playback cursor.
    // These zeroed direct buffers are managed by the JVM. No native handles.
    private final ByteBuffer voice;
    private ByteBuffer field;
    private final int hz,fieldBytes;
    private final Backend backend;
    private final float[] settings=new float[52];
    private final Returns returns;
    private Profile active;
    private static ByteBuffer buffer(int bytes) {
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
    }
    NativeReverb(int hz,Backend backend) {
        if (hz<8000 || hz>192000 || backend==Backend.JAVA) throw new IllegalArgumentException();
        this.hz=hz;
        this.backend=backend;
        returns=new Returns(hz);
        settings[33]=alpha(hz,315);
        settings[34]=1f/frames(hz,88);settings[35]=16f/frames(hz,38);
        for (int i=0;i<12;i++) settings[36+i]=delay(hz,i);
        settings[48]=ringSize(hz);settings[49]=delay(hz,7);
        voice=buffer(HEADER+4*ringSize(hz));
        fieldBytes=HEADER+4*(8*delay(hz,7)+delay(hz,8)+delay(hz,9)+delay(hz,10)+delay(hz,11));
    }
    private void configure(Profile p) {
        Pattern t=p.pattern();
        float[] a=settings;
        boolean change=returns.configure(p);
        a[0]=returns.wet;a[1]=p.immersion();a[2]=alpha(hz,p.toneHz());a[3]=alpha(hz,p.cutoffHz());
        a[4]=frames(hz,t.a());a[5]=frames(hz,t.b());a[6]=frames(hz,t.c());
        a[7]=frames(hz,t.d());a[8]=frames(hz,t.e());a[9]=frames(hz,t.pre());
        a[10]=t.g1()*p.wet();a[11]=t.g2()*p.wet();a[12]=t.g3()*p.wet();
        a[13]=t.g4()*p.wet();a[14]=t.g5()*p.wet();a[15]=returns.tail;
        if (field==null && returns.tail>0) field=buffer(fieldBytes);
        if (field!=null && p.wet()>0) {
            for (int i=0;i<8;i++) {
                float seconds=a[36+i]/hz;
                a[16+i]=loss(seconds,p.decaySec());
                a[24+i]=loss(seconds,p.decaySec()*(1+p.warmth()))-a[16+i];
            }
        }
        a[32]=alpha(hz,p.directHz());a[51]=p.directGain();
        a[50]=active!=null && change?1:0;
        active=p;
    }
    boolean process(ByteBuffer pcm,Profile target) {
        if (!pcm.isDirect() || pcm.isReadOnly() || pcm.order()!=ByteOrder.nativeOrder())
            throw new IllegalArgumentException("Expected writable native PCM");
        boolean changed=!target.equals(active) || returns.due();
        if (changed) configure(target);
        int code=render(backend.ordinal(),voice,field,pcm,pcm.position()/2,changed?settings:null);
        if (code<0) throw new IllegalStateException("Rejected native buffer");
        returns.advance(pcm.position()/2,changed && settings[50]!=0);
        if ((code&2)==0) field=null;
        return (code&1)!=0;
    }
}
