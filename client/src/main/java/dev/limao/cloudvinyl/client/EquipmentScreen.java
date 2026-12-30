package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.BaseRecipe;
import dev.limao.cloudvinyl.Catalog;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.KeyEvent;
import static org.lwjgl.glfw.GLFW.*;

/** Switches apply individually. The radius is a draft until explicitly saved,
 * including across a resize or a visit to either device's recipe editor. */
final class EquipmentScreen extends PixelScreen {
    private final PolicyScreen parent;
    private EditBox radius;
    private WorkshopLayout page;
    private WorkshopLayout.Equipment rows;
    private int saved,rangeX,rangeWidth;
    private long discardUntil;
    private String submitted,draft;

    EquipmentScreen(PolicyScreen parent) {super("设备与音源");this.parent=parent;}
    @Override protected void init() {
        var bounds=WorkshopLayout.equipmentSize(width,height);
        area(bounds.width(),bounds.height());
        page=WorkshopLayout.fit(x,y,w,h);
        rows=page.equipment();
        rangeWidth=rows.numberWidth();
        rangeX=rows.numberX(page.left());
        boolean retain=radius!=null && dirty();
        if (!retain) saved=CloudClient.catalog.spotlightRange;
        // Keep an extra character so pasting 1280 cannot silently save 128.
        radius=field(rangeX,rows.row(3),rangeWidth,rows.height(),"1–128",retain?radius.getValue():""+saved,4);
        radius.setCentered(true);
        radius.setResponder(s->discardUntil=0);
    }
    @Override public void resize(int width,int height) {
        boolean editing=radius!=null && radius.isFocused();
        int cursor=editing?radius.getCursorPosition():0;
        boolean selected=editing && !radius.getHighlighted().isEmpty();
        super.resize(width,height);
        if (editing) {
            focus(radius,selected);
            if (!selected) radius.moveCursorTo(cursor,false);
        }
    }
    @Override public boolean mouseScrolled(double a,double b,double dx,double dy) {
        if (!busy() && radius.isFocused() && a>=rangeX && a<rangeX+rangeWidth
                && b>=rows.row(3) && b<rows.row(3)+rows.height() && dy!=0) {
            int steps=wheelSteps("range",dy);
            if (steps!=0) adjust(steps);
            return true;
        }
        return super.mouseScrolled(a,b,dx,dy);
    }
    private boolean dirty() {return !radius.getValue().strip().equals(""+saved);}
    private boolean conflict() {return !busy() && saved!=CloudClient.catalog.spotlightRange && dirty();}
    private int value() {
        String input=radius.getValue().strip();
        if (input.isEmpty() || input.length()>3 || !input.chars().allMatch(c->c>='0' && c<='9')) return -1;
        int n=Integer.parseInt(input);
        return n>0 && n<=Catalog.MAX_SPOTLIGHT_RANGE?n:-1;
    }
    private void adjust(int delta) {
        int current=value();
        int n=Math.clamp((current<0?saved:current)+delta,1,Catalog.MAX_SPOTLIGHT_RANGE);
        radius.setValue(""+n);
    }
    private void reload() {
        saved=CloudClient.catalog.spotlightRange;
        radius.setValue(""+saved);
        discardUntil=0;
    }
    private void undoRange() {
        if (busy()) return;
        if (dirty()) {
            draft=radius.getValue();
            reload();
            notice("已载入服务器半径，可撤销载入找回草稿");
        } else if (draft!=null) {
            radius.setValue(draft);
            draft=null;
            notice("已找回半径草稿，核对后再保存");
        }
    }
    @Override public void onClose() {
        if (CloudClient.operator && dirty() && (discardUntil<now() || doubleClick)) {
            discardUntil=now()+4000;
            notice("覆盖半径尚未保存，再点返回将放弃修改");
            return;
        }
        minecraft.gui.setScreen(CloudClient.operator?parent:null);
    }
    @Override public void reply(String text) {
        if ("配置已保存".equals(text) && pending.equals("spotlightRange")) {
            draft=null;
            saved=CloudClient.catalog.spotlightRange;
            if (radius.getValue().equals(submitted)) reload();
        }
        submitted=null;
        super.reply(text);
    }
    private void saveRange() {
        if (busy()) return;
        if (conflict()) {notice("其他管理员已修改半径，请先载入新值");return;}
        int n=value();
        if (n<0) {focus(radius,true);notice("请输入 1 至 128 的整数");return;}
        if (n==saved) {reload();notice("覆盖半径没有变化");return;}
        submitted=radius.getValue();
        request("spotlightRange",0,""+n);
    }
    @Override public boolean keyPressed(KeyEvent event) {
        if (event.hasControlDownWithQuirk()) {
            if (event.key()==GLFW_KEY_S) {saveRange();return true;}
            if (event.key()==GLFW_KEY_Z && !radius.isFocused() && !conflict()) {undoRange();return true;}
        }
        if (radius.isFocused()) {
            if (event.isConfirmation()) {saveRange();return true;}
            if (event.isUp() || event.isDown()) {
                adjust((event.isUp()?1:-1)*(event.hasShiftDown()?10:1));
                return true;
            }
        }
        return super.keyPressed(event);
    }
    private int column(int index) {return page.left()+index*(rows.column()+rows.gap());}
    private void toggle(String key,int tab,int r,String title,boolean value,String help) {
        toggleButton(key,column(tab),rows.row(r),rows.column(),rows.height(),title,value,help,busy()?null:()->request(key,0,""));
    }
    private void recipe(BaseRecipe base,int tab) {
        boolean on=base.enabled(CloudClient.catalog);
        button(base.action,column(tab),rows.row(7),rows.column(),rows.height(),Icon.GRID,
            base.label+"配方 · "+(on?"可合成":"已关闭"),on?LIME:SAND,
            "单独修改工作台配方和可合成状态",busy()?null:()->{
                discardUntil=0;
                minecraft.gui.setScreen(RecipeScreen.basic(this,base));
            });
    }
    private void heading(int a,int top,int width,String name) {
        text(name,a+2,top+(rows.heading()-8)/2,TEAL);
        int offset=font.width(name)+8;
        box(a+offset,top+rows.heading()/2,width-offset,1,LINE);
    }
    private void lighting() {
        int a=page.left(),top=rows.row(2),height=rows.height(),cy=top+height/2;
        int light=CloudClient.catalog.spotlightBrightness;
        int down=rangeX-rows.step(),up=rangeX+rangeWidth+2;
        String tip="灯体亮度 0–15，调整后立即生效\n只改变方块照明，光束、镜片和地面光斑不受影响";
        text("灯体亮度",a+4,cy-4,TEXT);
        center(""+light,rangeX+rangeWidth/2,cy-4,TEXT);
        button("lightDown",down,top,height,height,Icon.LEFT,"",SAND,tip,busy() || light<=0?null:
            ()->request("spotlightBrightness",0,""+(light-1)));
        button("lightUp",up,top,height,height,Icon.RIGHT,"",SAND,tip,busy() || light>=15?null:
            ()->request("spotlightBrightness",0,""+(light+1)));
        hint(a,top,down-a,height,tip);
        hint(rangeX,top,rangeWidth,height,tip);
    }
    private void range() {
        int top=rows.row(3),height=rows.height(),a=page.left();
        int n=value(),down=rangeX-rows.step(),up=rangeX+rangeWidth+2;
        String tip="射灯覆盖半径为 1–128 格，保存后生效\n选中数字后，滚轮或上下键微调，Shift + 上下键每次调整 10 格";
        if (dirty()) box(a,top+1,2,height-2,conflict() || n<0?RED:BRASS);
        fitted(down-a<74?"半径（格）":"覆盖半径（格）",a+5,top+(height-8)/2,down-a-7,TEXT);
        zone("rangeLabel",a,top,down-a,height,()->focus(radius,true));
        hint(a,top,down-a,height,tip);
        hint(rangeX,top,rangeWidth,height,tip);
        button("rangeDown",down,top,height,height,Icon.LEFT,"",SAND,tip,n==1 || busy()?null:()->adjust(-1));
        button("rangeUp",up,top,height,height,Icon.RIGHT,"",SAND,tip,
            n==Catalog.MAX_SPOTLIGHT_RANGE || busy()?null:()->adjust(1));
    }
    private void motion(boolean spin) {
        int a=column(1),top=rows.row(3),height=rows.height(),label=48;
        text("默认动作",a+4,top+height/2-4,TEXT);
        for (int i=0;i<2;i++) {
            boolean selected=spin==(i==1);
            int start=a+label+(rows.column()-label+3)*i/2;
            int end=a+label+(rows.column()-label+3)*(i+1)/2-3;
            String help="服务器默认动作，玩家可在本机另行选择";
            String name=end-start<56?(i==0?"摆动":"旋转"):(i==0?"左右摆动":"单向旋转");
            if (selected) {
                box(start,top,end-start,height,TEAL);
                center(name,(start+end)/2,top+height/2-4,WHITE);
                hint(start,top,end-start,height,"当前默认 · "+help);
            } else button("spinDancers",start,top,end-start,height,null,name,SAND,help,
                busy()?null:()->{if (!doubleClick) request("spinDancers",0,"");});
        }
    }
    private void actions() {
        int a=page.left(),b=page.footer(),height=page.actionHeight(),gap=page.gap();
        int save=rows.column()-height-gap,back=page.end()-Math.clamp(rows.column()/2,64,82);
        boolean stale=conflict(),discard=discardUntil>now(),changed=dirty(),invalid=value()<0;
        if (stale) button("load",a,b,rows.column(),height,Icon.REPEAT,"载入服务器半径 "+CloudClient.catalog.spotlightRange,WOOD,
            "先载入其他管理员设置的半径，可按 Ctrl+Z 找回本地草稿",this::undoRange);
        else {
            button("spotlightRange",a,b,save,height,Icon.CHECK,"保存覆盖半径",TEAL,
                "只保存覆盖半径，可按回车或 Ctrl+S",busy() || !changed?null:this::saveRange);
            button("undoRange",a+save+gap,b,height,height,Icon.UNDO,"",SAND,
                changed?"还原服务器半径  Ctrl+Z":"找回本地草稿  Ctrl+Z",
                busy() || !changed && draft==null?null:()->{if (!doubleClick) undoRange();});
        }
        String help=stale?"半径已更新":invalid?"请输入 1–128":changed?"原值 "+saved+" 格":draft!=null?"可找回草稿":"其余即时生效";
        fitted(help,column(1),b+height/2-4,back-column(1)-gap,stale || invalid?RED:changed?WOOD:FAINT);
        button("return",back,b,page.end()-back,height,Icon.BACK,discard?"放弃修改":"返回",
            discard?RED:SAND,"",this::onClose);
    }
    @Override protected void draw() {
        var c=CloudClient.catalog;
        if (!busy() && c.spotlightRange!=saved && (!dirty() || value()==c.spotlightRange)) reload();
        heading(column(0),rows.row(0),rows.column(),"射灯");
        heading(column(1),rows.row(0),rows.column(),"舞池动作");
        toggle("spotlights",0,1,"允许射灯",c.spotlights,"开启射灯调谐和频道演出，关闭时熄灭已放置的灯");
        toggle("dancing",1,1,"跟随节拍",c.dancing,"范围内站在地面的玩家和生物会随音乐起伏。玩家可在本地关闭");
        lighting();
        toggle("playerMotion",1,2,"玩家跟随动作",c.playerMotion,"允许玩家模型随生物摆动或旋转，关闭后玩家只随节拍起伏");
        range();
        motion(c.spinDancers);
        heading(page.left(),rows.row(4),page.span(),"刻录与解印");
        toggle("allowDirectEngraving",0,5,"玩家直链刻录",c.allowDirectEngraving,"允许刻录机绑定并刻录公开音频直链，OP 管理面板始终可用");
        toggle("allowFileEngraving",1,5,"玩家文件刻录",c.allowFileEngraving,"允许刻录机绑定并刻录服务器音频目录中的曲目，OP 管理面板始终可用");
        toggle("allowStandardUnsealer",0,6,"标准版解印",c.allowStandardUnsealer,"允许清除标准版的标记，已绑定唱片仍需本人或 OP");
        fitted("接收盘解印后变回空白盘",column(1)+4,rows.row(6)+(rows.height()-8)/2,rows.column()-8,FAINT);
        recipe(BaseRecipe.SPOTLIGHT,0);
        recipe(BaseRecipe.UNSEALER,1);
        actions();
    }
}
