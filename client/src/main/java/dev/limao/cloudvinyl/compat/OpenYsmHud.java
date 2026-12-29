package dev.limao.cloudvinyl.compat;

import dev.limao.cloudvinyl.client.DanceStage;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.state.EntityRenderState;

/** OpenYSM extracts its own avatar for the HUD. Its overlay marker is
 * specific to the paper doll, unlike the player's generic GUI state. */
public final class OpenYsmHud {
    private OpenYsmHud() {}
    private static final boolean INSTALLED=FabricLoader.getInstance().isModLoaded("openysm_showcase_client");
    private static MethodHandle overlay;
    private static boolean unavailable;

    public static DanceStage.Move pose(EntityRenderState state) {
        if (!INSTALLED || unavailable) return null;
        var player=Minecraft.getInstance().player;
        if (player==null) return null;
        var pose=DanceStage.pose(player);
        if (pose==null) return null;
        try {
            if (overlay==null) {
                Class<?> renderer=Class.forName("org.openysm.showcase.client.renderer.ModelPreviewRenderer");
                overlay=MethodHandles.publicLookup().findStatic(renderer,"isOverlayState",
                    MethodType.methodType(boolean.class,EntityRenderState.class));
            }
            return (boolean)overlay.invokeExact(state)?pose:null;
        } catch (Throwable failure) {
            if (failure instanceof Error fatal && !(failure instanceof LinkageError)) throw fatal;
            unavailable=true;
            dev.limao.cloudvinyl.CloudVinyl.LOG.warn("无法读取 OpenYSM 的 HUD 标记，保留世界中的舞蹈动作",failure);
            return null;
        }
    }
}
