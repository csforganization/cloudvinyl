package dev.limao.cloudvinyl.client;

/**
 * Monotonic music time. The render thread publishes pause edges, while decoder
 * threads may simultaneously pick the first PCM sample for a waiting channel.
 * Real I/O deadlines deliberately continue to use the system clock.
 */
final class PlaybackClock {
    private static final long SYNC_TOLERANCE_MS=1500;
    private record State(boolean paused, long edge, long excluded) {}
    private volatile State state=new State(false,0,0);

    boolean paused() { return state.paused; }
    long at(long nanos) {
        State s=state;
        return (s.paused?s.edge:nanos)-s.excluded;
    }
    long nanos() {return at(System.nanoTime());}

    // A slow server tick or network delay can make a perfectly healthy mixer
    // look too fast. Only a new play/loop may move it back, even after a
    // channel loss. A genuinely late decoder can still catch up.
    static long catchUp(long local,long target) {
        return target-local>SYNC_TOLERANCE_MS?target:local;
    }

    // Compare server ticks with server ticks. Legacy servers attach the track
    // to every pulse. A local playhead extrapolated at 20 TPS can easily be
    // ahead of such a pulse. Short solo loops can start at zero twice in a row.
    static boolean newRound(long previous,int band,long offset,int nextBand) {
        return nextBand!=band || offset<previous || offset==0;
    }

    // A -2 range exit removes the descriptor, even if the client has already
    // heard several seconds beyond the latest tick. Retain only timing data.
    record Departure(long track,int band,long offset,long sync,long left,long heard) {
        boolean expired(long now) {return now-left>=RecordPool.GRACE_MS;}
        long resume(long id,int nextBand,int duration,long received,long reported) {
            if (track!=id || expired(received) ||
                    newRound(offset,band,reported,nextBand)) return reported;
            // A short, unnumbered disc can complete an entire cycle while
            // out of range and already be past the previous raw tick again.
            if (band==0 && duration+reported-offset<=received-sync+50) return reported;
            // Compare the server to the playhead at reentry. During a
            // longer excursion it can pass the old mark and still lag.
            // If both messages queued behind a long frame, backdate to
            // receipt. The caller adds time since receipt exactly once.
            return Math.max(reported,heard+(received-left));
        }
    }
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
