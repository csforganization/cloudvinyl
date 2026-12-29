package dev.limao.cloudvinyl.compat;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static dev.limao.cloudvinyl.compat.ZstdNetLink.*;

class ZstdNetLinkTest {
    public record Status(int connections,long rawBytes,long zstdBytes,String listenHost) {}
    public static class Ready {
        public static boolean isLocalProxyEndpoint(SocketAddress address) {
            return ((InetSocketAddress)address).getPort()==25888;
        }
        public static Status currentHudSnapshot(){return new Status(3,1048576,76800,"internal");}
    }
    public static class Off {
        public static Status currentHudSnapshot(){return null;}
    }
    public static class Changed {
        public static String isLocalProxyEndpoint(SocketAddress ignored){return "true";}
        public static String currentHudSnapshot(){return "internal";}
    }
    public static class Fault {
        public static boolean isLocalProxyEndpoint(SocketAddress ignored){throw new IllegalStateException();}
        public static Status currentHudSnapshot(){throw new UnsatisfiedLinkError();}
    }
    @Test void distinguishesLocalProxyFromDirectGameSocket() {
        assertEquals(Route.OFFLINE,route(null));
        assertEquals(Route.PROXY,endpoint(Ready.class.getName(),new InetSocketAddress(25888)));
        assertEquals(Route.DIRECT,endpoint(Ready.class.getName(),new InetSocketAddress(25889)));
        assertEquals(Route.UNKNOWN,endpoint(Ready.class.getName(),null));
    }
    @Test void reportsOnlyAggregateGameTrafficWithoutAddresses() {
        assertEquals("ZstdNet · 全服代理 3 个连接 · 原始 1.00 MiB · 传输 75.00 KiB",snapshot(Ready.class.getName()));
        assertEquals("ZstdNet · 服务端代理未运行",snapshot(Off.class.getName()));
    }
    @Test void unavailableOrChangedAddonIsNotAFalsePositive() {
        for (var name:new String[]{"absent.NoSuchProvider",Off.class.getName(),Changed.class.getName(),Fault.class.getName()})
            assertEquals(Route.UNKNOWN,endpoint(name,new InetSocketAddress(25888)));
        for (var name:new String[]{"absent.NoSuchProvider",Changed.class.getName(),Fault.class.getName()})
            assertEquals("ZstdNet · 服务端状态不可用",snapshot(name));
    }
}
