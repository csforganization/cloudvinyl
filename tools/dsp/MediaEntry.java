package dev.limao.cloudvinyl.client;

import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;

/** Only packaged by tools/media_bench.py in a temporary launcher. Run
 * before Minecraft starts its world and rendering threads, with production
 * dependencies, Fabric's real mixins and no game or display connection. */
public final class MediaEntry implements PreLaunchEntrypoint {
    @Override public void onPreLaunch() {
        if (!Boolean.getBoolean("cloudvinyl.mediaBench")) return;
        try {
            MediaBenchmark.main(new String[]{"fragmented.m4a"});
            if (Boolean.getBoolean("cloudvinyl.checkBooks")) {
                var f=Class.forName("dev.limao.cloudvinyl.client.AacBits").getDeclaredField("books");
                f.setAccessible(true);
                int count=((Object[])f.get(null)).length;
                if (count==0) throw new AssertionError("AAC index not in use");
                System.out.println("CV_AAC_BOOKS "+count);
            }
            System.out.println("CV_MEDIA_DONE");
            System.exit(0);
        } catch (Throwable error) {
            error.printStackTrace();
            System.exit(2);
        }
    }
}
