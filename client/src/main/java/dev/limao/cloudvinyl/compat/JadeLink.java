package dev.limao.cloudvinyl.compat;

import dev.limao.cloudvinyl.CloudVinyl;
import dev.limao.cloudvinyl.CollectorJukebox;
import dev.limao.cloudvinyl.client.CloudClient;
import dev.limao.cloudvinyl.client.Listening;
import dev.limao.cloudvinyl.music.Track;
import net.fabricmc.fabric.api.attachment.v1.AttachmentTarget;
import net.minecraft.world.level.block.JukeboxBlock;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import dev.limao.cloudvinyl.EngraverBlock;
import dev.limao.cloudvinyl.StationEntity;
import dev.limao.cloudvinyl.SpotlightBlock;
import dev.limao.cloudvinyl.SpotlightEntity;
import dev.limao.cloudvinyl.client.DanceStage;
import dev.limao.cloudvinyl.StationBlock;
import dev.limao.cloudvinyl.EngraverBlockEntity;
import dev.limao.cloudvinyl.EngraverReadout;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import snownee.jade.api.*;
import snownee.jade.api.config.IPluginConfig;
import snownee.jade.api.ui.BoxStyle;
import snownee.jade.api.ui.JadeUI;
import snownee.jade.api.ui.MessageType;
import snownee.jade.api.view.ProgressView;

/** Jade discovers this entrypoint only when installed. Keep client types inside the provider. */
public final class JadeLink implements IWailaPlugin {
    @Override public void registerClient(IWailaClientRegistration registration) {
        registration.registerBlockComponent(Engraver.INSTANCE,EngraverBlock.class);
        registration.registerBlockComponent(Jukebox.INSTANCE,JukeboxBlock.class);
        registration.registerBlockComponent(Lamp.INSTANCE,SpotlightBlock.class);
        for (var station:Station.values()) registration.registerBlockComponent(station,StationBlock.class);
        var category=Component.translatable("itemGroup.cloudvinyl");
        for (var id:new Identifier[]{Engraver.ID,Jukebox.ID,Station.BINDER.id,Station.CHANNEL.id,Station.UNSEALER.id,Lamp.ID}) {
            registration.markAsClientFeature(id);
            registration.setConfigCategoryOverride(id,category);
        }
        CloudClient.jadeSettings=parent->{
            var page=registration.createPluginConfigScreen(parent,category);
            var gui=Minecraft.getInstance().gui;
            gui.setScreen(page);
            if (gui.screen()!=page) return;
            try {
                CategoryJump.finish(page);
            } catch (LinkageError | RuntimeException unavailable) {
                // Other Jade layouts can still perform the official category jump.
                CloudVinyl.LOG.debug("沿用 Jade 内置分组定位",unavailable);
            }
        };
    }

    // The Jade 26.2.11 list interpolates towards its target using the real
    // frame delta. On slow frames it can oscillate beyond the viewport.
    // Finish that one jump after init, never track or override user scrolling.
    // Keep non-API widget references out of the plugin registration class.
    private static final class CategoryJump {
        static void finish(net.minecraft.client.gui.screens.Screen page) {
            if (!(page instanceof snownee.jade.gui.PluginsConfigScreen config)) return;
            var list=config.options();
            var entries=list.children();
            int title=-1;
            for (int i=0;i<entries.size();i++) {
                var entry=entries.get(i);
                if (entry instanceof snownee.jade.gui.config.OptionsList.Title) title=i;
                if (entry instanceof snownee.jade.gui.config.value.OptionValue<?> option &&
                        option.getId()!=null && CloudVinyl.MOD.equals(option.getId().getNamespace())) {
                    int row=title>=0?title:i;
                    // Jade previews the targeted block at the top of the page.
                    // Leave the heading and all four controls clear of that overlay.
                    int end=Math.min(i+3,entries.size()-1);
                    int height=list.getRowBottom(end)-list.getRowTop(row);
                    double offset=list.getRowTop(row)-list.getRowTop(0)-Math.max(0,list.getHeight()-height)/2.0;
                    list.forceSetScrollAmount(Math.clamp(offset,0,list.maxScrollAmount()));
                    return;
                }
            }
        }
    }

    private enum Engraver implements IBlockComponentProvider {
        INSTANCE;
        private static final Identifier ID=CloudVinyl.id("engraver");
        @Override public Identifier getUid() { return ID; }

