package dev.limao.cloudvinyl;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.limao.cloudvinyl.music.Track;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.world.item.component.ItemLore;
import java.util.List;

public record Disc(Track track, boolean collector, Stamp stamp) {
    public Disc(Track track,boolean collector) { this(track,collector,Stamp.NONE); }
    /** Keep names, lore, model overrides and components added by other mods. */
    public void stamp(ItemStack stack,Stamp value) {
        stack.set(CloudVinyl.DISC,new Disc(track,collector,value));
        if (value.master()!=stamp.master()) {
            var normal=CloudVinyl.id(collector?"collector":"record");
            var master=CloudVinyl.id(collector?"collector_master":"record_master");
            var model=stack.get(DataComponents.ITEM_MODEL);
            if (normal.equals(model) || master.equals(model))
                stack.set(DataComponents.ITEM_MODEL,value.master()?master:normal);
        }
    }
    public static final Codec<Disc> CODEC = RecordCodecBuilder.create(i -> i.group(
        Track.CODEC.fieldOf("song").forGetter(Disc::track),
        Codec.BOOL.fieldOf("collector").forGetter(Disc::collector),
        Stamp.CODEC.optionalFieldOf("stamp",Stamp.NONE).forGetter(Disc::stamp)
    ).apply(i, Disc::new));

    public ItemStack stack() {
        var stack = new ItemStack(CloudVinyl.RECORD);
        stack.set(CloudVinyl.DISC, this);
        stack.set(DataComponents.ITEM_NAME, Component.literal((collector ? "✦ " : "") + track.title())
            .withStyle(collector ? ChatFormatting.GOLD : ChatFormatting.AQUA));
        stack.set(DataComponents.LORE, new ItemLore(List.of(
            Component.literal(track.artist() + "  ·  " + Track.time(track.durationMs())).withStyle(ChatFormatting.GRAY),
            Component.translatable(collector ? "cloudvinyl.collector" : "cloudvinyl.ordinary")
                .withStyle(collector ? ChatFormatting.GOLD : ChatFormatting.DARK_AQUA),
            Component.literal(track.sourceLabel()+"  #" + track.id()).withStyle(ChatFormatting.DARK_GRAY))));
        if (stamp.master()) stack.set(DataComponents.ITEM_MODEL,CloudVinyl.id(collector?"collector_master":"record_master"));
        else if (collector) stack.set(DataComponents.ITEM_MODEL, CloudVinyl.id("collector"));
        stack.set(DataComponents.CUSTOM_MODEL_DATA, new CustomModelData(List.of(), List.of(), List.of(), List.of(track.color())));
        return stack;
    }
    public static Disc read(ItemStack stack) {
        return stack.getItem() == CloudVinyl.RECORD ? stack.get(CloudVinyl.DISC) : null;
    }
    public static boolean rewardAllowed(ItemStack stack) {
        if (stack.getItem() != CloudVinyl.RECORD) return true;
        var disc = read(stack);
        return disc != null && disc.collector;
    }
}
