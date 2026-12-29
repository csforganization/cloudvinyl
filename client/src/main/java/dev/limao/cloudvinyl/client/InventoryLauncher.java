package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.CloudVinyl;
import dev.limao.cloudvinyl.mixin.ContainerAccessor;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.inventory.*;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;

/** Keep the button anchored when vanilla moves an inventory to show its recipe book. */
final class InventoryLauncher extends Button {
    private static final Component LABEL=Component.literal("云胶唱片 · OP 管理面板");
    private final AbstractContainerScreen<?> owner;
    private long requested;

    static void register() {
        ScreenEvents.AFTER_INIT.register((mc,screen,width,height)->{
            if (!(screen instanceof InventoryScreen || screen instanceof CreativeModeInventoryScreen)) return;
            var widgets=Screens.getWidgets(screen);
            if (widgets.stream().anyMatch(InventoryLauncher.class::isInstance)) return;
            var entry=new InventoryLauncher((AbstractContainerScreen<?>)screen);
            widgets.add(entry);
            ScreenEvents.beforeExtract(screen).register((s,g,mx,my,delta)->entry.refresh());
        });
    }
    private InventoryLauncher(AbstractContainerScreen<?> owner) {
        super(0,0,20,20,LABEL,b->((InventoryLauncher)b).open(),DEFAULT_NARRATION);
        this.owner=owner;
        setTooltip(Tooltip.create(LABEL));
        refresh();
    }
    private void refresh() {
        var bounds=(ContainerAccessor)owner;
        boolean creative=owner instanceof CreativeModeInventoryScreen;
        setX(bounds.cloudvinyl$left()+(creative?-23:147));
        setY(bounds.cloudvinyl$top()+(creative?4:59));
        visible=CloudClient.operator && Minecraft.getInstance().player!=null && owner.getMenu().getCarried().isEmpty();
        active=visible && PixelScreen.now()>=requested;
    }
    private void open() {
        refresh();
        if (!active || Minecraft.getInstance().gui.screen()!=owner) return;
        requested=PixelScreen.now()+1200;
        active=false;
        CloudClient.openFromInventory(owner);
    }
    @Override protected void extractContents(GuiGraphicsExtractor g,int mx,int my,float delta) {
        extractDefaultSprite(g);
        g.blit(RenderPipelines.GUI_TEXTURED,CloudVinyl.id("textures/gui/logo.png"),getX()+2,getY()+2,0f,0f,16,16,16,16);
    }
}
