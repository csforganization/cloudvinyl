package dev.limao.cloudvinyl.test;

import dev.limao.cloudvinyl.EngraverBlockEntity;
import dev.limao.cloudvinyl.CloudVinyl;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import snownee.jade.api.*;
import snownee.jade.api.config.IWailaConfig;
import snownee.jade.gui.PluginsConfigScreen;
import snownee.jade.gui.config.OptionsList;
import snownee.jade.gui.config.value.OptionValue;

/** Observe the final tooltip built for a real ray hit, never call the provider directly. */
public final class JadeProbe implements IWailaPlugin {
    @Override public void registerClient(IWailaClientRegistration registration) {
        Client.attach(registration);
    }
    static final class Client {
        static String last="none";
        static long measuredAt;
        static void attach(IWailaClientRegistration registration) {
            registration.addTooltipCollectedCallback((box,accessor)->{
                measuredAt=System.nanoTime();
                last="other";
                if (accessor instanceof BlockAccessor a && a.getBlockEntity() instanceof EngraverBlockEntity e) {
                    var view=e.readout();
                    long tick=a.getLevel().getGameTime();
                    last="jade length="+view.jobTicks()+" seconds="+view.seconds(tick)+" progress="+view.progress(tick)
                        +" text="+box.getTooltip().getNarration().replace('\n',' ');
                } else if (accessor instanceof BlockAccessor a && a.getBlockEntity() instanceof dev.limao.cloudvinyl.StationEntity e) {
                    var v=e.view();
                    last="jade station="+a.getPosition().getX()+" count="+v.count()+" length="+v.total()+" name="+v.operator()+
                        " loop="+v.loop()+" text="+box.getTooltip().getNarration().replace('\n',' ');
                } else if (accessor instanceof BlockAccessor a && a.getBlockEntity() instanceof dev.limao.cloudvinyl.SpotlightEntity lamp) {
                    last="jade lamp="+a.getPosition().getX()+" run="+lamp.run()+" text="+box.getTooltip().getNarration().replace('\n',' ');
                } else if (accessor instanceof BlockAccessor a && a.getBlockEntity() instanceof JukeboxBlockEntity) {
                    last="jade box="+a.getPosition().getX()+" text="+box.getTooltip().getNarration().replace('\n',' ');
                }
            });
        }
        static String center(AbstractWidget widget) {
            return (widget.getX()+widget.getWidth()/2)+","+(widget.getY()+widget.getHeight()/2);
        }
        static String options(Screen screen) {
            var plugin=IWailaConfig.get().plugin();
            String result="engraver="+plugin.get(CloudVinyl.id("engraver"))+" jukebox="+plugin.get(CloudVinyl.id("jukebox"));
            if (screen instanceof PluginsConfigScreen config) {
                String group="";
                for (var entry:config.options().children()) {
                    if (entry instanceof OptionsList.Title) group=entry.title().getString();
                    if (entry instanceof OptionValue<?> option && option.getId()!=null &&
                            option.getId().getNamespace().equals(CloudVinyl.MOD)) {
                        result+=" "+option.getId().getPath()+"@"+center(option.mainWidget())+" "+group+"/"+entry.title().getString();
                    }
                }
                result+=" save@"+center(config.saveButton);
            }
            return result;
        }
        static String sample() {
            return System.nanoTime()-measuredAt>1_500_000_000L?"stale "+last:last;
        }
    }
}
