package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.BaseRecipe;
import dev.limao.cloudvinyl.Catalog;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.KeyEvent;
import static org.lwjgl.glfw.GLFW.*;

/** Keep the permissions for imported music distinct from the rules for
 * obtaining a machine. Each toggle is an independently validated OP edit. */
final class EquipmentScreen extends PixelScreen {
    private final PolicyScreen parent;
    private EditBox radius;
    private int left,span,row,step;
    private int saved;
    EquipmentScreen(PolicyScreen parent) {super("设备与音源");this.parent=parent;}
    @Override protected void init() {
        area(404,298);
        left=x+13;span=w-26;row=y+41;step=(h-78)/7;
        saved=CloudClient.catalog.spotlightRange;
        radius=field(left+span-142,row+step*2,54,20,"1–128",radius==null?""+saved:radius.getValue(),3);
    }
    @Override public void onClose() {minecraft.gui.setScreen(CloudClient.operator?parent:null);}
    @Override public void reply(String text) {
        if ("配置已保存".equals(text) && pending.equals("spotlightRange")) {
            saved=CloudClient.catalog.spotlightRange;radius.setValue(""+saved);
        }
        super.reply(text);
    }
    private void saveRange() {
        if (busy()) return;
        try {
            int n=Integer.parseInt(radius.getValue().strip());
            if (n<1 || n>Catalog.MAX_SPOTLIGHT_RANGE) throw new NumberFormatException();
            request("spotlightRange",0,""+n);
        } catch (NumberFormatException ex) {focus(radius,true);notice("请输入 1 至 128 的整数");}
    }
    @Override public boolean keyPressed(KeyEvent event) {
        if (radius.isFocused() && (event.key()==GLFW_KEY_ENTER || event.key()==GLFW_KEY_KP_ENTER)) {
            saveRange();return true;
        }
        return super.keyPressed(event);
    }
    private void toggle(String key,int tab,int r,String title,boolean value,String help) {
        int half=(span-5)/2;
        toggleButton(key,left+tab*(half+5),row+step*r,half,21,title,value,help,busy()?null:()->request(key,0,""));
    }
    private void recipe(BaseRecipe base,int tab) {
        int half=(span-5)/2;
        String mode=base.enabled(CloudClient.catalog)?"合成开":"合成关";
        button(base.action,left+tab*(half+5),row+step*6,half,21,Icon.GRID,base.label+"配方 · "+mode,SAND,
            "单独修改工作台配方和可合成状态",busy()?null:()->minecraft.gui.setScreen(RecipeScreen.basic(this,base)));
    }
    @Override protected void draw() {
        var c=CloudClient.catalog;
        box(left,row,span,21,PINE);
        text("频道演出",left+7,row+6,GOLD);
        int light=c.spotlightBrightness;
        int end=left+span;
        right("灯体亮度",end-94,row+6,MINT);
        center(""+light,end-47,row+6,WHITE);
        String tip="只改变射灯本体的方块光照（0–15）\n光束、镜片和地面光斑不受影响";
        button("lightDown",end-84,row+2,21,17,Icon.LEFT,"",TEAL,tip,busy() || light<=0?null:
            ()->request("spotlightBrightness",0,""+(light-1)));
        button("lightUp",end-30,row+2,21,17,Icon.RIGHT,"",TEAL,tip,busy() || light>=15?null:
            ()->request("spotlightBrightness",0,""+(light+1)));
        hint(end-148,row,60,20,tip);
        toggle("spotlights",0,1,"允许射灯",c.spotlights,"开启射灯调谐和频道演出，关闭时熄灭已放置的灯");
        toggle("dancing",1,1,"跟随节拍",c.dancing,"范围内站在地面的玩家和生物会随音乐起伏。玩家可在本地关闭");
        text("覆盖半径 · 1–128 格",left+3,row+step*2+6,TEXT);
        button("spotlightRange",left+span-83,row+step*2,83,20,Icon.CHECK,"保存半径",TEAL,"也可按回车保存",busy()?null:this::saveRange);
        button("spinDancers",left,row+step*3,(span-5)/2,21,Icon.REPEAT,c.spinDancers?"默认 · 单向旋转":"默认 · 左右摆动",SAND,
            "切换舞池默认动作。玩家可在本机选择其他动作",busy()?null:()->request("spinDancers",0,""));
        toggle("playerMotion",1,3,"玩家跟随动作",c.playerMotion,"允许玩家模型随生物摆动或旋转，关闭后玩家只随节拍起伏");
        toggle("allowDirectEngraving",0,4,"玩家直链刻录",c.allowDirectEngraving,"允许刻录机绑定并刻录公开音频直链，OP 管理面板始终可用");
        toggle("allowFileEngraving",1,4,"玩家文件刻录",c.allowFileEngraving,"允许玩家刻录服务器音频目录中的曲目，OP 管理面板始终可用");
        toggle("allowStandardUnsealer",0,5,"标准版解印",c.allowStandardUnsealer,"允许清除标准版的标记，已绑定唱片仍需本人或 OP");
        fitted("接收盘解印后变回空白盘",left+(span+5)/2+3,row+step*5+6,(span-12)/2,FAINT);
        recipe(BaseRecipe.SPOTLIGHT,0);
        recipe(BaseRecipe.UNSEALER,1);
        int foot=y+h-32;
        fitted("开关立即生效，半径需保存",left+2,foot+6,span-88,FAINT);
        button("return",left+span-85,foot,85,21,Icon.BACK,"返回",TEAL,"",this::onClose);
    }
}
