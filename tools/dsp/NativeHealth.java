package dev.limao.cloudvinyl.client;

import java.nio.*;
import java.util.*;
import static dev.limao.cloudvinyl.client.RoomReverb.*;

/** Fresh JVM check, including disabled native access and bad local resources. */
public class NativeHealth {
    public static void main(String... args) {
        boolean off=args[0].equals("off");
        for (int i=0;i<3;i++) NativeReverb.enable(!off);
        var kind=NativeReverb.backend();
        boolean hardware=args[0].equals("hardware");
        if (hardware==(kind==NativeReverb.Backend.JAVA)) throw new AssertionError(kind);
        var hall=new Room(Space.HALL,1,.63f,24,44,15,8,1,1.5f,.58f,0,Walls.NONE);
        var room=Profile.between(hall,hall,15,false,.87f);
        var effect=new RoomEffect(48000);
        var reference=new RoomReverb(48000,room);
        var actual=ByteBuffer.allocateDirect(16000).order(ByteOrder.nativeOrder());
        var expected=ByteBuffer.allocateDirect(16000).order(ByteOrder.nativeOrder());
        var random=new Random(5901);
        byte[] source=new byte[16000];
        for (int i=0;i<12;i++) {
            random.nextBytes(source);
            actual.clear().put(source);
            expected.clear().put(source);
            if (!effect.process(actual,room) || !reference.process(expected,room)
                || !effect.backend().equals(kind.label) || actual.flip().mismatch(expected.flip())!=-1)
                throw new AssertionError("PCM mismatch");
        }
        System.out.println("PASS "+kind.label);
    }
}
