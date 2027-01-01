package dev.limao.cloudvinyl.client;

import java.util.Arrays;

/** Observe real JVM limits, the initial preset and all saved settings in a new process. */
public class VerifyAutomatic {
    public static void main(String[] args) {
        var runtime = Runtime.getRuntime();
        var settings = AcousticSettings.AUTO;
        var values = Arrays.stream(AcousticSettings.Parameter.values()).mapToInt(settings::get).toArray();
        assert settings.automatic && !settings.hasCustom() && settings.preset().equals("AUTO");
        for (var quality : AcousticSettings.Quality.values()) {
            var preset = settings.with(quality);
            assert !preset.automatic && preset.quality == quality && preset.followDevice() == settings;
        }
        System.out.printf("{\"processors\":%d,\"heapMiB\":%d,\"androidMarker\":%s,\"selected\":\"%s\",\"parameters\":%s}%n",
            runtime.availableProcessors(), runtime.maxMemory() >> 20, ClientPlatform.ANDROID, settings.quality,
            Arrays.toString(values));
    }
}
