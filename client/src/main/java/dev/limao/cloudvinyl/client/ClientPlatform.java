package dev.limao.cloudvinyl.client;

import java.util.Locale;

/** A launcher can run a desktop JVM on Android. CPU architecture does not identify a phone. */
final class ClientPlatform {
    private ClientPlatform() {}
    static boolean android(String os,String runtime,boolean androidEnvironment) {
        var platform=(os+" "+runtime).toLowerCase(Locale.ROOT);
        return androidEnvironment || platform.contains("android") || platform.contains("dalvik") ||
            platform.contains("pojav") || platform.contains("zalith");
    }
    static boolean traceByDefault(String os,String runtime,boolean androidEnvironment) {
        return !android(os,runtime,androidEnvironment) && !os.toLowerCase(Locale.ROOT).startsWith("ios");
    }
    private static final String OS=System.getProperty("os.name","");
    private static final String JVM=System.getProperty("java.runtime.name","")+" "+System.getProperty("java.vm.name","")+
        " "+System.getProperty("java.vendor","");
    private static final boolean PHONE=(System.getenv("ANDROID_ROOT")!=null && System.getenv("ANDROID_DATA")!=null)
        || System.getenv("POJAV_NATIVEDIR")!=null || System.getProperty("pojav.path.minecraft")!=null
        || System.getProperty("java.home","").startsWith("/data/user/")
        || System.getProperty("java.home","").startsWith("/data/data/");
    static final boolean ANDROID=android(OS,JVM,PHONE);
    static final boolean TRACE=traceByDefault(OS,JVM,PHONE);
}
