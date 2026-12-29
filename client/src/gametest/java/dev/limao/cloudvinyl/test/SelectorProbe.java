package dev.limao.cloudvinyl.test;

import dev.ftb.mods.ftblibrary.client.config.editable.EditableItemStack;
import dev.ftb.mods.ftblibrary.client.config.gui.resource.SelectItemStackScreen;
import dev.limao.cloudvinyl.*;

final class SelectorProbe {
    static void verify() {
        var index=SelectItemStackScreen.KNOWN_MODES;
        for(int k=0;k<24;k++) {
            var mode=index.getCurrentSearchMode().orElseThrow();
            if(mode.getDisplayName().getString().equals("云胶典藏")) {
                var all=mode.getAllResources();
                Fixture.check(all.size()==CloudVinyl.creative.size(),"FTB selector size="+all.size());
                var config=new EditableItemStack(true,false);
                for (var item:all) {
                    config.setResource(item);
                    var disc=Disc.read(config.getValue());
                    Fixture.check(disc!=null && disc.collector() && CloudVinyl.creative.contains(disc.track()),"FTB select "+disc);
                }
                new SelectItemStackScreen(config,(ok)->{}).openGui();
                return;
            }
            index.nextMode();
        }
        throw new AssertionError("No CloudVinyl mode");
    }
}
