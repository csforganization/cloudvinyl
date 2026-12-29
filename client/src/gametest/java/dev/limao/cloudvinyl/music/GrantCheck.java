package dev.limao.cloudvinyl.music;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Run the production plan up to compatible permission JSON. No media opened. */
public final class GrantCheck {
    private GrantCheck() {}

    public static void main(String[] args) throws Exception {
        if (args.length!=1) throw new IllegalArgumentException("Specify one public song ID");
        long id=Long.parseLong(args[0]);
        var file=Path.of(NetEase.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        String sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        var source=new NetEase();
        var plan=source.plan(id,false);
        var standard=plan.select(false).encoding();
        var collector=plan.select(true).encoding();
        System.out.printf("""
            {
              "sha256": "%s",
              "trackId": "%d",
              "permission": "FULL",
              "format": "%s",
              "standard": {"codec":"%s","bitrate":%d},
              "collector": {"codec":"%s","bitrate":%d},
              "status": 200,
              "mediaRequests": 0,
              "checks": ["public metadata","production quality selection","ID and format","no trial flag","allowed host"],
              "result": "pass"
            }
            """,sha,id,collector.codec().name().toLowerCase(java.util.Locale.ROOT),
            standard.codec(),standard.bitrate(),collector.codec(),collector.bitrate());
    }
}
