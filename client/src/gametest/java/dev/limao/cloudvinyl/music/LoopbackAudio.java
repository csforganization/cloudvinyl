package dev.limao.cloudvinyl.music;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.limao.cloudvinyl.CloudVinyl;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;

import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * Test mod only. Each client runs its own loopback HTTP service on a random port.
 * The real client grant parser, transport, decoders and mixer consume synthetic noise.
 * Only the socket destination is substituted, no external request is issued.
 */
public final class LoopbackAudio {
    private static final Pattern ID = Pattern.compile("9000[0-9]{2}");
    private static final Path SIGNAL = Path.of("signal.mp3");
    // Per-client, one-shot faults. Only the test mod ever reads these markers.
    private static boolean fault(long id,String mode) throws IOException {
        return Files.deleteIfExists(Path.of("fault-"+id+"-"+mode));
    }

    private LoopbackAudio() {}

    private static String mixedPage(Music.Source library) {
        var rows=new com.google.gson.JsonArray();
        var rights=new com.google.gson.JsonArray();
        for (int number:new int[]{1,9,10,25,7,3,4,2,6,5,8,12}) {
            var entry=library.detail(900000+number);
            var t=entry.track();
            var row=new com.google.gson.JsonObject();
            row.addProperty("id",t.id());
            row.addProperty("name",t.title());
            row.addProperty("dt",t.durationMs());
            var artists=new com.google.gson.JsonArray();
            var artist=new com.google.gson.JsonObject();
            artist.addProperty("name",t.artist());
            artists.add(artist);
            row.add("ar",artists);
            var album=new com.google.gson.JsonObject();
            // Intentionally rejected by NetEase.cdn BEFORE any socket is opened.
            // A newly attempted cover is observable in the negative cache.
            album.addProperty("picUrl","https://cover.invalid/"+number);
            row.add("al",album);
            rows.add(row);
            if (number==7 || number==25) continue;
            var right=new com.google.gson.JsonObject();
            right.addProperty("id",t.id());
            right.addProperty("st",0);
            right.addProperty("pl",entry.access()==Music.Access.FULL?128000:0);
            if (number==9) {
                var clip=new com.google.gson.JsonObject();
                clip.addProperty("userConsumable",true);
                right.add("freeTrialPrivilege",clip);
                row.add("privilege",right);
            } else rights.add(right);
        }
        return "{\"code\":200,\"result\":{\"songs\":"+rows+",\"privileges\":"+rights+"}}";
    }