        @Override public void appendTooltip(ITooltip tip,BlockAccessor target,IPluginConfig config) {
            var phase=target.getBlockState().getValue(EngraverBlock.PHASE);
            var view=target.getBlockEntity() instanceof EngraverBlockEntity machine
                ?machine.readout():EngraverReadout.EMPTY;
            long now=target.getLevel().getGameTime();
            int seconds=view.seconds(now);
            var status=switch (phase) {
                case EMPTY -> Component.translatable("cloudvinyl.jade.empty");
                case BOUND -> Component.translatable("cloudvinyl.jade.bound");
                case WORKING -> seconds>0?Component.translatable("cloudvinyl.jade.time",seconds)
                    :Component.translatable("cloudvinyl.jade.working");
                case READY -> Component.translatable("cloudvinyl.jade.ready");
            };
            tip.add(status.withStyle(switch (phase) {
                case EMPTY -> ChatFormatting.GRAY;
                case BOUND -> ChatFormatting.AQUA;
                case WORKING -> ChatFormatting.GOLD;
                case READY -> ChatFormatting.GREEN;
            }));
            if (phase!=EngraverBlock.Phase.EMPTY && !view.title().isEmpty()) song(tip,view.title(),view.artist());
            if (phase==EngraverBlock.Phase.WORKING && view.jobTicks()>0) progress(tip,view.progress(now));
        }
    }

    private enum Lamp implements IBlockComponentProvider {
        INSTANCE;
        private static final Identifier ID=CloudVinyl.id("spotlight");
        @Override public Identifier getUid() {return ID;}
        @Override public void appendTooltip(ITooltip tip,BlockAccessor target,IPluginConfig config) {
            if (!(target.getBlockEntity() instanceof SpotlightEntity lamp)) return;
            String state=!CloudClient.catalog.spotlights?"off":lamp.code().isEmpty()?"tune":
                !lamp.active()?"wait":DanceStage.audioDriven(lamp.run())?"active":"clock";
            tip.add(Component.translatable("cloudvinyl.lamp."+state).withStyle(lamp.active()?ChatFormatting.AQUA:ChatFormatting.GRAY));
            if (!lamp.code().isEmpty()) tip.add(Component.translatable("cloudvinyl.channel",lamp.code()).withStyle(ChatFormatting.LIGHT_PURPLE));
            var mode=Component.translatable("cloudvinyl.lamp."+lamp.mode().name().toLowerCase(java.util.Locale.ROOT));
            tip.add(Component.translatable("cloudvinyl.lamp.mode",mode,CloudClient.catalog.spotlightRange).withStyle(ChatFormatting.GOLD));
            tip.add(Component.translatable("cloudvinyl.lamp.use").withStyle(ChatFormatting.GRAY));
        }
    }

