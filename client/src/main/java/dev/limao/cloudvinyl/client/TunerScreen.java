package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.*;
import net.minecraft.client.input.KeyEvent;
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
    private WorkshopLayout page;
    private WorkshopLayout.Tuner layout;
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
        var bounds=WorkshopLayout.tunerSize(width,height);
        area(bounds.width(),bounds.height());
        page=WorkshopLayout.fit(x,y,w,h);
        layout=page.tuner();
        cell=layout.cell();
        left=layout.left();
        right=layout.right();
        grid=layout.grid();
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
    private boolean batch(int slot) {
        var stack=minecraft.player.getInventory().getItem(slot);
        if ((stack.getItem()!=CloudVinyl.BLANK && stack.getItem()!=CloudVinyl.SPOTLIGHT_ITEM) || refusal(stack)!=null)
            return false;
        send("stack",slot);
        return true;
    }
    @Override public boolean keyPressed(KeyEvent event) {
        if (confirm && event.isEscape()) {
            confirm=false;
            clearKeyboardFocus();
            return true;
        }
        if (!confirm && minecraft.player!=null && editable() && !busy() && event.hasShiftDown() && event.isConfirmation()) {
            for (int slot=0;slot<36;slot++) if (keyboardFocused("load."+slot) && batch(slot)) return true;
            for (int i=1;i<icons.size();i++) if (keyboardFocused("tray."+i) && state.slots().get(i).track()!=null) {
                send("first",i);
                return true;
            }
        }
        return super.keyPressed(event);
    }
    @Override public boolean mouseClicked(MouseButtonEvent event,boolean dbl) {
        boolean secondary=event.button()==1;
        if (minecraft.player!=null && !confirm && editable() && !dbl && !busy()
                && (secondary || event.button()==0 && event.hasShiftDown())) {
            int row=((int)event.y()-grid)/cell;
            int u=(int)event.x();
            if (event.y()>=grid && row<4) {
                if (u>=left && u<left+9*cell) {
                    if (batch(inventorySlot(row*9+(u-left)/cell))) return true;
                } else if (secondary && u>=right && u<right+8*cell) {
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
        int side=cell-(cell>=22?1:0);
        bevel(a,b,side,side,hover?LIME:tint,hover?TEAL:0xffbca886,0xfffffae9);
        if (!item.isEmpty()) {
            int ix=a+(side-16)/2,iy=b+(side-16)/2;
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
                String hint=reason!=null?"\n"+reason:!active?"":(blank || lamp) && stack.getCount()>1?"\n左键放一件 · 右键或 Shift + 左键批量放入":"\n左键放入一件";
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
    private int legend(String text,int end,int cy,int color) {
        int start=end-font.width(text);
        text(text,start,cy-4,WHITE);
        box(start-10,cy-3,6,6,color);
        return start-10-page.gap()-2;
    }
    private void heading() {
        int a=page.left(),b=page.top(),end=page.end()-8,cy=b+layout.heading()/2;
        box(a,b,page.span(),layout.heading(),PINE);
        glyph(Icon.GRID,a+7,cy-6,MINT);
        if (state.detach()) {
            String amount="解除调谐  × "+icons.size();
            right(amount,end,cy-4,WHITE);
            end-=font.width(amount)+10;
        } else {
            boolean shortNames=page.span()<360 && lights>0;
            if (lights>0) end=legend((shortNames?"灯 ":"射灯 ")+lights,end,cy,0xffbadbef);
            end=legend((shortNames?"收 ":"接收 ")+receivers,end,cy,0xffe3d6f1);
            end=legend((shortNames?"随 ":"跟随 ")+followers,end,cy,LIME);
            end=legend((shortNames?"主 ":"主控 ")+masters,end,cy,0xffffe4a3);
            if (!confirm) hint(end,b,page.end()-end,layout.heading(),
                "金色为主控，绿色为同曲跟随，紫色为接收盘，蓝色为射灯");
        }
        String channel=state.code().isEmpty()?state.detach()?"已解除调谐":"新建频道":"频道 "+state.code();
        fitted(channel,a+25,cy-4,end-a-27,GOLD);
    }
    private String guidanceText(boolean ready) {
        if (ready) {
            if (state.detach()) return "已解除调谐，曲目和个人绑定已保留";
            if (lights>0) return "调谐完成，射灯将随频道主控点亮";
            return "调谐完成，金冠是主控，紫色链环是接收盘";
        }
        if (icons.isEmpty()) {
            if (CloudClient.catalog.spotlights) return "先选有曲目的唱片，再放入跟随盘或射灯";
            return CloudClient.catalog.allowBlankTuner?"选择有曲目的唱片，再加入空白盘或同曲唱片":"空白调谐已关闭，请选择同一首歌的唱片";
        }
        if (state.detachable() && icons.size()==1) return "已调谐 · 可加入新唱片或单独解除调谐";
        if (state.issue()!=null) return state.issue();
        if (lights>0) return "射灯跟随频道主控，可右键批量放入";
        if (state.reorder()) return "同曲重排 · 第一张成为主控，其他唱片跟随";
        if (!CloudClient.catalog.allowBlankTuner) return "主控负责起停 · 跟随盘与主控同步播放";
        if (!state.code().isEmpty()) return "沿用已有频道 · 新曲成为主控，接收盘随主控换曲";
        if (receivers==0) return "第一张成为主控 · 如需多首歌，请先加入空白盘";
        return "每首歌首张为主控 · 空白盘跟随频道换曲";
    }
    private void drawGuidance(boolean working,boolean ready) {
        int a=page.left(),wide=page.span(),top=layout.info(),height=layout.infoHeight(),mid=top+height/2;
        int spacing=14;
        int first=mid-spacing/2-4,second=first+spacing;
        boolean warning=editable() && !icons.isEmpty() && state.issue()!=null && !state.detachable();
        int tint=warning?WOOD:TEAL;
        box(a,top,wide,height,PAPER);
        box(a,top,2,height,tint);
        glyph(working?Icon.CLOCK:warning?Icon.ALERT:ready || state.issue()==null?Icon.CHECK:Icon.DISC,a+8,mid-6,tint);
        if (working) {
            int remaining=Math.clamp(state.due()-minecraft.level.getGameTime(),0,state.total());
            text((state.detach()?"解除调谐中":"正在调谐")+" · "+((remaining+19)/20)+" 秒",a+26,first,TEAL);
            right("可离开，稍后回来取件",page.end()-8,first,FAINT);
            bar("timer",a+26,second+4,wide-34,1-remaining/(float)Math.max(1,state.total()),TEAL,null,false);
        } else {
            fitted(guidanceText(ready),a+26,first,wide-34,tint);
            String extra=ready?"右键调谐台也可一次取回整批":
                icons.isEmpty()?"已有频道可先放入一张已调谐唱片，再添加唱片":
                state.detachable()?"解除调谐只移除频道，保留曲目和个人绑定":
                cell<20?"左键退回 · 右键移到首位 · 关闭后保留托盘":
                "右键将有曲目的唱片移到首位 · 关闭后保留托盘";
            fitted(extra,a+26,second,wide-34,FAINT);
        }
    }
    @Override protected void draw() {
        if (minecraft.player==null || minecraft.level==null) return;
        displayed=state.revision();
        boolean working=state.phase()==Phase.WORKING,ready=state.phase()==Phase.READY;
        heading();
        int cap=layout.caption();
        text("我的背包",left,cap,TEAL);
        if (editable()) {
            boolean bulk=CloudClient.catalog.allowBlankTuner || CloudClient.catalog.spotlights;
            String tip=!bulk?"点击放入":cell>=20?"左键单件 · 右键或 Shift 批量":"左键单件 · 右键批量";
            right(tip,left+9*cell,cap,FAINT);
        }
        text(ready?"已完成":working?"正在加工":"托盘预览",right,cap,TEAL);
        String count=icons.size()+" / "+StationEntity.CAPACITY;
        int countStart=right+8*cell-font.width(count);
        if (editable() && !icons.isEmpty() && cell>=20)
            fitted("左键退回",right+48,cap,countStart-right-52,FAINT);
        text(count,countStart,cap,icons.size()==StationEntity.CAPACITY?WOOD:FAINT);
        box((left+9*cell+right)/2,cap-1,1,grid+4*cell-cap+1,LINE);
        for (int i=0;i<36;i++) inventory(i);
        for (int i=0;i<StationEntity.CAPACITY;i++) tray(i);
        drawGuidance(working,ready);

        int a=page.left(),wide=page.span(),foot=page.footer(),height=page.actionHeight(),gap=page.gap();
        if (working || ready) {
            button("finish",a,foot,wide,height,working?Icon.BACK:Icon.DOWNLOAD,
                working?"离开调谐台":"取回全部 "+icons.size()+" 件",TEAL,"",busy()?null:working?this::onClose:()->send("take",0));
        } else {
            int section=(9*cell-gap)/2;
            button("take",left,foot,section,height,Icon.UNDO,"全部退回",SAND,"取回未经处理的物品",
                busy() || icons.isEmpty()?null:()->send("take",0));
            button("detach",left+section+gap,foot,9*cell-section-gap,height,Icon.ERASE,"解除调谐",SAND,
                "只放入同一频道的已调谐物品，解除后可改到其他频道",!state.detachable() || busy()?null:()->{
                    if (!doubleClick) {confirm=true;focusButton("keep");}
                });
            button("start",right,foot,8*cell,height,Icon.CHECK,"开始调谐",TEAL,
                state.issue()==null?"15–30 秒后取回整组":state.issue(),busy() || state.issue()!=null?null:()->send("start",0));
        }
    }
    @Override protected void overlay() {
        if (!confirm) return;
        g.nextStratum();
        modal(()->confirm=false);
        box(0,0,width,height,0x990a2020);
        int ww=Math.min(296,w-26),hh=112,a=x+(w-ww)/2,b=y+(h-hh)/2;
        int pad=12,gap=page.gap(),size=(ww-2*pad-gap)/2,foot=b+hh-pad-page.actionHeight();
        box(a-2,b-2,ww+4,hh+4,INK);
        box(a,b,ww,hh,CREAM);
        zone(a,b,ww,hh,()->{});
        glyph(Icon.ALERT,a+pad,b+pad,RED);
        text("解除 "+icons.size()+" 件物品的调谐？",a+pad+18,b+pad+2,TEXT);
        fitted("仅移除托盘内物品的频道 "+state.code(),a+pad,b+hh/3,ww-2*pad,TEAL);
        fitted("保留曲目、绑定和循环。接收盘恢复为空白盘。",a+pad,b+hh/3+18,ww-2*pad,FAINT);
        button("keep",a+pad,foot,size,page.actionHeight(),null,"保留频道",SAND,"",()->confirm=false);
        button("unlink",a+pad+size+gap,foot,size,page.actionHeight(),null,"确认解除",RED,"15–30 秒后取回",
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
