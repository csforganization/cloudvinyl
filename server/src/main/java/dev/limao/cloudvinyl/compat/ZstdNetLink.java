package dev.limao.cloudvinyl.compat;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.Connection;
import java.net.SocketAddress;
import java.util.Locale;

/**
 * Observe the existing game transport on demand. No probe, separate connection,
 * second compressor, media forwarding or requirement on either peer.
 * ZstdNet has no separate API jar; use only its public, read-only methods.
 */
public final class ZstdNetLink {
    private static final String ROOT="cn.tohsaka.factory.zstdnet.";
    private ZstdNetLink() {}

    public enum Route {
        OFFLINE("未连接服务器"), LOCAL("本地世界"), VANILLA("游戏连接"),
        DIRECT("ZstdNet · 未走本机代理"), PROXY("ZstdNet · 本机代理"),
        UNKNOWN("ZstdNet · 状态不可用");
        public final String label;
        Route(String label) {this.label=label;}
    }

    private static boolean installed() {
        return FabricLoader.getInstance().isModLoaded("zstdnet");
    }

    public static Route route(Connection connection) {
        if (connection==null || !connection.isConnected()) return Route.OFFLINE;
        if (connection.isMemoryConnection()) return Route.LOCAL;
        if (!installed()) return Route.VANILLA;
        return endpoint(ROOT+"proxy.LocalZstdNet",connection.getRemoteAddress());
    }

    static Route endpoint(String provider,SocketAddress address) {
        if (address==null) return Route.UNKNOWN;
        try {
            var method=Class.forName(provider).getMethod("isLocalProxyEndpoint",SocketAddress.class);
            if (method.getReturnType()!=boolean.class) return Route.UNKNOWN;
            return (boolean)method.invoke(null,address)?Route.PROXY:Route.DIRECT;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return Route.UNKNOWN;
        }
    }

    public static String serverStatus() {
        return installed()?snapshot(ROOT+"server.ServerProxyBootstrap"):"ZstdNet · 服务端未安装";
    }

    static String snapshot(String provider) {
        // A server-wide counter cannot attribute bytes to a mod or prove that
        // an individual player is compressed. Never expose endpoints or names.
        try {
            var value=Class.forName(provider).getMethod("currentHudSnapshot").invoke(null);
            if (value==null) return "ZstdNet · 服务端代理未运行";
            var type=value.getClass();
            int clients=(int)type.getMethod("connections").invoke(value);
            long raw=(long)type.getMethod("rawBytes").invoke(value);
            long wire=(long)type.getMethod("zstdBytes").invoke(value);
            if (clients>=0 && raw>=0 && wire>=0)
                return "ZstdNet · 全服代理 "+clients+" 个连接 · 原始 "+bytes(raw)+" · 传输 "+bytes(wire);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            // Optional addon changed its public surface. Keep vanilla networking.
        }
        return "ZstdNet · 服务端状态不可用";
    }

    private static String bytes(long n) {
        if (n<1024) return n+" B";
        int scale=Math.min(4,(63-Long.numberOfLeadingZeros(n))/10);
        return String.format(Locale.ROOT,"%.2f %ciB",(double)n/(1L<<(10*scale))," KMGT".charAt(scale));
    }
}