    public static NetEase start(Music.Source library) throws IOException {
        if (!Files.isRegularFile(SIGNAL)) throw new IOException("Missing local noise signal");
        var http=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        http.createContext("/", exchange -> serve(library,exchange));
        http.start();
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> http.stop(0));
        String base = "http://127.0.0.1:" + http.getAddress().getPort();
        if (NetEase.class.getSuperclass()==Object.class) {
            // The previous universal build nested the interface in NetEase.
            // Use the same local-only fixture with its original transport type.
            try {
                Class<?> type=Class.forName(NetEase.class.getName()+"$Transport");
                Object transport=java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},
                    (proxy,method,args)->{
                        if (!method.getName().equals("connect")) throw new UnsupportedOperationException(method.toString());
                        return local(base,(URI)args[0],(Integer)args[1]);
                    });
                return NetEase.class.getDeclaredConstructor(type).newInstance(transport);
            } catch (ReflectiveOperationException e) {throw new IOException("Previous test client",e);}
        }
        return new NetEase((uri,timeout)->local(base,uri,timeout));
    }
    private static HttpURLConnection local(String base,URI uri,int timeout) throws IOException {
        if (!"https".equals(uri.getScheme()) ||
            !("music.163.com".equals(uri.getHost()) || "test.music.126.net".equals(uri.getHost())))
            throw new IOException("Unexpected mock endpoint");
        String path = uri.getRawPath() + (uri.getRawQuery()==null ? "" : "?" + uri.getRawQuery());
        var connection = (HttpURLConnection)URI.create(base+path).toURL().openConnection(Proxy.NO_PROXY);
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(timeout);
        connection.setUseCaches(false);
        return connection;
    }
    private static String qualityGrant(long id,int rate) throws IOException {
        // Only fixture signals are mapped to these loopback paths.
        int actual=id==900027?128000:rate;
        String format=actual==64000?"m4a":actual==999000?"flac":"mp3";
        String codec=format.equals("m4a")?"aac":format;
        String file=actual==64000?"low.m4a":actual==999000?"lossless.flac":actual==320000?"high.mp3":"middle.mp3";
        if (id==900028 && rate!=128000 || id==900030) {
            format="unsupported";codec="unknown";file="never";
        } else if (id==900029 && rate==64000 || id==900032 && rate==128000) file="broken.m4a";
        else if (id==900033) file="pulse.flac";
        if (id==900032 && rate==128000) {format="m4a";codec="alac";}
        long bytes=file.equals("never")?0:Files.size(Path.of(file));
        CloudVinyl.LOG.info("CV_TEST tier id={} requested={} returned={} format={}",id,rate,actual,format);
        return """
            {"code":200,"data":[{"id":%d,"code":200,"type":"%s","encodeType":"%s","br":%d,"size":%d,
             "url":"https://test.music.126.net/signal/%d/%s","freeTrialInfo":null}]}
            """.formatted(id,format,codec,actual,bytes,id,file);
    }
    private static void serve(Music.Source library, HttpExchange exchange) throws IOException {
        try (exchange) {
            var uri=exchange.getRequestURI();
            var match=ID.matcher(uri.getQuery()==null ? uri.getPath():uri.getQuery());
            long id=match.find()?Long.parseLong(match.group()):900001;
            var entry=library.detail(id);
            var trial=entry.access()==Music.Access.PREVIEW;
            String path=uri.getPath();
            int status=path.startsWith("/signal/") ? switch((int)id) {
                case 900011 -> 503;
                case 900019 -> 403;
                case 900020 -> 410;
                default -> 200;
            } : 200;
            if ((path.startsWith("/signal/") && (fault(id,"media") ||
                    path.endsWith("/high.mp3") && fault(id,"high"))) ||
                    path.endsWith("/song/detail") && fault(id,"detail") ||
                    path.endsWith("/player/url") && (fault(id,"grant") ||
                        uri.getQuery().endsWith("br=320000") && fault(id,"highgrant"))) status=503;
            CloudVinyl.LOG.info("CV_TEST HTTP {} {} id={} at={}",path,status,id,System.nanoTime()/1_000_000L);
            if (status!=200) { exchange.sendResponseHeaders(status,-1); return; }
            if (path.startsWith("/signal/"+id+"/") && id>=900026) {
                String key=path.substring(path.lastIndexOf('/')+1);
                if (!java.util.Set.of("low.m4a","high.mp3","middle.mp3","broken.m4a","lossless.flac","pulse.flac").contains(key)) {
                    exchange.sendResponseHeaders(404,-1);return;
                }
                var signal=Path.of(key);
                long size=Files.size(signal);
                var range=exchange.getRequestHeaders().getFirst("Range");
                int begin=range==null?0:Integer.parseInt(range.substring(6,range.length()-1));
                if (begin!=0) exchange.getResponseHeaders().set("Content-Range","bytes "+begin+"-"+(size-1)+"/"+size);
                exchange.sendResponseHeaders(begin==0?200:206,size-begin);
                try (var in=Files.newInputStream(signal);var out=exchange.getResponseBody()) {
                    in.skipNBytes(begin);
                    if (id==900034 && begin==0 && key.equals("high.mp3")) {
                        out.write(in.readNBytes(98304));
                        out.flush();
                        try { Thread.sleep(3530); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt();return; }
                    }
                    in.transferTo(out);
                } catch (IOException ignored) { /* Switching discs closes the reader. */ }
                return;
            }
            if (path.equals("/signal/"+id)) {
                exchange.getResponseHeaders().set("Content-Type","audio/mpeg");
                if (fault(id,"timeout")) {
                    try {Thread.sleep(10_500);}
                    catch (InterruptedException ex) {Thread.currentThread().interrupt();}
                    return;
                }
                if (id==900016) {exchange.sendResponseHeaders(200,-1);return;}
                if (id==900017) {
                    byte[] invalid="invalid MP3 data".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200,invalid.length);
                    exchange.getResponseBody().write(invalid);
                    return;
                }
                if (id==900021 || id==900022) {
                    try {Thread.sleep(id==900021?11000:2100);}
                    catch (InterruptedException ex) {Thread.currentThread().interrupt();return;}
                }
                var range=exchange.getRequestHeaders().getFirst("Range");
                int start=range==null?0:Integer.parseInt(range.substring(6,range.length()-1));
                boolean splice=fault(id,"splice");
                if (splice) {
                    exchange.getResponseHeaders().set("Connection","close");
                    exchange.sendResponseHeaders(200,Files.size(SIGNAL));
                } else if (start>0) {
                    long size=Files.size(SIGNAL);
                    CloudVinyl.LOG.info("CV_TEST resume id={} start={}",id,start);
                    exchange.getResponseHeaders().set("Content-Range","bytes "+start+"-"+(size-1)+"/"+size);
                    exchange.sendResponseHeaders(206,size-start);
                } else exchange.sendResponseHeaders(200,0);
                try (var in=Files.newInputStream(SIGNAL); var out=exchange.getResponseBody()) {
                    in.skipNBytes(start);
                    byte[] buffer=new byte[8192];
                    if (splice || fault(id,"truncate")) {
                        out.write(in.readNBytes(114688));
                        out.flush();
                        CloudVinyl.LOG.info("CV_TEST cut id={} end=114688",id);
                        return;
                    }
                    if (id==900018) {out.write(in.readNBytes(32000));return;}
                    if (id==900023) {out.write(in.readNBytes(1024));out.flush();Thread.sleep(1900);}
                    if (id==900024) {out.write(in.readNBytes(48000));out.flush();Thread.sleep(5600);}
                    for (int n;(n=in.read(buffer))!=-1;) {
                        out.write(buffer,0,n);
                        out.flush();
                        Thread.sleep(3);
                    }
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                catch (IOException ignored) { /* A stopped client drops its connection. */ }
                return;
            }
            String payload=switch(path) {
                case "/api/v6/playlist/detail" -> """
                    {"code":200,"playlist":{"tracks":[{"id":900001,"name":"Fixture","dt":165000}]},
                    "privileges":[{"id":900001,"st":0,"pl":128000}]}
                    """;
                case "/api/search/get/web" -> uri.getQuery().contains("s=cvfilter&")?mixedPage(library):"""
                    {"code":200,"result":{"songs":[{"id":900001,"name":"Fixture","duration":165000}]}}
                    """;
                case "/api/personalized/playlist" -> """
                    {"code":200,"result":[{"id":600001,"name":"Fixture","trackCount":1}]}
                    """;
                case "/api/v3/song/detail" -> """
                    {"code":200,"songs":[{"id":%d,"name":"Test","ar":[{"name":"Noise"}],"dt":%d}],
                    "privileges":[{"id":%d,"st":0,"pl":%d,"freeTrialPrivilege":{"userConsumable":%s}}]}
                    """.formatted(id,entry.track().durationMs(),id,entry.access()!=Music.Access.FULL?0:
                        id==900031||id==900033?999000:id>=900026?320000:64000,trial);
                case "/api/song/enhance/player/url" -> id>=900026?
                    qualityGrant(id,Integer.parseInt(uri.getQuery().split("br=")[1])):"""
                    {"code":200,"data":[{"id":%d,"code":200,"type":"mp3","md5":"0123456789abcdef0123456789abcdef","url":"https://test.music.126.net/signal/%d","freeTrialInfo":%s}]}
                    """.formatted(id,id,trial?"{\"start\":15,\"end\":30}":"null");
                default -> null;
            };
            if (payload==null) {exchange.sendResponseHeaders(404,-1);return;}
            byte[] body=payload.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(200,body.length);
            exchange.getResponseBody().write(body);
        }
    }
}
