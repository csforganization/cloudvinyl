package dev.limao.cloudvinyl.client;

import net.minecraft.client.gui.components.EditBox;
import dev.limao.cloudvinyl.BaseRecipe;
import net.minecraft.client.input.KeyEvent;
import java.math.BigDecimal;
import java.util.*;
import static org.lwjgl.glfw.GLFW.*;

public final class PolicyScreen extends PixelScreen {
    private static final int ID_DIGITS=Long.toString(Long.MAX_VALUE).length();
    private static final String[] LABELS={"遗迹宝箱","稀有宝箱","村庄宝箱","苦力怕","图书管理员","交易价格","补货限购"};
    private static final String[] HINTS={"地牢、废弃矿井、要塞与林地府邸","远古城市、堡垒遗迹与特殊试炼奖励","村庄中的战利品宝箱",
        "仅限骷髅击杀苦力怕","大师级图书管理员额外提供的交易","每张唱片需要的绿宝石数量","每次补货后可购买的唱片数量"};
    private final ShopScreen parent;
    private final long initial;
    private final EditBox[] values=new EditBox[7];
    private EditBox song;
    private ManagementLayout.Policy p;
    private int start,otherStart;
    private boolean white;
    private long discardUntil,reveal;
    private String[] original,submitted,draft;
    private double[] serverValues;
    private Set<Long> listing;
    private List<Long> entries=List.of();
    public PolicyScreen(ShopScreen parent) {this(parent,0);}
    public PolicyScreen(ShopScreen parent,long id) {super("服务器管理");this.parent=parent;initial=id;}
    @Override protected void init() {
        area(ManagementLayout.Policy.MAX_WIDTH,ManagementLayout.Policy.MAX_HEIGHT);
        p=new ManagementLayout.Policy(x,y,w,h);
        for (int i=0;i<7;i++) {
            String value=values[i]==null?current(i):values[i].getValue();
            values[i]=field(p.fieldX,p.fieldY(i),p.fieldWidth,p.fieldHeight,LABELS[i],value,i<5?340:12);
            values[i].setResponder(s->discardUntil=0);
        }
        boolean opening=original==null;
        if (opening) {original=fields();serverValues=onServer();}
        // Retain one overflow character so pasting a longer number cannot submit its valid prefix.
        int idHeight=p.idHeight(font.width("0".repeat(ID_DIGITS)));
        song=field(p.right,p.first+(p.button-idHeight)/2,p.idWidth(),idHeight,"歌曲 ID  ·  Ctrl+F",
            song==null?(initial==0?"":""+initial):song.getValue(),ID_DIGITS+1,true);
        if (opening && initial>0) locate(initial,false);
        else scroll(0);
    }
    private String current(int i) {
        var c=CloudClient.catalog;
        // Keep server values editable even below 0.001%, where Double.toString uses exponents.
        if (i>=5) return Integer.toString(i==5?c.emeralds:c.stock);
        var percent=BigDecimal.valueOf(c.chances[i]).stripTrailingZeros();
        return percent.setScale(Math.max(1,percent.scale())).toPlainString();
    }
    private String[] fields() {return Arrays.stream(values).map(v->v.getValue().strip()).toArray(String[]::new);}
    private double[] onServer() {
        var c=CloudClient.catalog;
        return new double[]{c.chances[0],c.chances[1],c.chances[2],c.chances[3],c.chances[4],c.emeralds,c.stock};
    }
    private boolean conflict() {return !pending.equals("chances") && !Arrays.equals(serverValues,onServer());}
    private boolean changed(int i) {return !original[i].equals(values[i].getValue().strip());}
    private boolean dirty() {
        for (int i=0;i<values.length;i++) if (changed(i)) return true;
        return false;
    }
    private boolean valid(int i) {
        String s=values[i].getValue().strip();
        try {
            if (i<5) {
                if (s.isEmpty() || !s.chars().allMatch(ch->ch=='.' || ch>='0' && ch<='9')) return false;
                double v=Double.parseDouble(s);
                return Double.isFinite(v) && v>=0 && v<=100;
            }
            int v=Integer.parseInt(s);
            return v>=1 && v<=64;
        } catch (NumberFormatException e) {return false;}
    }
    @Override public void onClose() {
        if (dirty() && (discardUntil<now() || doubleClick) && CloudClient.operator) {
            discardUntil=now()+4000;notice("有未保存的参数，再点返回将放弃修改");return;
        }
        minecraft.gui.setScreen(CloudClient.operator?parent:null);
    }
    @Override public void reply(String s) {
        if (s.equals("配置已保存")) {
            if (pending.equals("chances")) {
                original=submitted;serverValues=onServer();discardUntil=0;draft=null;
            } else if (reveal>0) locate(reveal,false);
        }
        reveal=0;
        super.reply(s);
    }
    private void rememberEdits() {
        // Restoring a draft after another OP's update must not undo changes to untouched fields.
        draft=fields();
        for (int i=0;i<values.length;i++) if (!changed(i)) draft[i]=null;
    }
    private void reload() {
        if (dirty()) rememberEdits();
        for (int i=0;i<7;i++) values[i].setValue(current(i));
        original=fields();serverValues=onServer();discardUntil=0;
        notice(draft==null?"已载入服务器设置":"已载入服务器设置，可撤销载入找回草稿");
    }
    private void undo() {
        if (busy() || conflict()) return;
        if (dirty()) {
            rememberEdits();
            for (int i=0;i<7;i++) values[i].setValue(original[i]);
            notice("已还原未保存的参数，再点一次找回草稿");
        } else if (draft!=null) {
            for (int i=0;i<7;i++) if (draft[i]!=null) values[i].setValue(draft[i]);
            draft=null;notice("已找回草稿，核对后再保存");
        }
    }
    private void invalidValue(int i) {
        focus(values[i],true);
        notice(LABELS[i]+(i<5?"需在 0 至 100 之间":"需为 1 至 64 的整数"));
    }
    private void adjust(int i,int steps) {
        if (!valid(i)) {invalidValue(i);return;}
        // A decimal step should preserve custom precision, including values below 0.001%.
        var next=new BigDecimal(values[i].getValue().strip()).add(BigDecimal.valueOf(steps,i<5?1:0))
            .max(i<5?BigDecimal.ZERO:BigDecimal.ONE).min(BigDecimal.valueOf(i<5?100:64));
        String value=next.compareTo(new BigDecimal(original[i]))==0?original[i]:next.stripTrailingZeros().toPlainString();
        values[i].setValue(value);
        if (values[i].isFocused()) focus(values[i],true);
    }
    private void save() {
        if (busy()) return;
        if (conflict()) {notice("参数已被其他管理员更新，请重新载入");return;}
        for (int i=0;i<7;i++) if (!valid(i)) {invalidValue(i);return;}
        if (!dirty()) {notice("当前参数没有修改");return;}
        submitted=fields();
        request("chances",0,String.join(",",submitted));
    }
    @Override public boolean keyPressed(KeyEvent event) {
        if (event.hasControlDownWithQuirk()) {
            if (event.key()==GLFW_KEY_S) {save();return true;}
            if (event.key()==GLFW_KEY_F) {focus(song,true);return true;}
            if (event.key()==GLFW_KEY_Z && !(getFocused() instanceof EditBox)) {undo();return true;}
        }
        if (event.key()==GLFW_KEY_PAGE_UP || event.key()==GLFW_KEY_PAGE_DOWN) {
            scroll(event.key()==GLFW_KEY_PAGE_UP?-p.rows:p.rows);return true;
        }
        if (event.key()==GLFW_KEY_UP || event.key()==GLFW_KEY_DOWN) {
            for (int i=0;i<values.length;i++) if (values[i].isFocused()) {
                adjust(i,(event.key()==GLFW_KEY_UP?1:-1)*(event.hasShiftDown()?10:1));
                return true;
            }
        }
        if (event.key()==GLFW_KEY_ENTER || event.key()==GLFW_KEY_KP_ENTER) {
            if (song.isFocused()) {locate(entered(),true);return true;}
            for (int i=0;i<7;i++) if (values[i].isFocused()) {
                if (event.hasShiftDown()) focus(values[Math.max(0,i-1)],true);
                else if (!valid(i)) invalidValue(i);
                else if (i<6) focus(values[i+1],true); else save();
                return true;
            }
        }
        return super.keyPressed(event);
    }
    private long entered() {
        String input=song.getValue();
        if (input.length()>ID_DIGITS) return -1;
        try {return Long.parseLong(input.strip());}
        catch (NumberFormatException e) {return -1;}
    }
    private List<Long> entries() {
        var source=white?CloudClient.catalog.allow:CloudClient.catalog.deny;
        // Server synchronizations replace the catalogue. Copy once, not on every scrolled frame.
        if (listing!=source) {listing=source;entries=List.copyOf(source);}
        return entries;
    }
    private void scroll(int distance) {
        start=Math.clamp(start+distance,0,Math.max(0,entries().size()-p.rows));
    }
    private void showList(boolean allow) {
        if (allow==white) return;
        white=allow;
        int previous=start;
        start=otherStart;
        otherStart=previous;
        scroll(0);
    }
    private void locate(long id,boolean feedback) {
        var c=CloudClient.catalog;
        if (id<=0) {if (feedback) invalidId();return;}
        if (!c.deny.contains(id) && !c.allow.contains(id)) {
            if (feedback) notice("此 ID 不在名单中，可选择加入黑名单或白名单");
            return;
        }
        showList(!c.deny.contains(id));
        int index=entries().indexOf(id);
        if (index<start || index>=start+p.rows) start=index/p.rows*p.rows;
        scroll(0);
        if (feedback) {clearFocus();notice(white?"已定位到白名单":"已定位到黑名单");}
    }
    private void invalidId() {focus(song,true);notice("请输入有效歌曲 ID，最多 19 位正整数");}
    private void toggleList(boolean allow,long revision) {
        long id=entered();
        if (id<=0) {invalidId();return;}
        showList(allow);
        reveal=id;
        request(allow?"allow":"deny",id,revision,"");
    }
    @Override public boolean mouseScrolled(double a,double b,double dx,double dy) {
        if (a>=p.right && a<p.right+p.col && b>=p.tabY && b<p.bottom && dy!=0) {
            int rows=wheelSteps(white?"allow":"deny",-dy*Math.max(1,p.rows/3));
            if (rows!=0) scroll(rows);
            return true;
        }
        return super.mouseScrolled(a,b,dx,dy);
    }
    private void stationSwitch(String key,int a,int b,int width,int height,String label,boolean enabled,String help) {
        Runnable change=busy()?null:()->request(key,0,"");
        if (width>=font.width(label)+30) {
            toggleButton(key,a,b,width,height,label,enabled,help,change);
            return;
        }
        button(key,a,b,width,height,null,label,enabled?LIME:SAND,
            (enabled?"已开启 · ":"已关闭 · ")+help,change==null?null:()->{if (!doubleClick) change.run();});
        box(a+2,b+height-3,width-4,2,enabled?TEAL:FAINT);
    }
    @Override protected int navigationWidth() {return w<380?82:106;}
    @Override protected void navigation() {
        button("equipment",x+88,y+7,navigationWidth()-4,20,Icon.SETTINGS,"设备与音源",TEAL,
            "射灯、解印台、直链与服务器音频",busy()?null:()->minecraft.gui.setScreen(new EquipmentScreen(this)));
        if (!busy() && !hasNotice()) text(w<344?"开关即存":"开关与名单即时保存",x+98+navigationWidth(),y+13,SOFT);
    }
    @Override protected void draw() {
        box(x+w/2,y+33+p.gap,1,p.bottom-y-33-p.gap+p.button,LINE);
        switches();
        parameters();
        permissions();
    }
    private void switches() {
        var c=CloudClient.catalog;
        int half=(p.col-p.gutter)/2,third=(p.col-2*p.gutter)/3,step=third+p.gutter;
        boolean narrow=third<font.width("典藏混响")+30;
        toggleButton("crafting",p.left,p.top,third,p.button,narrow?"配方":"配方全开",BaseRecipe.ALL.stream().allMatch(b->b.enabled(c)),
            "一键开关六项配方。射灯和解印台可在「设备与音源」中单独设置",busy()?null:()->request("crafting",BaseRecipe.ALL.size(),""));
        toggleButton("collectorJukebox",p.left+step,p.top,third,p.button,narrow?"材质":"典藏材质",c.collectorJukebox,
            "在格栅四角显示黄铜铆钉，为投碟槽加上细边，玩家可单独关闭",busy()?null:()->request("collectorJukebox",0,""));
        toggleButton("collectorReverb",p.left+2*step,p.top,p.col-2*step,p.button,narrow?"混响":"典藏混响",c.collectorReverb,
            "允许典藏唱片根据玩家与环境产生混响，玩家可在本机调节或关闭",busy()?null:()->request("collectorReverb",0,""));
        int recipeTop=p.top+p.button+p.gap;
        for (var base:List.of(BaseRecipe.BLANK,BaseRecipe.ENGRAVER,BaseRecipe.BINDER,BaseRecipe.CHANNEL)) {
            int index=-base.id;
            int a=p.left+index*(p.col+p.gutter)/4,b=p.left+(index+1)*(p.col+p.gutter)/4-p.gutter;
            boolean enabled=base.enabled(c);
            String name=font.width(base.label)+4>b-a?base.label.substring(0,2):base.label;
            button(base.action,a,recipeTop,b-a,p.button,null,name,enabled?LIME:SAND,
                base.label+(enabled?" · 已启用":" · 不可合成")+"，点击单独设置开关和配方",
                busy()?null:()->minecraft.gui.setScreen(RecipeScreen.basic(this,base)));
            box(a+2,recipeTop+p.button-3,b-a-4,2,enabled?TEAL:FAINT);
        }
        toggleButton("engraving",p.right,p.top,half,p.button,"玩家刻录",c.engraving,"允许玩家使用刻录机",busy()?null:()->request("engraving",0,""));
        toggleButton("allowOnly",p.right+half+p.gutter,p.top,p.col-half-p.gutter,p.button,"仅白名单",c.allowListOnly,
            "黑名单始终优先，关闭时允许其余歌曲",busy()?null:()->request("allowOnly",0,""));
        stationSwitch("allowStandardBinder",p.right,recipeTop,third,p.button,"标准铭刻",c.allowStandardBinder,
            "允许标准版唱片使用铭刻台绑定玩家或开启循环。典藏版不受影响");
        stationSwitch("allowStandardTuner",p.right+step,recipeTop,third,p.button,"标准调谐",c.allowStandardTuner,
            "允许标准版唱片与典藏版或已开放的空白盘一同编组");
        stationSwitch("allowBlankTuner",p.right+2*step,recipeTop,p.col-2*step,p.button,"空白调谐",c.allowBlankTuner,
            "允许制作接收盘和扩充多曲频道。关闭后只能调谐同曲唱片，现有频道和已开工的任务不受影响");
    }
    private void parameters() {
        int invalid=-1;
        for (int i=0;i<values.length;i++) {
            boolean ok=valid(i);
            if (!ok && invalid<0) invalid=i;
            var input=values[i];
            int ty=input.getY(),rowY=p.row(i),end=p.row(i+1);
            int textW=(p.step>0?p.minusX():p.fieldX)-p.left;
            boolean selected=input.isFocused(),hover=over(p.left,rowY,textW,end-rowY);
            if (i==5 && end-rowY>=19) box(p.left,rowY,p.col,1,LINE);
            if (selected || hover) box(p.left,rowY,p.col,end-rowY,selected?LIME:PAPER);
            if (!ok || changed(i)) box(p.left,rowY+1,2,end-rowY-2,ok?BRASS:RED);
            text(LABELS[i],p.left+5,ty,ok?TEXT:RED);
            zone(p.left,rowY,textW,end-rowY,()->focus(input,true));
            hint(p.left,rowY,textW,end-rowY,HINTS[i]+(i<5?" · 0 至 100%":" · 1 至 64")+"\n上下键微调，按住 Shift 一次调 10 格");
            if (p.step>0) {
                int index=i;
                String delta=i<5?"0.1%":"1";
                button("row."+i+".less",p.minusX(),p.fieldY(i),p.step,p.fieldHeight,null,"−",SAND,
                    "减少 "+delta,ok?()->adjust(index,-1):null);
                button("row."+i+".more",p.plusX(),p.fieldY(i),p.step,p.fieldHeight,null,"+",SAND,
                    "增加 "+delta,ok?()->adjust(index,1):null);
            }
            if (ok) right(i<5?"%":i==5?(p.units<34?"枚":"绿宝石"):"张",p.left+p.col-2,ty,FAINT);
            else glyph(Icon.ALERT,p.left+p.col-15,ty-2,RED);
        }
        boolean modified=dirty(),changedElsewhere=conflict();
        if (invalid>=0) fitted(LABELS[invalid]+(invalid<5?"应为 0 至 100%":"应为 1 至 64 的整数"),p.left+1,p.heading,p.col-2,RED);
        else {
            text("自然生成与交易",p.left+2,p.heading,TEAL);
            String state=changedElsewhere?"有更新":modified?"尚未保存":"已保存";
            right(state,p.left+p.col-2,p.heading,changedElsewhere?RED:modified?WOOD:FAINT);
        }
        if (changedElsewhere) {
            button("load",p.left,p.bottom,p.col,p.button,Icon.REPEAT,"参数已更新 · 重新载入",WOOD,
                "载入服务器最新参数，本地草稿可用撤销按钮找回",busy()?null:this::reload);
            return;
        }
        int undoW=p.col<180?54:72,saveW=p.col-undoW-p.gutter;
        button("save",p.left,p.bottom,saveW,p.button,Icon.CHECK,p.col<180?"保存数值":"保存数值  Ctrl+S",TEAL,
            "仅数值需要保存  Ctrl+S",busy() || !modified?null:this::save);
        button("undo",p.left+saveW+p.gutter,p.bottom,undoW,p.button,Icon.UNDO,!modified && draft!=null?"找回草稿":"还原",SAND,
            modified?"还原本地编辑  Ctrl+Z":"找回上次草稿  Ctrl+Z",busy() || !modified && draft==null?null:this::undo);
    }
    private String accessState(long id) {
        var c=CloudClient.catalog;
        if (id<=0 && !song.getValue().isBlank()) return "ID 无效";
        if (!c.engraving) return "玩家刻录已关";
        if (id<=0) return c.allowListOnly?"仅白名单":"排除黑名单";
        if (c.deny.contains(id)) return "已列入黑名单";
        if (c.allowListOnly && !c.allow.contains(id)) return "不在白名单";
        if (c.accepts(id)) return "允许刻录";
        var track=c.custom.get(id);
        return track==null?"曲目未上架":track.audio().direct()?"直链刻录未开":"文件刻录未开";
    }
    private void permissions() {
        var c=CloudClient.catalog;
        long id=entered(),revision=c.revision;
        boolean invalid=id<=0 && !song.getValue().isBlank();
        text("刻录名单",p.right+2,p.heading,TEAL);
        right(accessState(id),p.right+p.col-2,p.heading,invalid || !c.engraving?RED:id>0 && c.accepts(id)?TEAL:FAINT);
        hint(p.right,p.heading-2,p.col,12,"Ctrl+F 输入歌曲 ID，Enter 定位。黑名单优先，自定义音源还需在「设备与音源」中允许刻录");
        boolean blank=song.getValue().isBlank();
        if (p.locateWidth>0) button("locate",p.right+p.col-p.locateWidth,p.first,p.locateWidth,p.button,Icon.LOCATE,"定位",SAND,
            "按 ID 定位到黑名单或白名单  Enter",()->{if (blank) focus(song,true);else locate(entered(),true);});
        int half=(p.col-p.gutter)/2;
        for (int i=0;i<2;i++) {
            boolean allow=i==1,current=white==allow;
            int a=p.right+(half+p.gutter)*i,width=allow?p.col-half-p.gutter:half;
            var set=allow?c.allow:c.deny;
            String group=allow?"白名单":"黑名单";
            String label=(set.contains(id)?"移出":"加入")+group;
            button(allow?"allow":"deny",a,p.actionY,width,p.actionHeight,null,label,allow?TEAL:RED,
                blank?"先填写歌曲 ID":"按歌曲 ID "+label+"，立即生效",busy() || blank?null:()->{if (!doubleClick) toggleList(allow,revision);});
            box(a,p.tabY,width,p.actionHeight,current?LIME:over(a,p.tabY,width,p.actionHeight)?PAPER:SAND);
            if (current) box(a,p.tabY+p.actionHeight-2,width,2,TEAL);
            center(shorten(group+" "+set.size(),width-4),a+width/2,p.tabY+(p.actionHeight-8)/2,current?TEAL:TEXT);
            zone("list."+i,a,p.tabY,width,p.actionHeight,()->showList(allow));
        }
        scroll(0);
        int total=entries.size();
        boolean bar=total>p.rows && p.col>=172;
        if (total==0) {
            int mid=p.listY+(p.bottom-p.gap-p.listY)/2,cx=p.right+p.col/2;
            String group=white?"白名单":"黑名单";
            String help=white?(c.allowListOnly?"只有白名单歌曲能刻录":"「仅白名单」当前关闭"):"加入后将禁止玩家刻录";
            center(group+"为空",cx,mid-20,TEXT);
            center(help,cx,mid-7,FAINT);
            boolean other=(white?c.deny:c.allow).contains(id);
            button("emptyList",cx-53,mid+6,106,17,other?Icon.LOCATE:Icon.FIND,
                other?"查看所在名单":blank?"输入歌曲 ID":"更换歌曲 ID",PAPER,
                other?"切换到此 ID 所在的名单":"定位输入框  Ctrl+F",()->{if (other) locate(id,true);else focus(song,true);});
        }
        for (int i=0;i<p.rows && start+i<total;i++) {
            long listed=entries.get(start+i);
            listRow(listed,p.listY+i*p.rowHeight,p.col-(bar?13:0),listed==id,revision);
        }
        if (bar) scrollbar(total);
        footer(total);
    }
    private void listRow(long id,int yy,int width,boolean selected,long revision) {
        var c=CloudClient.catalog;
        var track=c.custom.getOrDefault(id,c.collection.getOrDefault(id,c.natural.get(id)));
        int height=p.rowHeight-1,remove=width<145?18:Math.min(22,p.button),room=width-remove-8;
        String number=Long.toString(id);
        if (font.width("#"+number)<=room) number="#"+number;
        int titleW=room-font.width(number)-6;
        boolean showTitle=track!=null && titleW>=20;
        box(p.right,yy,width,height,selected?LIME:over(p.right,yy,width,height)?WHITE:PAPER);
        if (selected) box(p.right,yy,2,height,TEAL);
        int ty=yy+(height-8)/2;
        if (showTitle) text(shorten(track.title(),titleW),p.right+4,ty,TEXT);
        text(shorten(number,room),p.right+4+(showTitle?titleW+6:0),ty,showTitle?FAINT:TEXT);
        zone("id."+id,p.right,yy,width-remove,height,()->song.setValue(Long.toString(id)));
        hint(p.right,yy,width-remove,height,(track==null?"":track.title()+" · "+track.artist()+"\n")+"#"+id+" · 点击填入");
        String action=white?"allow":"deny";
        plain("delete."+id,p.right+width-remove,yy,remove,height,Icon.CLEAR,RED,"移出"+(white?"白名单":"黑名单"),
            busy()?null:()->{if (!doubleClick) request(action,id,revision,"");});
    }
    private void scrollbar(int total) {
        int track=p.rows*p.rowHeight-2,thumb=Math.max(12,track*p.rows/total),travel=track-thumb;
        int sx=p.right+p.col-12,sy=p.listY+Math.round(start*(float)travel/(total-p.rows));
        box(sx+4,p.listY,4,track,SAND);
        box(sx+3,sy,6,thumb,over(sx,p.listY,12,track)?PINE:TEAL);
        zone("bar.scroll",sx,p.listY,12,track,(u,v)->{
            int anchor=v>=sy && v<sy+thumb?v-sy:thumb/2;
            startDrag(u,v,(px,py)->start=Math.round(Math.clamp((py-p.listY-anchor)/(float)travel,0f,1f)*(total-p.rows)),null);
        });
    }
    private void footer(int total) {
        int backX=p.right;
        if (total>p.rows) {
            int pager=Math.min(p.col-60-p.gutter,2*p.button+78);
            plain("prior",p.right,p.bottom,p.button,p.button,Icon.LEFT,TEAL,"上一页  Page Up",start>0?()->scroll(-p.rows):null);
            plain("more",p.right+pager-p.button,p.bottom,p.button,p.button,Icon.RIGHT,TEAL,"下一页  Page Down",start+p.rows<total?()->scroll(p.rows):null);
            String range=(start+1)+"–"+(start+p.rows)+" / "+total;
            int room=pager-2*p.button-4;
            String label=font.width(range)<=room?range:(start+1)+"/"+total;
            center(shorten(label,room),p.right+pager/2,p.bottom+(p.button-8)/2,FAINT);
            hint(p.right+p.button,p.bottom,pager-2*p.button,p.button,range);
            backX+=pager+p.gutter;
        }
        boolean discard=discardUntil>now();
        button("return",backX,p.bottom,p.right+p.col-backX,p.button,Icon.BACK,discard?"放弃修改":"返回",discard?RED:SAND,
            discard?"放弃未保存的概率与交易参数":"返回唱片列表",this::onClose);
    }
}
