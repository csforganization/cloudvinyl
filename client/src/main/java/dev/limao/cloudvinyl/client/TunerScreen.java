package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.*;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

import static dev.limao.cloudvinyl.StationBlock.Phase;

/** No ghost stacks or client-side inventory changes. The tray is an output
 * preview prepared by the same server-side plan that completes the job. */
final class TunerScreen extends PixelScreen {
    private TuningPanel.State state;
    private final List<ItemStack> icons=new ArrayList<>();
    private int cell,left,right,grid;
    private int masters,followers,receivers,lights;
    private boolean confirm;
    private long displayed;

    TunerScreen(TuningPanel.State initial) {super("调谐台");update(initial);}
    long session() {return state.session();}
    void update(TuningPanel.State next) {
        if (state!=null && (next.session()!=session() || next.revision()<=state.revision())) return;
        state=next;
        confirm=false;
        reply(state.message());
        icons.clear();
        masters=followers=receivers=lights=0;
        for (var slot:state.slots()) {
            if (slot.lamp()) {lights++;icons.add(new ItemStack(CloudVinyl.SPOTLIGHT_ITEM));continue;}
            var item=slot.track()==null?new ItemStack(CloudVinyl.BLANK):new Disc(slot.track(),slot.collector()).stack();
            switch(slot.role()) {
                case MASTER -> {
                    masters++;
                    item.set(DataComponents.ITEM_MODEL,CloudVinyl.id(slot.collector()?"collector_master":"record_master"));
                }
                case RECEIVER -> {receivers++;item.set(DataComponents.ITEM_MODEL,CloudVinyl.id("receiver"));}
                case FOLLOWER -> followers++;
                default -> {}
            }
            icons.add(item);
        }
    }
    @Override protected void init() {
        area(464,266);
        cell=Math.clamp(Math.min((w-32)/17,(h-161)/4),16,24);
        int margin=(w-17*cell-16)/2;
        left=x+margin;
        right=x+w-margin-8*cell;
        grid=y+89;
    }
    private boolean editable() {
        return state.phase()==Phase.EMPTY || state.phase()==Phase.LOADED;
    }
    private String refusal(ItemStack stack) {
        if (!editable()) return state.phase()==Phase.WORKING?"请等待本批完成":"请先取回成品";
        if (icons.size()>=StationEntity.CAPACITY) return "托盘已满";
        var d=Disc.read(stack);
        if (stack.getItem()==CloudVinyl.SPOTLIGHT_ITEM) {
            if (!CloudClient.catalog.spotlights) return "服务器已关闭射灯";
        } else if (d==null) {
            if (!CloudClient.catalog.allowBlankTuner) return "服务器已关闭空白调谐";
            if (icons.size()==StationEntity.CAPACITY-1 && icons.size()==receivers) return "最后一格需放入有曲目的唱片";
        } else {
            if (!d.collector() && !CloudClient.catalog.allowStandardTuner) return "服务器未开放标准版调谐";
            if (!CloudClient.operator && !d.stamp().allows(minecraft.player)) return "已绑定给 "+d.stamp().ownerLabel();
        }
        return null;
    }
    private void send(String action,int slot) {
        if (!busy() && displayed==state.revision()) request("tune",slot,state.revision(),action);
    }
    private static int inventorySlot(int index) {return (index+9)%36;}
    @Override public boolean mouseClicked(MouseButtonEvent event,boolean dbl) {
        if (!confirm && editable() && event.button()==1 && !dbl && !busy()) {
            int row=((int)event.y()-grid)/cell;
            int u=(int)event.x();
            if (event.y()>=grid && row<4) {
                if (u>=left && u<left+9*cell) {
                    int slot=inventorySlot(row*9+(u-left)/cell);
                    var stack=minecraft.player.getInventory().getItem(slot);
                    if ((stack.getItem()==CloudVinyl.BLANK || stack.getItem()==CloudVinyl.SPOTLIGHT_ITEM) && refusal(stack)==null) {
                        send("stack",slot);
                        return true;
                    }
                } else if (u>=right && u<right+8*cell) {
                    int i=row*8+(u-right)/cell;
                    if (i>0 && i<icons.size() && state.slots().get(i).track()!=null) {
                        send("first",i);
                        return true;
                    }
                }
            }
        }
        return super.mouseClicked(event,dbl);
    }
    private void frame(int a,int b,ItemStack item,boolean hover,int tint) {
        bevel(a,b,cell,cell,hover?LIME:tint,hover?TEAL:0xffbca886,0xfffffae9);
        if (!item.isEmpty()) {
            int ix=a+(cell-16)/2,iy=b+(cell-16)/2;
            g.fakeItem(item,ix,iy);
            if (item.getCount()>1) g.itemDecorations(font,item,ix,iy);
        }
    }
    private void inventory(int index) {
        int slot=inventorySlot(index);
        var stack=minecraft.player.getInventory().getItem(slot);
        int a=left+index%9*cell,b=grid+index/9*cell;
        boolean hover=!confirm && over(a,b,cell,cell);
        boolean blank=stack.getItem()==CloudVinyl.BLANK;
        boolean lamp=stack.getItem()==CloudVinyl.SPOTLIGHT_ITEM;
        boolean disc=lamp || blank || Disc.read(stack)!=null;
        String reason=disc?refusal(stack):null;
        boolean active=disc && !busy() && reason==null;
        frame(a,b,stack,hover && active,active?PAPER:index>=27?0xffd1c2a6:SAND);
        if (disc && !stack.isEmpty()) {
            if (active) zone("load."+slot,a,b,cell,cell,()->{if (!doubleClick) send("one",slot);});
            if (hover) {
                var group=lamp?SpotlightEntity.channel(stack):Receiver.channel(stack);
                var d=Disc.read(stack);
                String code=d!=null?d.stamp().code():group!=null?Receiver.mark(group).code():"";
                String hint=reason!=null?"\n"+reason:!active?"":(blank || lamp) && stack.getCount()>1?"\n左键放一件 · 右键批量放入":"\n左键放入一件";
                String edition=d==null?"":d.collector()?" · 典藏版":" · 标准版";
                tooltip(stack.getHoverName().getString()+edition+(code.isEmpty()?"":"\n频道 "+code)+hint);
            }
        } else if (hover && !stack.isEmpty()) g.setTooltipForNextFrame(font,stack,mx,my);
    }
    private void tray(int index) {
        int a=right+index%8*cell,b=grid+index/8*cell;
        boolean filled=index<icons.size();
        boolean hover=!confirm && filled && over(a,b,cell,cell);
        boolean active=editable() && !busy() && filled;
        var slot=filled?state.slots().get(index):null;
        int tint=!filled?SAND:slot.lamp()?0xffbadbef:switch(slot.role()) {
            case MASTER -> 0xffffe4a3;
            case FOLLOWER -> LIME;
            case RECEIVER -> 0xffe3d6f1;
            case NONE -> PAPER;
        };
        frame(a,b,filled?icons.get(index):ItemStack.EMPTY,hover && active,tint);
        if (active) zone("tray."+index,a,b,cell,cell,()->{if (!doubleClick) send("back",index);});
        if (!hover) return;
        String role=slot.lamp()?(state.detach()?"解除频道":"射灯 · 由主控的音乐驱动"):switch(slot.role()) {
            case MASTER -> "主控 · 插入后控制频道";
            case FOLLOWER -> "同曲跟随 · 只跟随本曲";
            case RECEIVER -> "接收盘 · 曲目和绑定随主控切换";
            case NONE -> "未调谐";
        };
        String title=slot.lamp()?"射灯":slot.track()==null?slot.tuned()?"调谐接收盘":"空白唱片":
            slot.track().title()+" · "+(slot.collector()?"典藏版":"标准版")+"\n"+slot.track().artist();
        String marks=slot.owner().isEmpty()?"":"\n绑定者 "+slot.owner()+(slot.loop()?" · 保留循环":"");
        String help=active?"\n左键退回"+(index>0 && slot.track()!=null?" · 右键移到首位":""):"";
        tooltip(title+(slot.tuned() && editable()?"\n原频道 "+state.code():"")+"\n"+role+marks+help);
    }
    @Override protected void draw() {
        if (minecraft.player==null || minecraft.level==null) return;
        displayed=state.revision();
        boolean compact=w<380;
        int a=x+11,wide=w-22,b=y+39;
        box(a,b,wide,25,PINE);
        glyph(Icon.GRID,a+6,b+6,MINT);
        String channel=state.code().isEmpty()?state.detach()?"已解除调谐":"新建频道":"频道 "+state.code();
        text(channel,a+24,b+8,GOLD);
        String stats=state.detach()?"解除调谐  × "+icons.size():"主控 "+masters+"   跟随 "+followers+"   接收 "+receivers;
        if (lights>0 && !state.detach()) stats=compact?"主 "+masters+"  随 "+followers+"  收 "+receivers+"  灯 "+lights:stats+"   射灯 "+lights;
        right(stats,a+wide-8,b+8,WHITE);
        int cap=grid-16;
        text("我的背包",left,cap,TEAL);
        if (editable()) right(compact || !CloudClient.catalog.allowBlankTuner?"点击放入":"左键单件 · 右键批量",left+9*cell,cap,FAINT);
        text(state.phase()==Phase.READY?"已完成":"托盘预览",right,cap,TEAL);
        right(icons.size()+" / "+StationEntity.CAPACITY,right+8*cell,cap,FAINT);
        box(right-8,cap-1,1,4*cell+17,LINE);
        for (int i=0;i<36;i++) inventory(i);
        for (int i=0;i<StationEntity.CAPACITY;i++) tray(i);
        int foot=y+h-33,info=grid+4*cell+9;
        boolean working=state.phase()==Phase.WORKING,ready=state.phase()==Phase.READY;
        if (working) {
            int remaining=Math.clamp(state.due()-minecraft.level.getGameTime(),0,state.total());
            text((state.detach()?"解除调谐中":"正在调谐")+" · "+((remaining+19)/20)+" 秒",a,info,TEAL);
            right("可离开，稍后回来取件",a+wide,info,FAINT);
            bar("timer",a,info+18,wide,1-remaining/(float)Math.max(1,state.total()),TEAL,null,false);
        } else {
            String help;
            if (ready && (lights==0 || state.detach())) help=state.detach()?"已解除调谐，曲目和个人绑定已保留":"调谐完成，金冠是主控，紫色链环是接收盘";
            else if (ready && lights>0) help="调谐完成，射灯将随频道主控点亮";
            else if (icons.isEmpty() && CloudClient.catalog.spotlights) help="先选有曲目的唱片，再放入跟随盘或射灯";
            else if (icons.isEmpty()) help=CloudClient.catalog.allowBlankTuner?
                "选择有曲目的唱片，再加入空白盘或同曲唱片":"空白调谐已关闭，请选择同一首歌的唱片";
            else if (state.detachable() && icons.size()==1) help="已调谐 · 可加入新唱片或单独解除调谐";
            else if (state.issue()!=null) help=state.issue();
            else if (lights>0) help="射灯跟随频道主控，可右键批量放入";
            else if (state.reorder()) help="同曲重排 · 第一张成为主控，其他唱片跟随";
            else if (!CloudClient.catalog.allowBlankTuner) help="主控负责起停 · 跟随盘与主控同步播放";
            else if (!state.code().isEmpty()) help="沿用已有频道 · 新曲成为主控，接收盘随主控换曲";
            else if (receivers==0) help="第一张成为主控 · 如需多首歌，请先加入空白盘";
            else help="每首歌首张为主控 · 空白盘跟随频道换曲";
            fitted(help,a,info,wide,TEAL);
            String extra=ready?"右键调谐台也可一次取回整批":
                icons.isEmpty()?"已有频道可放一张已调谐唱片，再添加唱片":"点击托盘退回一件 · 右键移至首位 · 关闭面板保留托盘";
            fitted(extra,a,info+14,wide,FAINT);
        }
        if (working || ready) {
            button("finish",a,foot,wide,22,working?Icon.BACK:Icon.DOWNLOAD,
                working?"离开调谐台":"取回全部 "+icons.size()+" 件",TEAL,"",busy()?null:working?this::onClose:()->send("take",0));
        } else {
            int section=(wide-10)/3;
            button("take",a,foot,section,22,Icon.UNDO,"全部退回",SAND,"取回未经处理的物品",
                busy() || icons.isEmpty()?null:()->send("take",0));
            button("detach",a+section+5,foot,section,22,Icon.ERASE,"解除调谐",SAND,
                "只放入同一频道的已调谐物品，解除后可改到其他频道",!state.detachable() || busy()?null:()->confirm=true);
            button("start",a+2*section+10,foot,wide-2*section-10,22,Icon.CHECK,"开始调谐",TEAL,
                state.issue()==null?"15–30 秒后取回整组":state.issue(),busy() || state.issue()!=null?null:()->send("start",0));
        }
    }
    @Override protected void overlay() {
        if (!confirm) return;
        g.nextStratum();
        modal(()->confirm=false);
        box(0,0,width,height,0x990a2020);
        int ww=Math.min(292,w-20),a=x+(w-ww)/2,b=y+(h-108)/2;
        box(a-2,b-2,ww+4,112,INK);
        box(a,b,ww,108,CREAM);
        text("解除 "+icons.size()+" 件物品的调谐？",a+12,b+12,TEXT);
        text("仅移除托盘内物品的频道 "+state.code(),a+12,b+33,TEAL);
        text("保留曲目、绑定和循环。接收盘恢复为空白盘。",a+12,b+50,FAINT);
        button("keep",a+10,b+75,(ww-25)/2,22,null,"保留频道",SAND,"",()->confirm=false);
        button("unlink",a+(ww+5)/2,b+75,(ww-25)/2,22,null,"确认解除",RED,"15–30 秒后取回",
            ()->{if (!doubleClick) {confirm=false;send("detach",0);}});
    }
    @Override public void onClose() {
        if (confirm) confirm=false;
        else super.onClose();
    }
    @Override public void removed() {
        if (minecraft.getConnection()!=null) CloudClient.send(new Wire.Request("closeTuner",session(),0,""));
        super.removed();
    }
}
