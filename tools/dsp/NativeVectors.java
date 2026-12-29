package dev.limao.cloudvinyl.client;

import java.nio.*;
import static dev.limao.cloudvinyl.client.RoomReverb.*;

/** Feed the cross-architecture harness coefficients and reference PCM from this exact JAR. */
public final class NativeVectors {
    public static void main(String... args) throws Exception {
        Room hall=new Room(Space.HALL,1,.63f,24,44,15,8,1,1.5f,.58f,0,Walls.NONE);
        Room cave=new Room(Space.CAVE,1,.92f,25,46,17,4,1,1.5f,.92f,0,Walls.NONE);
        var settings=NativeReverb.class.getDeclaredField("settings");
        settings.setAccessible(true);
        var configure=NativeReverb.class.getDeclaredMethod("configure",Profile.class);
        configure.setAccessible(true);
        var params=new NativeReverb(48000,NativeReverb.Backend.NEON);
        Profile[] scenes={Profile.between(hall,hall,12,false,1),Profile.between(cave,cave,8,false,.8f),
            Profile.between(cave,hall,9,true,1),Profile.between(hall,hall,5,false,.7f)};
        // Exercise a changing transmission filter in the real guest binaries.
        Profile open=scenes[1];
        scenes[1]=new Profile(open.space(),open.wet(),open.decaySec(),open.cutoffHz(),open.toneHz(),
            .985f,open.warmth(),open.pattern(),.082f,905);
        RoomReverb java=new RoomReverb(48000,scenes[0]);
        ByteBuffer pcm=ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN);
        int seed=0x77665544;
        System.out.println("static const float params[4][52]={");
        StringBuilder expected=new StringBuilder("static const short expected[16][4096]={");
        for (Profile target:scenes) {
            configure.invoke(params,target);
            System.out.print("{");
            for(float f:(float[])settings.get(params)) System.out.print(Float.toHexString(f)+"f,");
            System.out.println("},");
            for(int block=0;block<4;block++) {
                pcm.clear();
                while(pcm.hasRemaining()) {
                    seed=seed*1664525+1013904223;
                    pcm.putShort((short)(seed>>>16));
                }
                java.process(pcm,target);
                pcm.flip();
                expected.append("{");
                while (pcm.hasRemaining()) expected.append(pcm.getShort()).append(',');
                expected.append("},\n");
            }
        }
        System.out.println("};\n"+expected+"};");
    }
}
