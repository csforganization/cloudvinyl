package dev.limao.cloudvinyl.test;

import net.minecraft.client.Minecraft;
import java.util.concurrent.*;
import static dev.limao.cloudvinyl.test.Fixture.*;

/** Simulate a pack doing background resource work without busy-looping or using any files. */
final class WorkerFrame {
    private WorkerFrame() {}
    static long refillCount() {
        return Thread.getAllStackTraces().keySet().stream()
            .filter(t->t.isAlive() && t.isDaemon() && t.getName().equals("CloudVinyl refill")).count();
    }
    static void hold(Minecraft mc,int millis) throws Exception {
        var pool=ForkJoinPool.commonPool();
        int n=pool.getParallelism();
        check("duo".equals(STAGE) && n>=1 && n<=4 && millis>=320 && millis<=2800,
            "small fixture worker pool");
        var parked=new CountDownLatch(n);
        var release=new CountDownLatch(1);
        try {
            for (int i=0;i<n;i++) pool.execute(()->{
                parked.countDown();
                try {release.await(8,TimeUnit.SECONDS);}
                catch (InterruptedException e) {Thread.currentThread().interrupt();}
            });
            check(parked.await(1600,TimeUnit.MILLISECONDS),"workers parked");
            var waiting=new CountDownLatch(1);
            pool.execute(waiting::countDown);
            var delayed=new CountDownLatch(1);
            CompletableFuture.delayedExecutor(32,TimeUnit.MILLISECONDS).execute(delayed::countDown);
            long start=System.nanoTime();
            AudioProbe.pulseInfo();
            Thread.sleep(millis);
            long duration=(System.nanoTime()-start)/1_000_000L;
            log("workerHoldMs="+duration+" workers="+n+" waiting="+waiting.getCount()+
                " delayed="+delayed.getCount()+" refillThreads="+refillCount());
            check(waiting.getCount()==1,"common pool still occupied");
            // Check the actual OpenAL sources before any new render tick can release them.
            AudioProbe.clocks(mc);
            AudioProbe.pulseInfo();
        } finally {release.countDown();}
    }
}
