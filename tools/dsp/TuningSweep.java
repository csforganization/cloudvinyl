package dev.limao.cloudvinyl.client;

import static dev.limao.cloudvinyl.client.AcousticMaterial.*;
import static dev.limao.cloudvinyl.client.RoomReverb.*;
import static dev.limao.cloudvinyl.client.RoomSampler.*;

import java.nio.*;
import java.util.*;

/**
 * Switch profiles on one running DSP instance per rate. Exhaust each section
 * and exercise every pair of controls at all four joint limits across sections.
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
        List<AcousticSettings> extremes = new ArrayList<>();
        for (var group : AcousticSettings.Section.values()) {
            for (int mask = 0; mask < (1 << group.rows.length); mask++) {
                var cfg = AcousticSettings.DEFAULT;
                for (int j = 0; j < group.rows.length; j++) {
                    var p = group.rows[j];
                    cfg = cfg.with(p, (mask & (1 << j)) == 0 ? p.min : p.max);
                }
                extremes.add(cfg);
            }
        }
        // Uniform extremes and complementary binary partitions of parameter
        // indices cover each pair without enumerating 2^32 combinations.
        var params = AcousticSettings.Parameter.values();
        for (int bit = 0; bit < params.length; bit = bit == 0 ? 1 : bit * 2) {
            for (boolean swap : new boolean[]{false, true}) {
                var cfg = AcousticSettings.DEFAULT;
                for (var p : params)
                    cfg = cfg.with(p, ((p.ordinal() & bit) == 0) ^ swap ? p.min : p.max);
                extremes.add(cfg);
            }
        }
        int combinations = extremes.size();
        for (int j = 0; j < combinations; j++) {
            for (int i = 0; i < WORLDS.length; i++)
                profiles.add(profile(WORLDS[i], extremes.get(j), j % 3 == 0 ? .3f : 1f, i == 9));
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
