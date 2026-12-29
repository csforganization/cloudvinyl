package dev.limao.cloudvinyl;

import dev.limao.cloudvinyl.music.Track;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Short-lived server-side views. Only the operator of this tray (or an OP)
 * receives role previews. Clients request slots, never stacks or channels. */
public final class TuningPanel {
    private TuningPanel() {}
    public record Slot(Track track,boolean collector,Stamp.Role role,boolean tuned,String owner,boolean loop,boolean lamp) {}
    public record State(long session,long revision,long pos,StationBlock.Phase phase,long due,int total,
                        boolean detach,boolean detachable,boolean reorder,String code,List<Slot> slots,String issue,String message) {}
    private static long sequence;
    private static final Map<UUID,View> views=new HashMap<>();

    private static final class View {
        final WeakReference<StationEntity> station;
        final long session=++sequence;
        long revision;
        int lastEdit=-1;
        boolean editing;
        final ItemStack[] inventory=new ItemStack[36];

        View(StationEntity station) {this.station=new WeakReference<>(station);}
        boolean valid(ServerPlayer player) {
            var table=station.get();
            return table!=null && player!=null && player.containerMenu==player.inventoryMenu
                && table.reachable(player) && table.allowed(player);
        }
        void send(ServerPlayer player,String action,String message) {
            var table=station.get();
            if (table==null) return;
            revision=++sequence;
            var items=player.getInventory();
            for (int i=0;i<inventory.length;i++) {
                var stack=items.getItem(i);
                inventory[i]=stack.getItem()==CloudVinyl.BLANK || stack.getItem()==CloudVinyl.SPOTLIGHT_ITEM || Disc.read(stack)!=null?stack.copy():ItemStack.EMPTY;
            }
            Wire.send(player,action,table.panel(session,revision,message));
        }
    }

    static void open(ServerPlayer player,StationEntity station) {
        var view=new View(station);
        if (!view.valid(player)) return;
        views.put(player.getUUID(),view);
        view.send(player,"tunerOpen","");
    }
    static void handle(ServerPlayer player,Wire.Request request) {
        var id=player.getUUID();
        var view=views.get(id);
        if (view==null) return;
        if (request.action().equals("closeTuner")) {
            if (view.session==request.id()) views.remove(id);
            return;
        }
        if (!view.valid(player)) {
            views.remove(id);
            Wire.send(player,"tunerClosed",view.session);
            return;
        }
        if (request.revision()!=view.revision) return; // a newer view is already on its way
        int now=player.level().getServer().getTickCount();
        if (view.lastEdit==now) {
            Wire.send(player,"message","操作过快，请重试");
            return;
        }
        view.lastEdit=now;
        String action=request.value();
        int slot=(int)request.id();
        if (slot!=request.id() || (action.equals("one") || action.equals("stack")) &&
                (slot<0 || slot>=view.inventory.length || !ItemStack.matches(view.inventory[slot],player.getInventory().getItem(slot)))) {
            view.send(player,"tunerState","背包内容已变化，请重新选择");
            return;
        }
        view.editing=true;
        try {
            String message=view.station.get().edit(player,action,slot);
            view.send(player,"tunerState",message);
        } finally {view.editing=false;}
    }

    static void changed(StationEntity table) {
        if (views.isEmpty() || !(table.getLevel() instanceof ServerLevel level)) return;
        refresh(level.getServer(),table,true);
    }
    // A change sends one snapshot to each affected viewer. Range checks are
    // local to open views and never send periodic inventory or time packets.
    static void refresh(MinecraftServer server,StationEntity table,boolean publish) {
        if (views.isEmpty()) return;
        views.entrySet().removeIf(entry->{
            var view=entry.getValue();
            if (view.editing || table!=null && view.station.get()!=table) return false;
            var player=server.getPlayerList().getPlayer(entry.getKey());
            if (!view.valid(player)) {
                if (player!=null) Wire.send(player,"tunerClosed",view.session);
                return true;
            }
            if (publish) view.send(player,"tunerState","");
            return false;
        });
    }
    static void disconnect(UUID id) {views.remove(id);}
    static void clear() {views.clear();}
}
