package dev.limao.cloudvinyl.mixin;

import dev.limao.cloudvinyl.client.Listening;
import dev.limao.cloudvinyl.client.DirectionalBass;
import com.mojang.blaze3d.audio.SoundBuffer;
import com.mojang.blaze3d.audio.Channel;
import java.util.function.Consumer;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.client.Options;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.spongepowered.asm.mixin.Unique;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.concurrent.CompletableFuture;
import dev.limao.cloudvinyl.client.StreamSound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.ChannelAccess;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundSource;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;

@Mixin(SoundEngine.class)
abstract class SoundEngineMixin {
    @Shadow @Final private Map<SoundInstance,ChannelAccess.ChannelHandle> instanceToChannel;

    @Inject(method="play",at=@At("RETURN"))
    private void cloudvinyl$bind(SoundInstance instance, CallbackInfoReturnable<SoundEngine.PlayResult> ci) {
        if (instance instanceof StreamSound sound) sound.bind(instanceToChannel.get(instance));
    }

    // Mark only streams set up by the game. Background music and UI events
    // stay dry even if another mod assigns them world coordinates.
    @ModifyArg(method="play",at=@At(value="INVOKE",ordinal=0,
        target="Lnet/minecraft/client/sounds/ChannelAccess$ChannelHandle;execute(Ljava/util/function/Consumer;)V"),index=0)
    private Consumer<Channel> cloudvinyl$streamCategory(Consumer<Channel> setup,@Local(argsOnly=true) SoundInstance instance) {
        if (!instance.getSound().shouldStream()) return setup;
        boolean spatial=DirectionalBass.spatial(instance);
        return channel->{
            if (channel instanceof DirectionalBass.Voice voice) voice.cloudvinyl$spatial(spatial);
            setup.accept(channel);
        };
    }

    // Keep an independent vanilla cache for spatial effects. A click and a
    // world sound can share a resource without either overwriting the other.
    @Unique private SoundBufferLibrary cloudvinyl$spatial;
    @Inject(method="<init>",at=@At("RETURN"))
    private void cloudvinyl$library(SoundManager manager,Options options,ResourceProvider provider,CallbackInfo ci) {
        cloudvinyl$spatial=new SoundBufferLibrary(provider);
    }
    @WrapOperation(method="play",at=@At(value="INVOKE",target="Lnet/minecraft/client/sounds/SoundBufferLibrary;getCompleteBuffer(Lnet/minecraft/resources/Identifier;)Ljava/util/concurrent/CompletableFuture;"))
    private CompletableFuture<SoundBuffer> cloudvinyl$static(SoundBufferLibrary library,Identifier path,
            Operation<CompletableFuture<SoundBuffer>> original,@Local(argsOnly=true) SoundInstance instance) {
        return DirectionalBass.active() && DirectionalBass.spatial(instance)?DirectionalBass.load(cloudvinyl$spatial,path):original.call(library,path);
    }
    @Inject(method="destroy",at=@At(value="INVOKE",target="Lnet/minecraft/client/sounds/SoundBufferLibrary;clear()V"))
    private void cloudvinyl$releaseSpatial(CallbackInfo ci) {cloudvinyl$spatial.clear();}

    // A server /stopsound request is intentional, unlike a lost OpenAL voice.
    @Inject(method="stop(Lnet/minecraft/resources/Identifier;Lnet/minecraft/sounds/SoundSource;)V",at=@At("HEAD"))
    private void cloudvinyl$stopCommand(Identifier id, SoundSource source, CallbackInfo ci) {
        Listening.stopCommand(id,source);
    }

    @Inject(method = "reload", at = @At("RETURN"))
    private void cloudvinyl$deviceChanged(CallbackInfo ci) {
        Listening.soundEngineReloaded();
    }
}
