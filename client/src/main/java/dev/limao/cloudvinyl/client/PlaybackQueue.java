package dev.limao.cloudvinyl.client;

/**
 * Four pages, as in vanilla. A shorter page helps with moving doors. If
 * rendering falls behind, the next pages buy headroom without a seek.
 * The short-page watchdog must survive switching the effect off: the
 * three buffers still queued by OpenAL were rendered with the old size.
 */
final class PlaybackQueue {
    private volatile long quickUntil,reserveUntil,lastWrite;
    int pages(boolean path,boolean wet,long now) {
        if (!path) return wet?6:4;
        return now<reserveUntil?8:14;
    }
    void written(int pages,long now) {
        if (pages>=8) quickUntil=now+750_000_000L;
        lastWrite=now;
    }
    boolean fast(boolean path,long now) {
        return path || now<quickUntil;
    }
    boolean due(boolean fast,long now,long tick) {
        long age=now-lastWrite;
        if (!fast) return now-tick>180_000_000L && age>=115_000_000L;
        if (now-tick>140_000_000L || age>170_000_000L)
            reserveUntil=now+1_500_000_000L;
        // TickableSoundInstance.tick can run before the next audio update.
        // In that case the last actual PCM write is the stronger signal.
        return age>=120_000_000L || (age>=68_000_000L && now-tick>=85_000_000L);
    }
}
