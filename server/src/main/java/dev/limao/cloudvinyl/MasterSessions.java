package dev.limao.cloudvinyl;

import com.mojang.serialization.Codec;
import net.minecraft.core.UUIDUtil;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** One live play token per channel, shared across dimensions. A skipped chunk
 * can retain a playing jukebox in its NBT long after another master took over.
 * A resumed player must still own its token, even after the replacement ended.
 * No song list, locations, audio, loaded chunk references or per-tick writes. */
final class MasterSessions extends SavedData {
    private static final SavedDataType<MasterSessions> TYPE=new SavedDataType<>(
        CloudVinyl.id("masters"),()->new MasterSessions(Map.of()),
        Codec.unboundedMap(UUIDUtil.STRING_CODEC,UUIDUtil.CODEC).fieldOf("active").codec()
            .xmap(MasterSessions::new,data->data.active),
        DataFixTypes.SAVED_DATA_COMMAND_STORAGE);

    private final Map<UUID,UUID> active;
    private MasterSessions(Map<UUID,UUID> data) {active=new HashMap<>(data);}
    static MasterSessions of(ServerLevel level) {
        return level.getServer().overworld().getDataStorage().computeIfAbsent(TYPE);
    }
    ChannelClocks.Ticket start(UUID group) {
        var id=UUID.randomUUID();
        active.put(group,id);
        setDirty();
        return new ChannelClocks.Ticket(group,id);
    }
    boolean valid(ChannelClocks.Ticket ticket) {
        return ticket.id().equals(active.get(ticket.group()));
    }
    boolean claimed(UUID group) {return active.containsKey(group);}
    void end(ChannelClocks.Ticket ticket) {
        if (active.remove(ticket.group(),ticket.id())) setDirty();
    }
}
