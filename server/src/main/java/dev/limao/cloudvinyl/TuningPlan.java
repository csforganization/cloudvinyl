package dev.limao.cloudvinyl;

import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

/** Validate a tray without mutating an input. The same role assignment drives
 * the preview and the actual job, regardless of where the channel key sits. */
final class TuningPlan {
    private UUID group;
    private Disc first;
    private int count,blanks,lights;
    private boolean trayWithUntunedBlanks,standard,conflict,differentSongs,untuned,legacy,orderChange;

    TuningPlan(List<ItemStack> tray) {
        for (var item:tray) include(item);
    }

    void include(ItemStack stack) {
        var disc=Disc.read(stack);
        UUID channel;
        if (stack.getItem()==CloudVinyl.SPOTLIGHT_ITEM) {
            lights++;
            channel=SpotlightEntity.channel(stack);
        } else if (disc==null) {
            if (stack.getItem()!=CloudVinyl.BLANK) throw new IllegalArgumentException("Invalid tuning input");
            blanks++;
            channel=Receiver.channel(stack);
            trayWithUntunedBlanks|=channel==null;
        } else {
            var mark=disc.stamp();
            legacy|=mark.channel().isPresent() && mark.role()==Stamp.Role.NONE;
            orderChange|=mark.role()!=(first==null?Stamp.Role.MASTER:Stamp.Role.FOLLOWER);
            if (first==null) first=disc;
            else if (first.track().id()!=disc.track().id()) differentSongs=true;
            standard|=!disc.collector();
            channel=mark.channel().orElse(null);
        }
        count++;
        if (channel==null) untuned=true;
        else if (group==null) group=channel;
        else if (!group.equals(channel)) conflict=true;
    }

    Disc first() {return first;}
    int lights() {return lights;}
    boolean hasKey() {return first!=null || group!=null && lights>0 && !trayWithUntunedBlanks;}
    int blanks() {return blanks;}
    boolean standard() {return standard;}
    boolean differentSongs() {return differentSongs;}
    String code() {return group==null?"":Stamp.shortId(group);}
    boolean detachable() {return group!=null && !conflict && !untuned;}
    boolean reorder() {return detachable() && blanks==0 && lights==0 && !differentSongs;}
    boolean unchanged() {return detachable() && !legacy && !(reorder() && orderChange);}

    String blocked(Catalog policy) {
        if (lights>0 && !policy.spotlights) return "服务器已关闭射灯";
        if (standard && !policy.allowStandardTuner) return "调谐台已禁用标准版唱片";
        if (blanks>0 && !policy.allowBlankTuner) return "调谐台已禁用空白唱片";
        if (differentSongs && !policy.allowBlankTuner) return "空白调谐已关闭，只能放入同一首歌";
        return null;
    }
    String invalid() {
        if (conflict) return "不能合并两个不同的频道 · 当前频道 "+code();
        if (differentSongs && group==null && blanks==0) return "只能放入同一首歌，多曲请先放空白盘或已调谐物品";
        if (!hasKey() && count>=StationEntity.CAPACITY) return "请留一格给有曲目的唱片";
        return null;
    }
    String cannotStart() {
        String error=invalid();
        if (error!=null) return error;
        if (!hasKey())
            return "至少需要一张有曲目的唱片";
        if (count<2) return lights>0?"请加入唱片或另一盏射灯":"至少需要两张唱片";
        if (unchanged()) return reorder()?"已在同一频道 · 可右键将另一张唱片设为主控":"已经调谐完成 · 可加入新物品或解除调谐";
        return null;
    }
    // Explicitly reordering a fully tuned single-song set can recover a lost
    // master. Extending a channel preserves all existing roles. Each new song
    // gets one master, even when existing keys appear at the end of the tray.
    List<Stamp.Role> roles(List<ItemStack> tray) {
        boolean reorder=reorder();
        var mastered=new HashSet<Long>();
        if (!reorder) for (var stack:tray) {
            var disc=Disc.read(stack);
            if (disc!=null && disc.stamp().master()) mastered.add(disc.track().id());
        }
        var roles=new ArrayList<Stamp.Role>(tray.size());
        for (var stack:tray) {
            var disc=Disc.read(stack);
            if (stack.getItem()==CloudVinyl.SPOTLIGHT_ITEM) roles.add(Stamp.Role.NONE);
            else if (disc==null) roles.add(Stamp.Role.RECEIVER);
            else if (!reorder && disc.stamp().role()!=Stamp.Role.NONE) roles.add(disc.stamp().role());
            else roles.add(mastered.add(disc.track().id())?Stamp.Role.MASTER:Stamp.Role.FOLLOWER);
        }
        return roles;
    }
    void finish(List<ItemStack> tray,boolean detach) {
        if (detach?!detachable():cannotStart()!=null) throw new IllegalStateException("Invalid tuning job");
        UUID target=group==null?UUID.randomUUID():group;
        var roles=detach?List.<Stamp.Role>of():roles(tray);
        for (int i=0;i<tray.size();i++) {
            var stack=tray.get(i);
            var disc=Disc.read(stack);
            if (stack.getItem()==CloudVinyl.SPOTLIGHT_ITEM) {
                if (detach) stack.remove(CloudVinyl.SPOTLIGHT_CHANNEL);
                else stack.set(CloudVinyl.SPOTLIGHT_CHANNEL,target);
            } else if (disc==null) {
                if (detach) Receiver.detach(stack);
                else if (Receiver.channel(stack)==null) Receiver.tune(stack,target);
            } else {
                var stamp=detach?disc.stamp().untune():disc.stamp().tune(target,roles.get(i));
                if (!stamp.equals(disc.stamp())) disc.stamp(stack,stamp);
            }
        }
    }
}
