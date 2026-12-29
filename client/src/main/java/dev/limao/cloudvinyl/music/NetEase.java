package dev.limao.cloudvinyl.music;

import com.google.gson.*;
import dev.limao.cloudvinyl.music.Music.*;
import dev.limao.cloudvinyl.music.PlaybackPlan.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/** Only the client module can resolve a grant or open cover and audio connections. */
public final class NetEase extends NetEaseMetadata {
    /** The provider explicitly refused this play. A broken CDN connection is different. */
    public static final class Denied extends IllegalStateException {
        Denied(String message) { super(message); }
    }
    public NetEase() {}
    NetEase(Transport transport) { super(transport); }
    NetEase(Transport transport,LongSupplier clock) { super(transport,clock); }

    public static URI cdn(String raw) {
        URI uri;
        try { uri = URI.create(raw.replaceFirst("^http://", "https://")); }
        catch (IllegalArgumentException ex) { throw new IllegalArgumentException("资源地址无效，请重试"); }
        String host = uri.getHost();
        if (host == null || !"https".equals(uri.getScheme()) || uri.getRawUserInfo() != null || uri.getPort() != -1 ||
            !(host.endsWith(".music.126.net") || host.endsWith(".music.163.com") || host.endsWith(".music.127.net")))
            throw new IllegalArgumentException("不支持的资源来源");
        return uri;
    }
    public static byte[] image(String url) throws IOException {
        var c = connect(cdn(url + (url.contains("?") ? "&" : "?") + "param=128y128"), 6000);
        try (var in = c.getInputStream()) {
            byte[] data = in.readNBytes(512001);
            if (data.length > 512000) throw new IOException("oversized cover");
            return data;
        } finally { c.disconnect(); }
    }
    @Override public PlaybackPlan plan(long id,boolean preview) {
        var entry=detail(id);
        if (entry.access()!=Access.FULL && !(preview && entry.access()==Access.PREVIEW))
            throw new Denied(preview ? "网易云暂未提供试听授权" : "此曲目没有完整播放授权");
        var choices=new ArrayList<>(entry.rates());
        // Keep preview lightweight. Trial grants must remain clips.
        if (preview && choices.remove(Integer.valueOf(128000))) choices.addFirst(128000);
        return new PlaybackPlan(choices,rate->variant(entry,preview,rate));
    }
    Grant grant(Entry current,boolean preview,int rate) {
        if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
        if (!current.rates().contains(rate)) throw new Denied("此档音质未获授权");
        var urls = array(get("song/enhance/player/url?ids="+enc("["+current.track().id()+"]")+"&br="+rate), "data");
        if (urls.isEmpty() || !urls.get(0).isJsonObject()) throw new IllegalStateException("音源暂不可用");
        return validateGrant(current,preview,urls.get(0).getAsJsonObject(),rate);
    }
    private Variant variant(Entry current,boolean preview,int rate) {
        var first=new java.util.concurrent.atomic.AtomicReference<>(grant(current,preview,rate));
        Encoding encoding=first.get().encoding();
        long id=current.track().id();
        // An actual response, not the requested number, identifies a shared
        // rendition. Drop the first signed location as soon as it is consumed.
        return new Variant(encoding,offset->{
            Grant active=first.getAndSet(null);
            if (active==null) {
                Entry fresh=detail(id);
                if (fresh.access()!=Access.FULL && !(preview && fresh.access()==Access.PREVIEW))
                    throw new Denied("音源授权失效");
                active=grant(fresh,preview,rate);
                if (!encoding.equals(active.encoding())) throw new PlaybackError("音源发生变化，请重新播放");
            }
            return connectMedia(active,offset);
        });
    }
    @Override public Stream open(long id, boolean preview) throws IOException {
        return openFrom(id,preview,0);
    }
    private static final Pattern RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)");
    @Override public Stream openFrom(long id, boolean preview, int offset) throws IOException {
        checkOffset(offset);
        return plan(id,preview).select(false).reader().at(offset);
    }
    private static void checkOffset(int offset) throws PlaybackError {
        if (offset<0 || offset>=300_000_000) throw new PlaybackError("无效的音频位置");
    }
    private Stream connectMedia(Grant grant,int offset) throws IOException {
        checkOffset(offset);
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        HttpURLConnection c = transport.connect(grant.url(), 9000);
        try {
            if (offset>0) c.setRequestProperty("Range","bytes="+offset+"-");
            int status = c.getResponseCode();
            if (status == 401 || status == 403) throw new PlaybackError("音源授权失效，请重试");
            if (status == 404 || status == 410) throw new PlaybackError("音源已失效，请换一首歌");
            boolean partial = status==206 && offset>0;
            if (status != 200 && !partial) throw new PlaybackError("音源暂不可用，请重试 (" + status + ")");
            long size = c.getContentLengthLong();
            if (partial) {
                var range=RANGE.matcher(Objects.toString(c.getHeaderField("Content-Range"),""));
                if (!range.matches() || !range.group(1).equals(Integer.toString(offset))
                        || range.group(2).length()>9 || range.group(3).length()>9)
                    throw new PlaybackError("音源返回的位置不正确，请重试");
                long total=Long.parseLong(range.group(3));
                if (total<=offset || Long.parseLong(range.group(2))!=total-1 || size>=0 && size!=total-offset)
                    throw new PlaybackError("音源返回的位置不正确，请重试");
                size=total;
            }
            if (size == 0) throw new PlaybackError("音源内容为空，请重试");
            if (size > 300_000_000L) throw new PlaybackError("音源过大，请换一首歌");
            var data = new BufferedInputStream(c.getInputStream(), 32768) {
                @Override public void close() throws IOException {
                    try { super.close(); } finally { c.disconnect(); }
                }
            };
            // A host can ignore Range and send a complete response instead.
            // Consume the prefix on this connection without issuing another GET.
            try {
                if (offset>0 && !partial) data.skipNBytes(offset);
                return new Stream(data,grant.lengthMs(),size,
                    offset==0 && grant.encoding().codec()==Codec.M4A?next->connectMedia(grant,next):null);
            } catch (IOException | RuntimeException e) {
                data.close();
                throw e;
            }
        } catch (IOException | RuntimeException e) {
            c.disconnect();
            throw e;
        }
    }
    // Authorization is scoped to this request. Neither the URL nor account data goes on the disc.
    record Grant(URI url, int lengthMs, Encoding encoding) {
        @Override public String toString() { return "Playback grant ("+encoding.label()+")"; }
    }
    static Grant validateGrant(Entry current, boolean preview, JsonObject grant) {
        return validateGrant(current,preview,grant,128000);
    }
    private static Grant validateGrant(Entry current, boolean preview, JsonObject grant,int requested) {
        boolean full = current.access() == Access.FULL;
        if (!full && !(preview && current.access() == Access.PREVIEW)) throw new Denied("此曲目没有播放授权");
        long id = current.track().id();
        String url = text(grant,"url");
        var trial = grant.get("freeTrialInfo");
        boolean clip = trial != null && !trial.isJsonNull();
        if (clip && !trial.isJsonObject()) throw new IllegalStateException("试听授权格式无效");
        long code=number(grant,"code",0);
        if (code==408 || code==429 || code>=500 && code<600)
            throw new IllegalStateException("音源暂不可用 ("+code+")");
        if (number(grant,"id",0) != id || code != 200 || url.isBlank() ||
            (clip && !preview) || (!clip && !full)) throw new Denied("网易云未授予本次播放权限");
        int ms = current.track().durationMs();
        if (clip) {
            long start = number(trial.getAsJsonObject(),"start",-1);
            long end = number(trial.getAsJsonObject(),"end",-1);
            long duration = end - start;
            if (start < 0 || duration <= 0 || duration > 120) throw new IllegalStateException("没有可用的试听片段");
            ms = Math.min(ms, (int)duration * 1000);
        }
        var host=cdn(url);
        String type=text(grant,"type").strip().toLowerCase(Locale.ROOT);
        String codec=text(grant,"encodeType").strip().toLowerCase(Locale.ROOT);
        Codec format=switch(type) {
            case "mp3" -> codec.isEmpty() || codec.equals("mp3") ? Codec.MP3 : null;
            case "m4a","mp4" -> codec.isEmpty() || codec.equals("aac") || codec.equals("mp4a") ? Codec.M4A : null;
            case "flac" -> codec.isEmpty() || codec.equals("flac") ? Codec.FLAC : null;
            default -> null;
        };
        long size=number(grant,"size",-1);
        if (format==null || size>300_000_000L) throw new Incompatible();
        long br=number(grant,"br",0);
        int actual=br>0 && br<=Integer.MAX_VALUE ? (int)br : requested;
        String key=text(grant,"md5");
        if (!key.matches("[0-9a-fA-F]{32}")) key="";
        return new Grant(host,ms,new Encoding(format,actual,size,key));
    }
}
