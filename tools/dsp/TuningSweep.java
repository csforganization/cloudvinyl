package dev.limao.cloudvinyl.client;

import static dev.limao.cloudvinyl.client.AcousticMaterial.*;
import static dev.limao.cloudvinyl.client.RoomReverb.*;
import static dev.limao.cloudvinyl.client.RoomSampler.*;

import java.nio.*;
import java.util.*;

/**
 * Switch profiles on one running DSP instance per rate. Include every combination
 * of min/max settings as well as the five shipped presets.
 */
final class TuningSweep {
    static final Surface[] WORLDS = {
        (x, y, z) -> y < 0 ? STONE.code : 0,
        (x, y, z) -> y < 0 || (Math.abs(x) == 7 || Math.abs(z) == 7) && y < 12 ? STONE.code : 0,
        (x, y, z) -> y < 0 || y == 5 && Math.abs(x) < 8 && Math.abs(z) < 8 ? STONE.code : 0,
        (x, y, z) -> y < 0 || y > 3 || Math.abs(x) >= 3 ? TIMBER.code : 0,
        (x, y, z) -> y < 0 || y > 12 || Math.abs(x) >= 11 || Math.abs(z) >= 15 ? FABRIC.code : 0,
        (x, y, z) -> y < 0 || y > 17 || Math.abs(x) >= 20 || Math.abs(z) >= 25 ? STONE.code | ROCK : 0,
        (x, y, z) -> y < 0 || y > 14 || Math.abs(x) >= 14 || Math.abs(z) >= 19 ? POLISHED.code : 0,
        (x, y, z) -> y < 0 || y > 5 || Math.abs(x) > 7 || Math.abs(z) > 10 || z == 0 ? STONE.code : 0,
        (x, y, z) -> y < 0 || y > 5 || Math.abs(x) > 7 || Math.abs(z) > 10 || z == 0 && (x != 2 || y != 2)
                ? STONE.code : 0,
        (x, y, z) -> y < 0 || z == 0 ? STONE.code : y < 3 ? WATER.code : 0,
        (x, y, z) -> y < 0 ? STONE.code : y > 1 ? -1 : 0,
        (x, y, z) -> y < 0 ? EARTH.code : y == 4 || x == 2 && y > 1 ? LEAVES | FABRIC.code : 0
    };

    static Profile profile(Surface map, AcousticSettings cfg, float strength, boolean water) {
        var ear = measure(map, 0, 1, -2, true);
        var base = Profile.between(ear, measure(map, 0, 0, 2, false), 4.154, water, strength);
        var f = new AcousticField(cfg);
        f.start(.5, 1.62, -1.5);
        f.advance(map, f.paths);
        var out = new AcousticPaths(cfg).trace(map, f, ear, base, strength, .5, 1.62, -1.5, 0, 0, 2);
        Profile p = out.profile();
        if (p.toString().contains("NaN") || p.toString().contains("Infinity")
                || !(p.directGain() >= 0 && p.directGain() <= 1 && p.decaySec() >= .08f
                        && p.decaySec() <= 4.0f && p.wet() >= 0 && p.wet() <= 1 && p.pattern().tail() >= 0))
            throw new AssertionError(p + " " + cfg.preset());
        return p;
    }

    public static void main(String[] args) {
        var random = new Random(1217);
        List<Profile> profiles = new ArrayList<>();
        for (var preset : AcousticSettings.Quality.values())
            for (int i = 0; i < WORLDS.length; i++) {
                profiles.add(profile(WORLDS[i], AcousticSettings.DEFAULT.with(preset), .65f, i == 9));
            }
        final int combinations = 1 << AcousticSettings.Parameter.values().length;
        for (int mask = 0; mask < combinations; mask++) {
            var cfg = AcousticSettings.DEFAULT;
            for (var p : AcousticSettings.Parameter.values())
                cfg = cfg.with(p, (mask & (1 << p.ordinal())) == 0 ? p.min : p.max);
            for (int i = 0; i < WORLDS.length; i++)
                profiles.add(profile(WORLDS[i], cfg, mask % 3 == 0 ? .3f : 1f, i == 9));
        }
        Collections.shuffle(profiles, random);
        NativeReverb.enable(true);
        var fast = NativeReverb.backend();
        if (fast == NativeReverb.Backend.JAVA)
            throw new AssertionError("no native DSP");
        int[] freqs = {8000, 44100, 48000, 96000, 192000};
        long frames = 0;
        for (int hz : freqs) {
            var actual = new NativeReverb(hz, fast);
            var java = new RoomReverb(hz, profiles.getFirst());
            int size = hz / 65 * 2;
            var a = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder());
            var b = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder());
            byte[] buf = new byte[size];
            int idx = 0;
            for (var target : profiles) {
                random.nextBytes(buf);
                a.clear().put(buf);
                b.clear().put(buf);
                boolean ref = java.process(a, target), out = actual.process(b, target);
                int mismatch = a.flip().mismatch(b.flip());
                if (out != ref || mismatch != -1)
                    throw new AssertionError(
                            hz + " profile " + idx + " " + ref + " " + out + " " + mismatch + " " + target);
                frames += size / 2;
                idx++;
            }
        }
        System.out.println("{\"result\":\"pass\",\"backend\":\"" + fast + "\",\"presets\":"
                + AcousticSettings.Quality.values().length + ",\"customCombinations\":" + combinations
                + ",\"syntheticScenes\":" + WORLDS.length + ",\"sampleRates\":" + Arrays.toString(freqs)
                + ",\"profilesPerRate\":" + profiles.size() + ",\"pcmFramesCompared\":" + frames + "}");
    }
}
