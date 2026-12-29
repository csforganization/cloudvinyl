package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.music.AudioRef;
import dev.limao.cloudvinyl.music.Music;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.*;
import io.netty.util.ReferenceCountUtil;
import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

/**
 * Public direct media only. Pin the checked address to the actual socket, but
 * verify HTTPS against the original hostname. No proxy, user cookies, automatic
 * credentials, Java redirect policy or ambient URL handlers are involved.
 */
final class DirectAudio {
    interface Connector {Socket open(URI uri) throws IOException;}
    private static final int TIMEOUT=12_000;
    static boolean publicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
            || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] ip=address.getAddress();
        int a=ip[0]&255,b=ip[1]&255,c=ip[2]&255;
        if (ip.length==16) {
            // Global unicast only. Exclude transition, well-known protocol and documentation prefixes.
            return (a&224)==32 && !(a==32 && (b==2 || b==1 && (c<2 || c==13 && (ip[3]&255)==184)))
                && !(a==63 && b==255 && c<16);
        }
        return a!=0 && a<224 && !(a==100 && b>=64 && b<128)
            && !(a==192 && (b==0 && (c==0 || c==2) || b==88 && c==99))
            && !(a==198 && (b==18 || b==19 || b==51 && c==100)) && !(a==203 && b==0 && c==113);
    }
    private static Socket open(URI uri) throws IOException {
        String host=uri.getHost();
        boolean secure=uri.getScheme().equalsIgnoreCase("https");
        int port=uri.getPort()<0?(secure?443:80):uri.getPort();
        var addresses=InetAddress.getAllByName(host);
        for (var address:addresses) if (!publicAddress(address))
            throw new IllegalArgumentException("拒绝连接本机、内网或保留地址，请使用公网音频直链");
        IOException last=null;
        for (var address:addresses) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            var socket=new Socket(Proxy.NO_PROXY);
            try {
                socket.connect(new InetSocketAddress(address,port),5500);
                socket.setSoTimeout(TIMEOUT);
                if (!secure) return socket;
                var factory=(SSLSocketFactory)SSLSocketFactory.getDefault();
                var tls=(SSLSocket)factory.createSocket(socket,host,port,true);
                var params=tls.getSSLParameters();
                params.setEndpointIdentificationAlgorithm("HTTPS");
                tls.setSSLParameters(params);
                tls.startHandshake();
                return tls;
            } catch (IOException | RuntimeException ex) {
                socket.close();
                if (ex instanceof SSLException) throw new Music.PlaybackError("音频站点的 HTTPS 证书或连接无效");
                if (ex instanceof IOException failure) last=failure;
                else throw ex;
            }
        }
        throw last!=null?last:new UnknownHostException();
    }
    static void fetch(String link,OutputStream sink) throws IOException {fetch(link,sink,DirectAudio::open);}
    static void fetch(String link,OutputStream sink,Connector connector) throws IOException {
        fetch(link,sink,0,0,connector);
    }
    static void resume(String link,OutputStream sink,int start,int total) throws IOException {
        fetch(link,sink,start,total,DirectAudio::open);
    }
    static void fetch(String link,OutputStream sink,int start,int total,Connector connector) throws IOException {
        if (start<0 || total<0 || total>AudioRef.MAX_BYTES || start>0 && start>=total)
            throw new IllegalArgumentException("无效的直链续传位置");
        var uri=AudioRef.publicUri(link);
        long until=System.nanoTime()+300_000_000_000L;
        for (int i=0;i<=4;i++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            try (var socket=connector.open(uri)) {
                String target=URI.create(uri.toASCIIString()).getRawPath();
                if (target.isEmpty()) target="/";
                if (uri.getRawQuery()!=null) target+="?"+URI.create(uri.toASCIIString()).getRawQuery();
                String request="GET "+target+" HTTP/1.1\r\nHost: "+uri.getRawAuthority()+
                    "\r\nUser-Agent: CloudVinyl/1.0\r\nAccept: audio/*, application/octet-stream;q=0.9, */*;q=0.1"+
                    (start==0?"":"\r\nRange: bytes="+start+"-")+
                    "\r\nAccept-Encoding: identity\r\nConnection: close\r\n\r\n";
                socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
                String next=receive(socket.getInputStream(),sink,until,start,total);
                if (next==null) return;
                URI destination;
                try {destination=AudioRef.publicUri(uri.resolve(next).toString());}
                catch (IllegalArgumentException e) {throw new IllegalArgumentException("音频重定向地址无效");}
                if (uri.getScheme().equalsIgnoreCase("https") && !destination.getScheme().equalsIgnoreCase("https"))
                    throw new IllegalArgumentException("拒绝从 HTTPS 跳转到明文地址");
                uri=destination;
            }
        }
        throw new Music.PlaybackError("音频地址跳转次数过多");
    }
    private static String receive(InputStream in,OutputStream sink,long until,int start,int total) throws IOException {
        var decoder=new EmbeddedChannel(new HttpResponseDecoder());
        int count=0,skip=0;
        long expected=-1;
        boolean headers=false;
        try {
            byte[] buf=new byte[16384];
            while (true) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                if (System.nanoTime()>until) throw new SocketTimeoutException();
                int n=in.read(buf);
                if (n<0) decoder.finish();
                else decoder.writeInbound(Unpooled.copiedBuffer(buf,0,n));
                HttpObject part;
                while ((part=decoder.readInbound())!=null) {
                    try {
                        if (part.decoderResult().isFailure()) throw new Music.PlaybackError("音频站点响应格式不正确");
                        if (part instanceof HttpResponse r) {
                            int code=r.status().code();
                            if (Set.of(301,302,303,307,308).contains(code)) {
                                String location=r.headers().get(HttpHeaderNames.LOCATION);
                                if (location==null || location.isBlank()) throw new Music.PlaybackError("站点未提供跳转地址");
                                return location;
                            }
                            boolean partial=start>0 && code==206;
                            if (headers || !partial && code!=200) throw new Music.PlaybackError("音频站点返回 HTTP "+code+"，请使用可直接访问的文件地址");
                            expected=HttpUtil.getContentLength(r,-1);
                            if (partial) {
                                String wanted="bytes "+start+"-"+(total-1)+"/"+total;
                                if (!wanted.equalsIgnoreCase(r.headers().get(HttpHeaderNames.CONTENT_RANGE)))
                                    throw new Music.PlaybackError("直链续传位置不一致，请重新检测");
                            } else {
                                // A server may ignore Range. Consume its 200 response once,
                                // without making another request or duplicating the prefix.
                                skip=start;
                            }
                            if (total>0 && expected>=0 && expected!=(partial?total-start:total))
                                throw new Music.PlaybackError("直链文件大小已变化，请联系管理员重新添加");
                            if (expected>AudioRef.MAX_BYTES) throw new Music.PlaybackError("音频不能超过 128 MiB");
                            String type=r.headers().get(HttpHeaderNames.CONTENT_TYPE,"").toLowerCase(Locale.ROOT);
                            if (type.startsWith("text/") || type.contains("html") || type.contains("json") || type.contains("mpegurl"))
                                throw new Music.PlaybackError("该链接是网页或播放列表，请填写音频文件直链");
                            if (!r.headers().get(HttpHeaderNames.CONTENT_ENCODING,"identity").equalsIgnoreCase("identity"))
                                throw new Music.PlaybackError("直链需要返回未经二次压缩的音频文件");
                            headers=true;
                        }
                        if (part instanceof HttpContent c) {
                            int size=c.content().readableBytes();
                            if (!headers || count+size>AudioRef.MAX_BYTES) throw new Music.PlaybackError("音频为空或超过 128 MiB");
                            // Back-pressure from the player (including pause) is
                            // not network time. Retain the socket read deadline.
                            long writeAt=System.nanoTime();
                            int discard=Math.min(skip,size);
                            if (discard>0) {c.content().skipBytes(discard);skip-=discard;}
                            if (size>discard) c.content().readBytes(sink,size-discard);
                            until+=System.nanoTime()-writeAt;
                            count+=size;
                            if (c instanceof LastHttpContent) {
                                if (count==0 || skip!=0 || expected>=0 && expected!=count) throw new Music.PlaybackError("音频为空或下载不完整");
                                return null;
                            }
                        }
                    } finally {ReferenceCountUtil.release(part);}
                }
                if (n<0) throw new EOFException("Incomplete direct audio");
            }
        } finally {decoder.finishAndReleaseAll();}
    }
}
