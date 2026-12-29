package dev.limao.cloudvinyl;

import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.network.chat.Component;

import java.util.UUID;

/** Physical receiver discs hold a channel, never a song, owner or edition. */
public final class Receiver {
    private Receiver() {}

    public static UUID channel(ItemStack stack) {
        return stack.getItem()==CloudVinyl.BLANK ? stack.get(CloudVinyl.RECEIVER) : null;
    }
    public static Stamp mark(UUID group) {
        return Stamp.NONE.tune(group,Stamp.Role.RECEIVER);
    }
    /** One transient view per active master. The stack itself never changes. */
    static Disc broadcast(Disc master) {
        var stamp=master.stamp();
        var mark=new Stamp(stamp.owner(),stamp.name(),false,stamp.channel(),Stamp.Role.RECEIVER);
        return new Disc(master.track(),master.collector(),mark);
    }
    static void tune(ItemStack stack,UUID group) {
        if (stack.getItem()!=CloudVinyl.BLANK || stack.getCount()!=1 || channel(stack)!=null)
            throw new IllegalArgumentException("Expected one untuned blank record");
        stack.set(CloudVinyl.RECEIVER,group);
        if (java.util.Objects.equals(CloudVinyl.BLANK.components().get(DataComponents.ITEM_NAME),stack.get(DataComponents.ITEM_NAME)))
            stack.set(DataComponents.ITEM_NAME,Component.translatable("item.cloudvinyl.receiver"));
        stack.set(DataComponents.JUKEBOX_PLAYABLE,CloudVinyl.RECORD.components().get(DataComponents.JUKEBOX_PLAYABLE));
        if (CloudVinyl.id("blank_record").equals(stack.get(DataComponents.ITEM_MODEL)))
            stack.set(DataComponents.ITEM_MODEL,CloudVinyl.id("receiver"));
    }
    static void detach(ItemStack stack) {
        stack.remove(CloudVinyl.RECEIVER);
        if (Component.translatable("item.cloudvinyl.receiver").equals(stack.get(DataComponents.ITEM_NAME)))
            stack.set(DataComponents.ITEM_NAME,CloudVinyl.BLANK.components().get(DataComponents.ITEM_NAME));
        stack.remove(DataComponents.JUKEBOX_PLAYABLE);
        if (CloudVinyl.id("receiver").equals(stack.get(DataComponents.ITEM_MODEL)))
            stack.set(DataComponents.ITEM_MODEL,CloudVinyl.id("blank_record"));
    }
}