    private enum Station implements IBlockComponentProvider {
        BINDER("binder"),CHANNEL("channel_station"),UNSEALER("unsealer");
        private final Identifier id;
        Station(String path) {id=CloudVinyl.id(path);}
        @Override public Identifier getUid() {return id;}
        @Override public void appendTooltip(ITooltip tip,BlockAccessor target,IPluginConfig config) {
            if (!(target.getBlockState().getBlock() instanceof StationBlock block) || block.channel()!=(this==CHANNEL) || block.unsealer()!=(this==UNSEALER)
                    || !(target.getBlockEntity() instanceof StationEntity machine)) return;
            var phase=target.getBlockState().getValue(StationBlock.PHASE);
            var view=machine.view();
            var now=target.getLevel().getGameTime();
            if (block.unsealer()) {
                String key=switch (phase) {case WORKING->"progress";case READY->"ready";default->"info";};
                tip.add(Component.translatable("cloudvinyl.unseal."+key,(view.remaining(now)+19)/20)
                    .withStyle(phase==StationBlock.Phase.READY?ChatFormatting.GREEN:ChatFormatting.GOLD));
                if (phase==StationBlock.Phase.EMPTY) {tip.add(CloudClient.unsealerEditions());return;}
                if (view.blanks()>0) tip.add(Component.translatable(phase==StationBlock.Phase.READY?"item.cloudvinyl.blank_record":"item.cloudvinyl.receiver"));
                else if (!view.title().isEmpty()) song(tip,view.title(),view.artist());
                if (!view.code().isEmpty()) tip.add(Component.translatable("cloudvinyl.channel",view.code()).withStyle(ChatFormatting.LIGHT_PURPLE));
                if (!view.operator().isEmpty()) tip.add(Component.translatable("cloudvinyl.jade.operator",view.operator(),view.count()).withStyle(ChatFormatting.GRAY));
                if (phase==StationBlock.Phase.WORKING && view.total()>0) progress(tip,view.progress(now));
                return;
            }
            boolean blanksDisabled=(view.blanks()>0 || view.differentSongs()) && !CloudClient.catalog.allowBlankTuner;
            boolean blocked=view.hasStandard() && !CloudClient.catalog.allowsStandard(block.channel()) || blanksDisabled;
            boolean lamps=view.lights()>0;
            blocked|=lamps && !CloudClient.catalog.spotlights;
            var status=switch (phase) {
                case EMPTY -> Component.translatable(block.channel()?"cloudvinyl.jade.channel_empty":"cloudvinyl.jade.binder_empty");
                case LOADED -> Component.translatable(lamps && !CloudClient.catalog.spotlights?"cloudvinyl.lamp.off":
                    lamps && !blocked && !view.unchanged()?(view.title().isEmpty() && view.code().isEmpty()?"cloudvinyl.jade.need_music":"cloudvinyl.lamp.loaded"):blanksDisabled?"cloudvinyl.jade.disabled_blank":
                    blocked?"cloudvinyl.jade.disabled_batch":view.unchanged()?"cloudvinyl.jade.unchanged":
                    view.blanks()==view.count()?"cloudvinyl.jade.need_music":
                    view.count()>=2?"cloudvinyl.jade.loaded":!view.code().isEmpty()?"cloudvinyl.jade.add_record":
                    CloudClient.catalog.allowBlankTuner?"cloudvinyl.jade.need_pair":"cloudvinyl.jade.need_more",view.count());
                case WORKING -> Component.translatable(view.detach()?"cloudvinyl.jade.detaching":block.channel()?"cloudvinyl.jade.grouping":
                    view.loop()?"cloudvinyl.jade.binding_loop":"cloudvinyl.jade.binding",(view.remaining(now)+19)/20);
                case READY -> Component.translatable(lamps?"cloudvinyl.lamp.done":view.detach()?"cloudvinyl.jade.detached":"cloudvinyl.jade.done",view.count());
            };
            tip.add(status.withStyle(switch (phase) {
                case EMPTY -> ChatFormatting.GRAY;
                case LOADED -> blocked?ChatFormatting.RED:ChatFormatting.AQUA;
                case WORKING -> ChatFormatting.GOLD;
                case READY -> ChatFormatting.GREEN;
            }));
            if (phase==StationBlock.Phase.EMPTY || phase==StationBlock.Phase.LOADED)
                tip.add(CloudClient.stationEditions(block.channel()));
            if (block.channel() && !blocked && (phase==StationBlock.Phase.EMPTY || phase==StationBlock.Phase.LOADED)) {
                tip.add(Component.translatable(view.code().isEmpty()?"cloudvinyl.tune_master":CloudClient.catalog.allowBlankTuner?"cloudvinyl.tune_extend":"cloudvinyl.tune_fixed")
                    .withStyle(ChatFormatting.GOLD));
                if (CloudClient.catalog.allowBlankTuner && view.count()<StationEntity.CAPACITY) tip.add(CloudClient.blankHint());
            }
            if (phase==StationBlock.Phase.EMPTY) return;
            if (view.differentSongs()) tip.add(Component.translatable(view.detach() || blocked?"cloudvinyl.jade.several":"cloudvinyl.jade.multiple").withStyle(ChatFormatting.GOLD));
            else if (!view.title().isEmpty()) song(tip,view.title(),view.artist());
            if (lamps) tip.add(Component.translatable("cloudvinyl.lamp.count",view.lights()).withStyle(ChatFormatting.AQUA));
            if (view.blanks()>0) tip.add(Component.translatable(view.detach()?"cloudvinyl.jade.blanks_plain":"cloudvinyl.jade.blanks",view.blanks()).withStyle(ChatFormatting.LIGHT_PURPLE));
            if (!view.operator().isEmpty()) tip.add(Component.translatable("cloudvinyl.jade.operator",view.operator(),view.count()).withStyle(ChatFormatting.GRAY));
            if (phase==StationBlock.Phase.LOADED) tip.add(Component.translatable("cloudvinyl.jade.return").withStyle(ChatFormatting.GRAY));
            if (!view.code().isEmpty()) tip.add(Component.translatable("cloudvinyl.channel",view.code()).withStyle(ChatFormatting.LIGHT_PURPLE));
            if (phase==StationBlock.Phase.WORKING && view.total()>0) progress(tip,view.progress(now));
        }
    }

