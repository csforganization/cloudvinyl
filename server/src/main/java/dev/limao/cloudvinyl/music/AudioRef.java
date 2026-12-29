package dev.limao.cloudvinyl.music;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/** Immutable audio identity. Neither a local pathname nor the public link travels on an item. */
public record AudioRef(Origin origin, String sha256, PlaybackPlan.Codec format, int bytes, int rate, int channels) {
    public enum Origin {
        FILE("服务器文件"), DIRECT("直链音频");
        public final String label;
        Origin(String label) {this.label=label;}
    }
    public static final int MAX_BYTES=128*1024*1024;
    public static final int MAX_URL=2048;
    private static final Pattern DIGEST=Pattern.compile("[a-f0-9]{64}");
    private static final long CUSTOM=1L<<62, DIRECT=1L<<61;
    public static final Codec<AudioRef> CODEC=RecordCodecBuilder.create(i->i.group(
        Codec.STRING.xmap(Origin::valueOf,Origin::name).fieldOf("origin").forGetter(AudioRef::origin),
        Codec.string(64,64).fieldOf("sha256").forGetter(AudioRef::sha256),
        Codec.STRING.xmap(PlaybackPlan.Codec::valueOf,PlaybackPlan.Codec::name).fieldOf("format").forGetter(AudioRef::format),
        Codec.intRange(1,MAX_BYTES).fieldOf("bytes").forGetter(AudioRef::bytes),
        Codec.intRange(8000,192000).fieldOf("rate").forGetter(AudioRef::rate),
        Codec.intRange(1,2).fieldOf("channels").forGetter(AudioRef::channels)
    ).apply(i, AudioRef::new));

    public AudioRef {
        if (origin==null || !validDigest(sha256) || format==null || bytes<1 || bytes>MAX_BYTES ||
                rate<8000 || rate>192000 || channels<1 || channels>2) throw new IllegalArgumentException("自定义音频信息无效");
    }
    public static boolean validDigest(String s) { return s!=null && DIGEST.matcher(s).matches(); }
    public boolean direct() {return origin==Origin.DIRECT;}
    public static boolean reserved(long id) {return (id&CUSTOM)!=0;}
    public long id() {
        return CUSTOM | (direct()?DIRECT:0) | (HexFormat.fromHexDigitsToLong(sha256,0,16)&(DIRECT-1));
    }
    public String description() {
        return format.name()+" · "+rate+" Hz · "+(channels==1?"单声道":"立体声");
    }
    public Track track(String title,String artist,int durationMs) {
        return new Track(id(),title,artist,durationMs,this);
    }
    /** Syntactic checks only. DNS and every redirect are checked on the listening client. */
    public static URI publicUri(String link) {
        try {
            if (link==null || link.length()>MAX_URL) throw new IllegalArgumentException("直链最长 2048 个字符");
            var uri=new URI(link).normalize();
            String scheme=Objects.toString(uri.getScheme(),"").toLowerCase(Locale.ROOT);
            String host=Objects.toString(uri.getHost(),"").toLowerCase(Locale.ROOT);
            if (!scheme.equals("https") && !scheme.equals("http") || host.isEmpty() ||
                uri.getUserInfo()!=null || uri.getFragment()!=null || host.contains("%") ||
                uri.getPort()==0 || uri.getPort()>65535 || uri.toASCIIString().length()>MAX_URL)
                throw new IllegalArgumentException("请输入公开的 HTTP 或 HTTPS 音频直链，不能含账号或片段");
            if (host.endsWith(".")) host=host.substring(0,host.length()-1);
            if (host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".local") ||
                !host.contains(".") && !host.contains(":")) throw new IllegalArgumentException("直链必须使用公网地址");
            return uri;
        } catch (URISyntaxException err) {throw new IllegalArgumentException("直链格式不正确，请检查地址");}
    }
}
