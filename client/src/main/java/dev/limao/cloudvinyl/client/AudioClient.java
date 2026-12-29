package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.*;
import dev.limao.cloudvinyl.music.*;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;

/** Only the render thread sends packets. Workers await bounded responses, never game ticks. */
final class AudioClient {
    private static final AtomicInteger sequence=new AtomicInteger();
    private static final Map<Integer,Request> pending=new HashMap<>();
    private static final ArrayDeque<Request> queued=new ArrayDeque<>();
    private record Request(AudioWire.Get packet,CompletableFuture<byte[]> future) {}
    private static volatile long epoch;
    private static Sender sender;
    static long epoch() {return epoch;}
    static void register() {
        ClientPlayNetworking.registerGlobalReceiver(AudioWire.Data.TYPE,(p,c)->{
            Request r=pending.remove(p.token());
            if (r==null) return;
            if (!p.error().isEmpty()) r.future.completeExceptionally(new Music.PlaybackError(p.error()));
            else if (p.offset()!=r.packet.offset()) r.future.completeExceptionally(new IOException("Position mismatch"));
            else r.future.complete(p.data());
        });
        ClientPlayNetworking.registerGlobalReceiver(AudioWire.Ack.TYPE,(p,c)->{
            if (sender!=null && sender.token==p.token()) sender.receive(p);
        });
    }
    private static boolean connected() {
        return Minecraft.getInstance().getConnection()!=null && ClientPlayNetworking.canSend(AudioWire.Get.TYPE);
    }
    static void tick() {
        if (sender!=null && PixelScreen.now()>sender.deadline) sender.abort("服务器响应超时，已取消上传");
        if (pending.isEmpty() && queued.isEmpty()) return;
        pending.values().removeIf(r->r.future.isDone());
        for (int i=0;i<6 && pending.size()<10 && !queued.isEmpty();i++) {
            Request r=queued.removeFirst();
            if (r.future.isDone()) continue;
            if (!connected()) {r.future.completeExceptionally(new Music.PlaybackError("当前服务器不支持自定义音乐"));continue;}
            pending.put(r.packet.token(),r);
            ClientPlayNetworking.send(r.packet);
        }
    }
    static CompletableFuture<byte[]> get(AudioRef ref,int offset,long generation) {
        var f=new CompletableFuture<byte[]>().orTimeout(18,TimeUnit.SECONDS);
        var request=new Request(new AudioWire.Get(sequence.incrementAndGet(),ref.sha256(),ref.direct(),offset),f);
        Minecraft.getInstance().execute(()->{
            if (generation!=epoch) f.cancel(false);
            else if (!f.isDone()) queued.addLast(request);
        });
        return f;
    }
    static void clear() {
        epoch++;
        if (sender!=null) sender.finish("已断开连接");
        queued.forEach(r->r.future.cancel(false));
        pending.values().forEach(r->r.future.cancel(false));
        queued.clear();pending.clear();
        CustomMedia.clear();
    }
    static final class Sender {
        final int token=sequence.incrementAndGet();
        final CompletableFuture<Void> finished=new CompletableFuture<>();
        final CustomMedia.Tested audio;
        final IntConsumer progress;
        final Minecraft mc=Minecraft.getInstance();
        int sent,confirmed=-1;
        long deadline=PixelScreen.now()+30_000;
        boolean reading;
        Sender(CustomMedia.Tested audio,IntConsumer progress) {this.audio=audio; this.progress=progress;}
        void start(Track t) {
            if (sender!=null) {finish("已有上传正在处理");return;}
            if (!connected() || !ClientPlayNetworking.canSend(AudioWire.Begin.TYPE)) {finish("服务器不支持添加自定义音乐");return;}
            if (!CloudClient.operator) {finish("需要 OP 等级 2");return;}
            sender=this;
            ClientPlayNetworking.send(new AudioWire.Begin(token,CloudClient.catalog.revision,Catalog.JSON.toJson(t),audio.link()));
        }
        void finish(String error) {
            if (sender==this) sender=null;
            if (error.isEmpty()) finished.complete(null);
            else finished.completeExceptionally(new Music.PlaybackError(error));
        }
        void abort(String message) {
            if (sender!=this) return;
            if (connected()) ClientPlayNetworking.send(new AudioWire.Put(token,-1,new byte[0]));
            finish(message);
        }
        void receive(AudioWire.Ack ack) {
            if (ack.done()) {finish(ack.error());return;}
            if (ack.offset()<confirmed || ack.offset()>sent || audio.ref().direct()) {abort("服务器确认位置异常");return;}
            confirmed=ack.offset();
            deadline=PixelScreen.now()+30_000;
            progress.accept(confirmed);
            pump();
        }
        private void pump() {
            int limit=Math.min(audio.ref().bytes(),confirmed+AudioWire.WINDOW*AudioWire.UP);
            if (reading || sent>=limit) return;
            reading=true;
            int base=sent;
            Thread.ofVirtual().name("cloudvinyl-upload").start(()->{
                var packets=new ArrayList<AudioWire.Put>();
                try (var stream=audio.open(base)) {
                    for (int pos=base;pos<limit;pos+=AudioWire.UP) {
                        int n=Math.min(AudioWire.UP,limit-pos);
                        var bytes=stream.readNBytes(n);
                        if (bytes.length!=n) throw new EOFException();
                        packets.add(new AudioWire.Put(token,pos,bytes));
                    }
                } catch (IOException e) {mc.execute(()->abort("读取待上传音频失败，请重新检测"));return;}
                mc.execute(()->{
                    if (sender!=this) return;
                    if (!connected()) {finish("已断开连接");return;}
                    for (var packet:packets) ClientPlayNetworking.send(packet);
                    sent=limit;
                    reading=false;
                    pump();
                });
            });
        }
    }
}