    private enum Jukebox implements IBlockComponentProvider {
        INSTANCE;
        private static final Identifier ID=CloudVinyl.id("jukebox");
        @Override public Identifier getUid() { return ID; }
        // Jade's generic row uses the shared jukebox_song description. Replace
        // just that line, and only after positively identifying a CloudVinyl disc.
        @Override public int getDefaultPriority() { return 100; }
        @Override public void appendTooltip(ITooltip tip,BlockAccessor target,IPluginConfig config) {
            if (!target.getBlockState().getValue(JukeboxBlock.HAS_RECORD) ||
                    !(target.getBlockEntity() instanceof JukeboxBlockEntity box)) return;
            var stopped=((AttachmentTarget)box).getAttached(CollectorJukebox.STOPPED);
            var play=stopped==null?Listening.inspect(box.getBlockPos()):null;
            var stamp=((AttachmentTarget)box).getAttached(CollectorJukebox.STAMP);
            if (stamp!=null) CloudClient.marks(stamp,tip::add);
            if (stamp!=null && stamp.bound())
                tip.add(Component.translatable("cloudvinyl.break_warning").withStyle(ChatFormatting.RED));
            if (stopped==null && play==null) {
                if (stamp!=null && stamp.receiver()) {
                    tip.remove(JadeIds.MC_JUKEBOX);
                    tip.add(Component.translatable("cloudvinyl.jade.wait_master").withStyle(ChatFormatting.GRAY));
                }
                return;
            }
            Track track=play!=null?play.track():stopped.track();
            boolean gold=play!=null?play.collector():stopped.collector();
            tip.remove(JadeIds.MC_JUKEBOX);
            var edition=Component.translatable(gold?"cloudvinyl.jade.collector":"cloudvinyl.jade.standard")
                .withStyle(gold?ChatFormatting.GOLD:ChatFormatting.AQUA);
            String time=(play==null?"":Track.time(play.elapsed())+" / ")+Track.time(track.durationMs());
            tip.add(edition.append(Component.literal("   "+time).withStyle(ChatFormatting.WHITE)));
            song(tip,track.title(),track.artist());
            var state=play!=null?play.state():Component.translatable(stamp!=null && stamp.follows()?
                "cloudvinyl.jade.wait_master":stamp!=null && stamp.bound()?"cloudvinyl.jade.locked_end":"cloudvinyl.jade.stopped");
            tip.add(state.getStyle().getColor()!=null?state:state.copy().withStyle(play==null?ChatFormatting.GRAY:ChatFormatting.GREEN));
            if (play!=null) progress(tip,play.elapsed()/(float)track.durationMs());
        }
    }

    private static void progress(ITooltip tip,float fraction) {
        var bar=new ProgressView(ProgressView.Part.of(fraction,MessageType.SUCCESS),null,
            JadeUI.progressStyle().fitContentX(true).fitContentY(false),BoxStyle.nestedBox());
        tip.add(JadeUI.progress(bar,96,6));
    }
    private static void song(ITooltip tip,String title,String artist) {
        var font=Minecraft.getInstance().font;
        int width=Math.clamp(Minecraft.getInstance().getWindow().getGuiScaledWidth()-96,100,184);
        int author=Math.min(font.width(artist),width*2/5);
        var row=Component.literal(fit(title,width-author-font.width(" · ")));
        if (author>0) row.append(Component.literal(" · "+fit(artist,author)).withStyle(ChatFormatting.GRAY));
        tip.add(row);
    }
    private static String fit(String text,int width) {
        var font=Minecraft.getInstance().font;
        return font.width(text)<=width?text:font.plainSubstrByWidth(text,width-font.width("…"))+"…";
    }
}
