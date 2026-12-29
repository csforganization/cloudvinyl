package dev.limao.cloudvinyl;

import dev.limao.cloudvinyl.music.*;
import net.fabricmc.fabric.api.event.lifecycle.v1.*;
import net.fabricmc.fabric.api.networking.v1.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;

/** Operator-only ingest and bounded, pull-based distribution of explicitly uploaded media. */
final class AudioStore {
    private static final byte[] EMPTY=new byte[0];
    private static final ExecutorService WRITER=Executors.newSingleThreadExecutor(
        Thread.ofPlatform().daemon(true).name("cloudvinyl-storage").factory());
    private static final Executor READERS=Executors.newFixedThreadPool(4,
        Thread.ofPlatform().daemon(true).name("cloudvinyl-file-",0).factory());
    private static final Map<ServerPlayer,Transfer> uploads=new IdentityHashMap<>();
    private static final Map<ServerPlayer,Reader> listeners=new IdentityHashMap<>();
    private static AudioFiles files;
    private static final class Reader {
        int open,tick,count;
    }
    private static final class Transfer {
        final int token;
        final long revision;
        final Track track;
        final AudioFiles.Upload upload;
        int received,acked,activity;
        boolean opened,committing;
        Transfer(AudioWire.Begin request,Track t,int now) {
            token=request.token(); revision=request.revision(); track=t; activity=now;
            upload=files.new Upload(t.audio());
        }
    }
    private static void finish(Transfer t) {
        WRITER.execute(()->{
            try {t.upload.close();}
            catch (IOException err) {CloudVinyl.LOG.error("云胶音频收尾失败，请检查 audio 目录与备份",err);}
        });
    }
    private static void abort(ServerPlayer p,Transfer t,String error) {
        if (!uploads.remove(p,t)) return;
        finish(t);
        if (error!=null) ack(p,t.token,0,true,error);
    }
    static void register() {
        ServerLifecycleEvents.SERVER_STARTING.register(server->{
            files=new AudioFiles(Catalog.file().getParent().resolve("audio"));
            var storage=files;
            WRITER.execute(()->{
                try {storage.clean();}
                catch (IOException ignored) {CloudVinyl.LOG.warn("云胶音频目录清理失败，请检查目录权限");}
            });
        });
        ServerPlayConnectionEvents.DISCONNECT.register((c,server)->{
            var p=c.getPlayer();
            var t=uploads.get(p);
            if (t!=null) abort(p,t,null);
            listeners.remove(p);
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server->{
            new IdentityHashMap<>(uploads).forEach((p,t)->abort(p,t,null));
            listeners.clear();
            files=null;
        });
        ServerTickEvents.END_SERVER_TICK.register(server->{
            if (uploads.isEmpty() || server.getTickCount()%20!=0) return;
            new IdentityHashMap<>(uploads).forEach((p,t)->{
                if (!Workshop.operator(p)) abort(p,t,"上传权限已变更");
                else if (server.getTickCount()-t.activity>600) abort(p,t,"上传超时，请重试");
            });
        });
    }
    static CompletableFuture<Track> available(Track t) {
        var storage=files;
        return CompletableFuture.supplyAsync(()->{
            try {if (storage!=null && storage.exists(t.audio())) return t;}
            catch (IOException ignored) {}
            throw new IllegalArgumentException("服务器音源已丢失，请联系管理员重新添加");
        },READERS);
    }
    private static void ack(ServerPlayer p,int token,int offset,boolean done,String error) {
        if (Workshop.online(p) && ServerPlayNetworking.canSend(p,AudioWire.Ack.TYPE))
            ServerPlayNetworking.send(p,new AudioWire.Ack(token,offset,done,error));
    }
    private static String error(Throwable e) {
        return e instanceof IllegalArgumentException?e.getMessage():"音频写入失败，请检查服务器空间与权限";
    }
    static void begin(ServerPlayer p,AudioWire.Begin req) {
        if (!ServerPlayNetworking.canSend(p,AudioWire.Ack.TYPE)) return;
        if (!Workshop.operator(p)) {ack(p,req.token(),0,true,"需要 OP 等级 2");return;}
        if (uploads.containsKey(p) || uploads.size()>=8) {ack(p,req.token(),0,true,"已有上传正在处理，请稍候");return;}
        if (req.revision()!=Catalog.current().revision) {ack(p,req.token(),0,true,"配置已更新，请重试");return;}
        Track track;
        try {
            track=Catalog.JSON.fromJson(req.song(),Track.class);
            if (track==null || !track.custom() || track.audio().direct()==req.url().isEmpty()) throw new IllegalArgumentException();
            if (track.audio().direct()) AudioRef.publicUri(req.url());
            Track existing=Catalog.current().findCustom(track.id());
            if (existing!=null && !existing.audio().equals(track.audio())) throw new IllegalArgumentException();
        } catch (RuntimeException ex) {ack(p,req.token(),0,true,"无效的自定义音乐，请重新检测");return;}
        if (!Catalog.current().custom.containsKey(track.id()) && Catalog.current().custom.size()>=512) {
            ack(p,req.token(),0,true,"自定义曲库最多 512 首");return;
        }
        if (uploads.values().stream().anyMatch(other->other.track.id()==track.id())) {
            ack(p,req.token(),0,true,"已有管理员在添加该音频，请稍后重试");return;
        }
        var server=p.level().getServer();
        var t=new Transfer(req,track,server.getTickCount());
        uploads.put(p,t);
        long reserved=uploads.values().stream().map(a->a.track.audio()).filter(a->!a.direct()).mapToLong(AudioRef::bytes).sum();
        long quota=Catalog.current().audioQuotaMiB*1024L*1024L;
        WRITER.execute(()->{
            try {
                boolean complete=t.upload.open(req.url(),reserved,quota);
                server.execute(()->{
                    if (!current(p,t)) return;
                    if (complete) commit(server,p,t);
                    else {t.opened=true;ack(p,t.token,0,false,"");}
                });
            } catch (Exception e) {server.execute(()->abort(p,t,error(e)));}
        });
    }
    private static boolean current(ServerPlayer p,Transfer t) {
        if (uploads.get(p)!=t) return false;
        if (!Workshop.online(p) || !Workshop.operator(p)) {abort(p,t,"上传权限已变更");return false;}
        return true;
    }
    static void put(ServerPlayer p,AudioWire.Put req) {
        var t=uploads.get(p);
        if (t==null || req.token()!=t.token || !current(p,t)) return;
        if (req.offset()<0) {abort(p,t,null);return;}
        if (!t.opened || t.committing || req.offset()!=t.received || req.data().length==0 ||
            req.data().length!=Math.min(AudioWire.UP,t.track.audio().bytes()-t.received) ||
            t.received-t.acked>=AudioWire.UP*AudioWire.WINDOW) {
            abort(p,t,"上传顺序有误，请重试");return;
        }
        var server=p.level().getServer();
        t.activity=server.getTickCount();
        int end=t.received+=req.data().length;
        WRITER.execute(()->{
            try {
                boolean done=t.upload.append(req.offset(),req.data());
                if (done || end%(AudioWire.UP*4)==0) server.execute(()->{
                    if (!current(p,t)) return;
                    if (done) commit(server,p,t);
                    else {t.acked=end;ack(p,t.token,end,false,"");}
                });
            } catch (Exception e) {server.execute(()->abort(p,t,error(e)));}
        });
    }
    private static void commit(MinecraftServer server,ServerPlayer p,Transfer t) {
        if (t.revision!=Catalog.current().revision) {abort(p,t,"配置已更改，重新确认后再添加");return;}
        t.committing=true;
        WRITER.execute(()->{
            try {
                t.upload.commit();
                server.execute(()->{
                    if (!current(p,t)) return;
                    try {
                        Workshop.edit(p,t.revision,c->c.addCustom(t.track),t.upload::confirm);
                    } catch (IllegalArgumentException e) {abort(p,t,e.getMessage());return;}
                    uploads.remove(p,t);
                    finish(t);
                    ack(p,t.token,t.track.audio().bytes(),true,"");
                });
            } catch (Exception e) {server.execute(()->abort(p,t,error(e)));}
        });
    }
    static void read(ServerPlayer p,AudioWire.Get req) {
        if (!ServerPlayNetworking.canSend(p,AudioWire.Data.TYPE)) return;
        var server=p.level().getServer();
        var reader=listeners.computeIfAbsent(p,k->new Reader());
        if (reader.tick!=server.getTickCount()) {reader.tick=server.getTickCount(); reader.count=0;}
        if (!AudioRef.validDigest(req.digest()) || reader.open>=16 || ++reader.count>12) {
            ServerPlayNetworking.send(p,new AudioWire.Data(req.token(),req.offset(),"服务器音频繁忙，请稍后重试",EMPTY));
            return;
        }
        reader.open++;
        var storage=files;
        READERS.execute(()->{
            byte[] chunk;
            try {chunk=storage.read(req.digest(),req.direct(),req.offset());}
            catch (Exception ex) {chunk=EMPTY;}
            var data=new AudioWire.Data(req.token(),req.offset(),chunk.length==0?"服务器找不到该音源，请联系管理员":"" ,chunk);
            server.execute(()->{
                reader.open--;
                if (listeners.get(p)==reader && Workshop.online(p)) ServerPlayNetworking.send(p,data);
            });
        });
    }
}
