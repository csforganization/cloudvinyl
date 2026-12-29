package dev.limao.cloudvinyl.client;

/**
 * Monotonic music time. The render thread publishes pause edges, while decoder
 * threads may simultaneously pick the first PCM sample for a waiting channel.
 * Real I/O deadlines deliberately continue to use the system clock.
 */
final class PlaybackClock {
    private record State(boolean paused, long edge, long excluded) {}
    private volatile State state=new State(false,0,0);

    boolean paused() { return state.paused; }
    long at(long nanos) {
        State s=state;
        return (s.paused?s.edge:nanos)-s.excluded;
    }
    long nanos() {return at(System.nanoTime());}
    /** Translate the local network decoder's timestamp into the playback
     * timeline. A message held while a local world was paused must not
     * advance by wall time spent in the menu. */
    long arrival(long stamp,long handled) {
        State s=state;
        long end=s.paused?s.edge:handled;
        if (!s.paused && s.excluded!=0 && stamp<s.edge) stamp=s.edge;
        return Math.min(stamp,end)-s.excluded;
    }
    boolean change(boolean paused,long nanos) {
        State s=state;
        if (s.paused==paused) return false;
        state=new State(paused,nanos,s.excluded+(paused?0:nanos-s.edge));
        return true;
    }
}
