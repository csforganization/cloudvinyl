package dev.limao.cloudvinyl.client;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

/** Offline impulse / synthetic tap renderer. Replays the actual in-game targets from renditions.py. */
public final class RoomLab {
    private static final int RATE=48000;
    private static final int LENGTH=3*RATE;
    private static ByteBuffer empty(int samples) {
        return ByteBuffer.allocate(2*samples).order(ByteOrder.LITTLE_ENDIAN).position(2*samples);
    }
    private static ByteBuffer render(RoomReverb.Profile profile,boolean impulse) {
        var dsp=new RoomReverb(RATE,profile);
        dsp.process(empty(RATE/2),profile);
        var out=empty(LENGTH);
        if (impulse) out.putShort(0,(short)29000);
        else {
            // One short noise burst, identical in every space. No notes,
            // recordings, platform services, native audio or player data.
            var random=new Random(45156);
            double low=0,mid=0;
            for (int i=0;i<RATE/9;i++) {
                double white=random.nextDouble()*2-1;
                low+=.046*(white-low);
                mid+=.38*(white-mid);
                double t=i/(double)RATE;
                double sample=(.39*white+.62*mid+2.48*low)*Math.exp(-t*74)*Math.min(1,t*3900);
                out.putShort(2*(RATE/8+i),(short)Math.clamp(Math.round(14600*sample),-27000,27000));
            }
        }
        dsp.process(out,profile);
        return out;
    }
    public static void main(String[] args) throws Exception {
        if ("--dry".equals(args[0])) {
            Files.write(Path.of(args[1]),render(RoomReverb.Profile.DRY,false).array());
            return;
        }
        var gson=new Gson();
        var readings=gson.fromJson(Files.readString(Path.of(args[0])),JsonObject.class).getAsJsonObject("samples");
        var dst=Path.of(args[1]);
        for (var name:new String[]{"personalOff","outside","forest","cliff","wool","wood","stone","hall","hallFull","hallOld","hallOldFull","cave","tunnel","dive",
                "outsideOld","forestOld","cliffOld","woolOld","woodOld","stoneOld","caveOld","tunnelOld","diveOld"}) {
            var row=readings.getAsJsonObject(name).getAsJsonObject("voices").getAsJsonObject("0");
            var p=gson.fromJson(row.getAsJsonObject("room"),RoomReverb.Profile.class);
            Files.write(dst.resolve(name+".ir"),render(p,true).array());
            Files.write(dst.resolve(name+".tap"),render(p,false).array());
        }
    }
}
