package dev.limao.cloudvinyl.client;

import net.minecraft.client.gui.components.EditBox;
import dev.limao.cloudvinyl.BaseRecipe;
import net.minecraft.client.input.KeyEvent;
import java.util.*;
import java.util.stream.Collectors;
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
    private int col,top,step,line,start,rows,left,right,bottom,by;
    private boolean white,compact;
    private long discardUntil;
    private String original, serverValues, submitted;
    public PolicyScreen(ShopScreen parent) {this(parent,0);}
    public PolicyScreen(ShopScreen parent,long id) {super("服务器管理");this.parent=parent;initial=id;}
    @Override protected void init() {
        area(494,324);
        compact=h<289;
        col=(w-(w<370?27:38))/2;
        top=y+(compact?37:42);bottom=y+h-(compact?29:34);
        left=x+(w<370?9:14);right=x+w-(left-x)-col;
        by=top+(compact?46:60);
        int first=by+(compact?13:17);
        step=(bottom-first-(compact?2:10))/7;
        for (int i=0;i<7;i++) {
            String actual=current(i);
            String value=values[i]==null?actual:values[i].getValue();
            int fw=col<170?48:64;
            int sx=left+col-fw-(col<170?19:28);
            values[i]=field(sx,first+step*i+(step-Math.min(19,step-1))/2,fw,Math.min(19,step-1),LABELS[i],value,i<5?340:12);
        }
        if (original==null) {original=serialized();serverValues=onServer();}
        // Retain one overflow character so pasting a longer number cannot submit its valid prefix.
        song=field(right,by+(compact?13:19),col,compact?17:20,"歌曲 ID",
            song==null?(initial==0?"":""+initial):song.getValue(),ID_DIGITS+1,true);
        line=by+(compact?73:91);
        rows=Math.max(1,(bottom-5-line)/18);
    }
    private String current(int i) {
        var c=CloudClient.catalog;
        // Keep server values editable even below 0.001%, where Double.toString uses exponents.
        return i<5?java.math.BigDecimal.valueOf(c.chances[i]).toPlainString():Integer.toString(i==5?c.emeralds:c.stock);
    }
    private String serialized() { return Arrays.stream(values).map(v->v.getValue().strip()).collect(Collectors.joining(",")); }
    private String onServer() { return java.util.stream.IntStream.range(0,7).mapToObj(this::current).collect(Collectors.joining(",")); }
    private boolean conflict() {return !serverValues.equals(onServer()) && !pending.equals("chances");}
    private boolean dirty() {return !original.equals(serialized());}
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
        if (dirty() && discardUntil<now() && CloudClient.operator) {
            discardUntil=now()+4000;notice("有未保存的参数，再点返回将放弃修改");return;
        }
        minecraft.gui.setScreen(CloudClient.operator?parent:null);
    }
    @Override public void reply(String s) {
        if (s.equals("配置已保存") && pending.equals("chances")) {
            original=submitted;serverValues=onServer();discardUntil=0;
        }
        super.reply(s);
    }
    private void save() {
        if (busy()) return;
        if (conflict()) {notice("参数已被其他管理员更新，请重新载入");return;}
        for (int i=0;i<7;i++) if (!valid(i)) {
            focus(values[i],true);notice(LABELS[i]+(i<5?"需在 0 至 100 之间":"需为 1 至 64 的整数"));return;
        }
        submitted=serialized();
        request("chances",0,submitted);
    }
    @Override public boolean keyPressed(KeyEvent event) {
        if (event.key()==GLFW_KEY_S && event.hasControlDownWithQuirk()) {save();return true;}
        if (event.key()==GLFW_KEY_ENTER || event.key()==GLFW_KEY_KP_ENTER) {
            for (int i=0;i<7;i++) if (values[i].isFocused()) {
                if (i<6) focus(values[i+1],true); else save();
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
    private void toggleList(boolean allow) {
        long id=entered();
        if (id<=0) {focus(song,true);notice("请输入有效歌曲 ID，最多 19 位正整数");return;}
        white=allow;start=0;
        request(allow?"allow":"deny",id,"");
    }
    @Override public boolean mouseScrolled(double a,double b,double dx,double dy) {
        if (a>=right && a<right+col && b>=line && b<bottom) {start-=(int)Math.signum(dy)*2;return true;}
        return super.mouseScrolled(a,b,dx,dy);
    }
    private void stationSwitch(String key,int a,int b,int width,int height,String label,boolean enabled,String help) {
        Runnable change=busy()?null:()->request(key,0,"");
        if (width>=font.width(label)+28) {
            toggleButton(key,a,b,width,height,label,enabled,help,change);
            return;
        }
        button(key,a,b,width,height,null,label,enabled?LIME:SAND,
            (enabled?"已开启 · ":"已关闭 · ")+help,change==null?null:()->{if (!doubleClick) change.run();});
        box(a+2,b+height-3,width-4,2,enabled?TEAL:FAINT);
    }
    @Override protected int navigationWidth() {return 106;}
    @Override protected void navigation() {
        button("equipment",x+88,y+7,102,20,Icon.SETTINGS,"设备与音源",TEAL,
            "射灯、解印台、直链与服务器音频",()->minecraft.gui.setScreen(new EquipmentScreen(this)));
    }
    @Override protected void draw() {
        var c=CloudClient.catalog;
        box(x+w/2-1,top,1,bottom-top+20,LINE);
        int half=(col-3)/2,th=compact?19:22;
        int third=(col-6)/3;
        boolean narrow=third<font.width("典藏混响")+28;
        toggleButton("crafting",left,top,third,th,narrow?"全开":"配方全开",BaseRecipe.ALL.stream().allMatch(b->b.enabled(c)),
            "一键开关六项配方。射灯和解印台可在「设备与音源」中单独设置",busy()?null:()->request("crafting",BaseRecipe.ALL.size(),""));
        toggleButton("collectorJukebox",left+third+3,top,third,th,narrow?"材质":"典藏材质",c.collectorJukebox,
            "在格栅四角显示黄铜铆钉，为投碟槽加上细边，玩家可单独关闭",busy()?null:()->request("collectorJukebox",0,""));
        toggleButton("collectorReverb",left+(third+3)*2,top,col-(third+3)*2,th,narrow?"混响":"典藏混响",c.collectorReverb,
            "允许典藏唱片根据玩家与环境产生混响，玩家可在本机调节或关闭",busy()?null:()->request("collectorReverb",0,""));
        int recipeTop=top+th+(compact?3:5);
        for (var base:List.of(BaseRecipe.BLANK,BaseRecipe.ENGRAVER,BaseRecipe.BINDER,BaseRecipe.CHANNEL)) {
            int index=-base.id;
            int a=left+index*(col+3)/4,b=left+(index+1)*(col+3)/4-3;
            boolean enabled=base.enabled(c);
            String name=font.width(base.label)+8>b-a?base.label.substring(0,2):base.label;
            button(base.action,a,recipeTop,b-a,th,null,name,enabled?LIME:SAND,
                base.label+(enabled?" · 已启用":" · 不可合成")+"，点击单独设置开关和配方",
                busy()?null:()->minecraft.gui.setScreen(RecipeScreen.basic(this,base)));
            box(a+2,recipeTop+th-3,b-a-4,2,enabled?TEAL:FAINT);
        }
        toggleButton("engraving",right,top,half,th,"玩家刻录",c.engraving,"允许玩家使用刻录机",busy()?null:()->request("engraving",0,""));
        toggleButton("allowOnly",right+half+3,top,half,th,"仅白名单",c.allowListOnly,
            "黑名单始终优先，关闭时允许其余歌曲",busy()?null:()->request("allowOnly",0,""));
        stationSwitch("allowStandardBinder",right,recipeTop,third,th,"标准铭刻",c.allowStandardBinder,
            "允许标准版唱片使用铭刻台绑定玩家或开启循环。典藏版不受影响");
        stationSwitch("allowStandardTuner",right+third+3,recipeTop,third,th,"标准调谐",c.allowStandardTuner,
            "允许标准版唱片与典藏版或已开放的空白盘一同编组");
        stationSwitch("allowBlankTuner",right+(third+3)*2,recipeTop,col-(third+3)*2,th,"空白调谐",c.allowBlankTuner,
            "允许制作接收盘和扩充多曲频道。关闭后只能调谐同曲唱片，现有频道和已开工的任务不受影响");
        int invalid=-1;
        for (int i=0;i<7;i++) {
            boolean ok=valid(i);
            if (!ok && invalid<0) invalid=i;
            int ty=values[i].getY();
            if (i==5 && step>19) box(left,ty-(step-8)/2,col,1,LINE);
            text(LABELS[i],left+3,ty,ok?TEXT:RED);
            hint(left,ty-4,values[i].getX()-left-6,16,HINTS[i]+(i<5?" · 0 至 100%":" · 1 至 64"));
            if (ok) right(i<5?"%":i==5?(col<170?"枚":"绿宝石"):"张",left+col-2,ty,FAINT);
            else glyph(Icon.ALERT,left+col-14,ty-2,RED);
        }
        if (invalid<0) {
            text("自然生成与交易",left+2,by,TEAL);
            if (col>=180) right(dirty()?"尚未保存":"当前参数",left+col-3,by,dirty()?WOOD:FAINT);
        } else fitted(LABELS[invalid]+(invalid<5?"应为 0 至 100%":"应为 1 至 64 的整数"),left+1,by,col-2,RED);
        text("刻录权限",right+2,by,TEAL);
        right(c.allowListOnly?"仅允许名单":"排除黑名单",right+col-2,by,FAINT);
        int actionY=by+(compact?33:43),tabY=by+(compact?54:69);
        for (int i=0;i<2;i++) {
            boolean allow=i==1,current=white==allow;
            int a=right+(half+3)*i;
            var set=allow?c.allow:c.deny;
            String label=(set.contains(entered())?"移出":"加入")+(allow?"白名单":"黑名单");
            button(allow?"allow":"deny",a,actionY,half,compact?17:20,null,label,allow?TEAL:RED,
                "以歌曲 ID 设置名单，立即生效",busy()?null:()->{if (!doubleClick) toggleList(allow);});
            String tab=(allow?"白名单 ":"黑名单 ")+set.size();
            int height=compact?16:19;
            box(a,tabY,half,height,current?LIME:over(a,tabY,half,height)?PAPER:SAND);
            if (current) box(a,tabY+height-2,half,2,TEAL);
            center(shorten(tab,half-3),a+half/2,tabY+height/2-5,current?TEAL:TEXT);
            zone("list."+i,a,tabY,half,height,()->{white=allow;start=0;});
        }
        var list=white?c.allow:c.deny;
        start=Math.clamp(start,0,Math.max(0,list.size()-rows));
        if (list.isEmpty()) {
            center("名单为空",right+col/2,line+(bottom-line)/2-(compact?5:12),FAINT);
            if (!compact) center("在上方填写歌曲 ID 添加",right+col/2,line+(bottom-line)/2+4,FAINT);
        }
        int i=0, skipped=0;
        for (long id:list) {
            if (skipped++<start) continue;
            if (i>=rows) break;
            int yy=line+i++*18;
            var songData=c.custom.getOrDefault(id,c.collection.getOrDefault(id,c.natural.get(id)));
            String name=songData!=null && songData.custom()?songData.title()+"  #"+id:
                "#"+id+(songData==null?"":"  "+songData.title());
            box(right,yy,col,17,over(right,yy,col,17)?LIME:PAPER);
            fitted(name,right+4,yy+5,col-23,TEXT);
            zone("id."+id,right,yy,col-19,17,()->song.setValue(""+id));
            plain("delete."+id,right+col-18,yy,18,17,Icon.CLEAR,RED,"移出名单",busy()?null:()->{
                if (!doubleClick) request(white?"allow":"deny",id,"");
            });
        }
        int bh=compact?19:22;
        if (conflict()) button("load",left,bottom,col,bh,Icon.REPEAT,"参数已更新 · 重新载入",WOOD,"用服务器的新参数替换本地编辑",busy()?null:()->{
            for (int j=0;j<7;j++) values[j].setValue(current(j));
            original=serialized();serverValues=onServer();discardUntil=0;notice("已载入服务器设置");
        });
        else button("save",left,bottom,col,bh,Icon.CHECK,"保存概率和交易参数",TEAL,"仅数值需要保存  Ctrl+S",busy()?null:this::save);
        plain("prior",right,bottom,20,bh,Icon.LEFT,TEAL,"上一页",start>0?()->start-=rows:null);
        button("return",right+22,bottom,col-44,bh,Icon.BACK,discardUntil>now()?"放弃修改":"返回",discardUntil>now()?RED:SAND,"",this::onClose);
        plain("more",right+col-20,bottom,20,bh,Icon.RIGHT,TEAL,"下一页",start+rows<list.size()?()->start+=rows:null);
    }
}
