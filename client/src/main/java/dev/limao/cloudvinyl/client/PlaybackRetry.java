package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.music.Music;
import dev.limao.cloudvinyl.music.NetEase;
import dev.limao.cloudvinyl.music.PlaybackPlan;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/** Shared by the affected world voices. No timer, worker, URL or audio is retained. */
record PlaybackRetry(int failures, long due, String reason) {
    static Throwable cause(Throwable error) {
        while ((error instanceof CompletionException || error instanceof ExecutionException)
                && error.getCause()!=null) error=error.getCause();
        return error;
    }
    static PlaybackRetry next(PlaybackRetry prior,Throwable error,long now) {
        var cause=cause(error);
        int n=prior==null?1:prior.failures+1;
        boolean denied=cause instanceof NetEase.Denied || cause instanceof PlaybackPlan.Incompatible
            || cause instanceof IllegalArgumentException;
        long delay=Math.min(30_000L,1_000L << Math.min(5,n-1));
        return new PlaybackRetry(n,denied?Long.MAX_VALUE:now+delay,Music.error(cause));
    }
    boolean automatic() { return due!=Long.MAX_VALUE; }
    boolean ready(long now) { return automatic() && now>=due; }
    long seconds(long now) { return automatic()?Math.max(0,(due-now+999)/1000):0; }
    String summary() {
        // The original messages also serve a preview with a manual retry button.
        String shortReason=reason.replace("，请稍后重试","").replace("，请重试","").replace("，请重新播放","");
        return automatic()?shortReason.replace("，请换一首歌",""):shortReason;
    }
}
