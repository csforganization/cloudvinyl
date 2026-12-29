package dev.limao.cloudvinyl.test.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.io.IOException;
import java.net.*;

/** Test JAR only. An isolated HTTP fixture serves generated non-musical pulses. */
@Mixin(targets="dev.limao.cloudvinyl.client.DirectAudio",remap=false)
abstract class SyntheticDirect {
    @Inject(method="open",at=@At("HEAD"),cancellable=true)
    private static void fixture(URI uri,CallbackInfoReturnable<Socket> cir) throws IOException {
        if (!"fixture.invalid".equals(uri.getHost()) || !"http".equals(uri.getScheme())) return;
        var path=java.nio.file.Path.of("fixture-http-port");
        if (!java.nio.file.Files.isRegularFile(path)) throw new IOException("Missing local fixture");
        int port=Integer.parseInt(java.nio.file.Files.readString(path).trim());
        if (port<1024 || port==25566) throw new IOException("Invalid test port");
        cir.setReturnValue(new Socket(InetAddress.getByName("127.0.0.1"),port));
    }
}
