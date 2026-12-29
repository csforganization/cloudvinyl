package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.Catalog;
import dev.limao.cloudvinyl.CloudVinyl;
import dev.limao.cloudvinyl.Disc;
import dev.limao.cloudvinyl.BaseRecipe;
import dev.limao.cloudvinyl.music.Track;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import java.util.*;
import java.util.function.Function;
import static org.lwjgl.glfw.GLFW.*;

public final class RecipeScreen extends PixelScreen {
    private record Target(String name, String action, long id, ItemStack output,
                          List<String> defaults, Function<Catalog,List<String>> pattern) {
        boolean basic() { return defaults!=null; }
    }
    private final PixelScreen parent;
    private final Target target;
    private final String[] grid;
    private record Ingredient(String id,String name,ItemStack stack) {}
    private final Map<String,Ingredient> materials=new LinkedHashMap<>();
    private final Deque<String[]> undo=new ArrayDeque<>();
    private List<Ingredient> results;
    private EditBox filter;
    private int start,cols,rows,cell,gx,gy,px,py,side,drawButton=-1,previous=-1;
    private boolean compact,changes;
    private long discardUntil,disableUntil;
    private Ingredient brush;
    private String[] original;
    private String saving;
    public RecipeScreen(ShopScreen parent,Track song) {
        this(parent,new Target(song.title(),"recipe",song.id(),new Disc(song,true).stack(),null,
            c->c.recipes.getOrDefault(song.id(),Collections.nCopies(9,""))));
    }
    static RecipeScreen basic(PolicyScreen parent,BaseRecipe base) {
        return new RecipeScreen(parent,new Target(base.label,base.action,base.id,
            new ItemStack(base.item()),base.defaults,base::pattern));
    }
    private boolean active() {return BaseRecipe.of(target.id).enabled(CloudClient.catalog);}
    private RecipeScreen(PixelScreen parent,Target target) {
        super(target.basic()?"基础配方编辑":"典藏配方编辑");
        this.parent=parent;this.target=target;
        grid=onServer().toArray(String[]::new);
        original=grid.clone();
    }
    @Override protected void init() {
        area(508,311);
        compact=h<283;
        cell=compact?22:31;
        gx=x+(w<370?10:16);gy=y+(compact?69:78);
        px=gx+3*cell+(w<370?45:58);
        side=x+w-(gx-x)-px;
        py=y+(compact?63:70);
        cols=Math.max(1,side/20);
        rows=Math.max(1,(y+h-(compact?57:68)-py)/20);
        if (materials.isEmpty()) {
            for (var item:BuiltInRegistries.ITEM) {
                if (item==Items.AIR) continue;
                var stack=new ItemStack(item);
                String id=BuiltInRegistries.ITEM.getKey(item).toString();
                String name=Component.translatable(item.getDescriptionId()).getString().toLowerCase(Locale.ROOT);
                materials.put(id,new Ingredient(id,name,stack));
            }
        }
        int old=start;
        String q=filter==null?"":filter.getValue();
        filter=field(px,y+(compact?37:42),side,compact?19:21,"搜索物品名或 ID",q,160,true);
        filter.setResponder(this::search);
        search(q);start=old/(cols*rows)*(cols*rows);scroll(0);
        drawButton=-1;
    }
    private void search(String s) {
        String q=s.strip().toLowerCase(Locale.ROOT);
        // Enter should choose the diamond itself before e.g. diamond ore or a diamond block.
        results=q.isEmpty()?List.copyOf(materials.values()):materials.values().stream()
            .filter(i->i.id.contains(q) || i.name.contains(q))
            .sorted(Comparator.comparingInt(i->i.id.equals(q) || i.name.equals(q)?0:1)).toList();
        start=0;
    }
    private void checkpoint() {
        undo.addLast(grid.clone());
        if (undo.size()>48) undo.removeFirst();
        discardUntil=disableUntil=0;
    }
    private void undo() {
        if (undo.isEmpty() || busy()) return;
        System.arraycopy(undo.removeLast(),0,grid,0,9);
    }
    private boolean dirty() {return !Arrays.equals(grid,original);}
    private boolean listed() {return target.basic() || CloudClient.catalog.collection.containsKey(target.id);}
    private List<String> onServer() {return target.pattern.apply(CloudClient.catalog);}
    private boolean conflict() {return !busy() && !onServer().equals(Arrays.asList(original));}
    private boolean empty() {return Arrays.stream(grid).allMatch(String::isEmpty);}
    @Override public void onClose() {
        if (dirty() && now()>discardUntil && CloudClient.operator) {
            discardUntil=now()+4000;notice("配方尚未保存，再点一次关闭将放弃修改");return;
        }
        minecraft.gui.setScreen(CloudClient.operator?parent:null);
    }
    private void scroll(int delta) {
        int page=cols*rows;
        start=Math.clamp(start+delta*page,0,Math.max(0,(results.size()-1)/page*page));
    }
    private void save(boolean disable) {
        if (busy()) return;
        if (!listed()) {notice("歌曲已被移出典藏列表");return;}
        if (conflict()) {notice("配方已被其他管理员更新，请重新载入");return;}
        if (!disable && empty()) {notice("请先放入合成材料");return;}
        if (target.basic() && (disable || !dirty())) {notice("当前配方没有修改");return;}
        if (disable && now()>disableUntil) {disableUntil=now()+4000;notice("再次确认后将删除已保存配方");return;}
        saving=disable?"":String.join(",",grid);
        request(target.action,target.id,saving);
    }
    @Override public void reply(String message) {
        if (message.equals("配置已保存") && saving!=null) {
            if (saving.isEmpty()) {
                checkpoint();Arrays.fill(grid,"");
            }
            original=grid.clone();
            if (target.basic()) message=active()?"配置已保存 · 配方已生效":"配置已保存 · 基础配方仍关闭";
            else message=saving.isEmpty()?"配置已保存 · 已禁用配方":"配置已保存 · 已启用配方";
            disableUntil=discardUntil=0;
        }
        saving=null;
        super.reply(message);
    }
    @Override public boolean keyPressed(KeyEvent event) {
        if (event.hasControlDownWithQuirk()) {
            if (event.key()==GLFW_KEY_F) {focus(filter,true);return true;}
            if (event.key()==GLFW_KEY_S) {save(false);return true;}
            if (event.key()==GLFW_KEY_Z && !filter.isFocused()) {undo();return true;}
        }
        if (filter.isFocused() && (event.key()==GLFW_KEY_ENTER || event.key()==GLFW_KEY_KP_ENTER)) {
            if (!results.isEmpty()) {brush=results.getFirst();clearFocus();}
            else notice("没有匹配的物品");
            return true;
        }
        return super.keyPressed(event);
    }
    @Override public boolean mouseScrolled(double a,double b,double dx,double dy) {
        if (a>=px && a<px+side && b>=py-4 && b<y+h-35) {scroll(-(int)Math.signum(dy));return true;}
        return super.mouseScrolled(a,b,dx,dy);
    }
    private int cellAt(MouseButtonEvent e) {
        int a=(int)e.x()-gx,b=(int)e.y()-gy;
        return a>=0 && b>=0 && a<cell*3 && b<cell*3?b/cell*3+a/cell:-1;
    }
    private void paint(int slot) {
        if (slot<0) {previous=-1;return;}
        String id=drawButton==1?"":brush.id;
        if (previous>=0 && (previous/3==slot/3 || previous%3==slot%3 || Math.abs(previous%3-slot%3)==Math.abs(previous/3-slot/3))) {
            if (Math.max(Math.abs(previous%3-slot%3),Math.abs(previous/3-slot/3))==2) put((previous+slot)/2,id);
        }
        put(slot,id);
        previous=slot;
    }
    private void put(int index,String id) {
        if (grid[index].equals(id)) return;
        if (!changes) {checkpoint();changes=true;}
        grid[index]=id;
    }
    @Override public boolean mouseClicked(MouseButtonEvent event,boolean dbl) {
        int slot=cellAt(event);
        if (slot<0 || event.button()>GLFW_MOUSE_BUTTON_MIDDLE) return super.mouseClicked(event,dbl);
        clearFocus();
        if (busy()) return true;
        if (event.button()==GLFW_MOUSE_BUTTON_MIDDLE) {
            var held=materials.get(grid[slot]);
            if (held!=null) brush=held;
            else notice("请在已有材料的格子上取样");
            return true;
        }
        if (event.button()==0 && brush==null) {notice("请先在右侧选择材料");return true;}
        drawButton=event.button();changes=false;previous=-1;
        paint(slot);return true;
    }
    @Override public boolean mouseDragged(MouseButtonEvent event,double dx,double dy) {
        if (drawButton==event.button()) {paint(cellAt(event));return true;}
        return super.mouseDragged(event,dx,dy);
    }
    @Override public boolean mouseReleased(MouseButtonEvent event) {
        if (drawButton==event.button()) {paint(cellAt(event));drawButton=-1;return true;}
        return super.mouseReleased(event);
    }
    private void icon(ItemStack item,int a,int b,int size,boolean lit) {
        boolean hover=over(a,b,size,size);
        box(a,b,size-1,size-1,lit?TEAL:hover?BRASS:LINE);
        box(a+1,b+1,size-3,size-3,lit?LIME:hover?WHITE:PAPER);
        if (!item.isEmpty()) {
            g.fakeItem(item,a+(size-16)/2,b+(size-16)/2);
            if (hover) g.setTooltipForNextFrame(font,item,mx,my);
        } else if (hover && brush!=null) {
            g.fakeItem(brush.stack,a+(size-16)/2,b+(size-16)/2);
            box(a+1,b+1,size-3,size-3,0x80fff6e2);
        }
    }
    @Override protected void draw() {
        int span=px-gx-11;
        boolean basic=target.basic();
        boolean enabled=basic?active():CloudClient.catalog.recipes.containsKey(target.id);
        boolean defaults=basic && target.defaults.equals(Arrays.asList(grid));
        String name=target.name+(basic?(defaults?" · 默认":" · 自定义"):"");
        fitted(name,gx,y+(compact?40:45),span,TEXT);
        String state=!listed()?"已移出典藏列表":conflict()?"其他管理员已修改":dirty()?"有未保存的修改":
            enabled?"已启用有序配方":basic?"基础配方已关闭":"当前不可合成";
        if (basic) {
            int toggleWidth=Math.min(span,87);
            toggleButton("toggleRecipe",gx,gy-19,toggleWidth,16,enabled?"可合成":"不可合成",enabled,
                "只影响"+target.name+" · 关闭后保留配方。开关立即生效，编辑的材料需另行保存",
                busy() || conflict()?null:()->{if (!doubleClick) request("toggleRecipe",target.id,"");});
            if (span>toggleWidth+14 && (dirty() || conflict()))
                fitted(conflict()?"冲突":"未存",gx+toggleWidth+3,gy-15,span-toggleWidth-3,conflict()?RED:WOOD);
        } else fitted(state,gx,gy-15,span,!listed() || conflict()?RED:dirty()?WOOD:enabled?TEAL:FAINT);
        for (int i=0;i<9;i++) {
            int a=gx+i%3*cell,b=gy+i/3*cell;
            var material=materials.get(grid[i]);
            icon(material==null?ItemStack.EMPTY:material.stack,a,b,cell,false);
            if (material==null && !grid[i].isEmpty()) {
                glyph(Icon.ALERT,a+cell/2-6,b+cell/2-6,RED);
                hint(a,b,cell,cell,"客户端缺少物品 "+grid[i]);
            }
        }
        int lane=gx+cell*3;
        glyph(Icon.RIGHT,lane,gy+cell*3/2-6,WOOD);
        icon(target.output,lane+13,gy+cell*3/2-11,22,true);
        int y2=gy+3*cell+(compact?3:9);
        if (brush!=null) {
            icon(brush.stack,gx,y2,20,true);
            fitted(brush.stack.getHoverName().getString(),gx+24,y2+6,span-24,TEXT);
        } else text("在右侧选择材料",gx,y2+5,FAINT);
        text("左键涂抹，右键擦除",gx,y2+(compact?21:27),FAINT);
        text("中键取样",gx,y2+(compact?35:41),FAINT);
        if (!compact) fitted("Ctrl+Z 撤销  Ctrl+S 保存",gx,y2+56,span,FAINT);
        box(px-7,y+40,1,h-80,LINE);
        for (int i=0;i<cols*rows && i+start<results.size();i++) {
            var item=results.get(i+start);
            int sx=px+(i%cols)*20,sy=py+(i/cols)*20;
            icon(item.stack,sx,sy,20,brush==item);
            zone("item."+i,sx,sy,19,19,()->brush=item);
        }
        if (results.isEmpty()) center("没有匹配的物品",px+side/2,py+rows*10-4,FAINT);
        int py2=y+h-(compact?52:61),page=cols*rows;
        plain("prior",px,py2,19,17,Icon.LEFT,TEAL,"上一页",start==0?null:()->scroll(-1));
        plain("more",px+side-19,py2,19,17,Icon.RIGHT,TEAL,"下一页",start+page>=results.size()?null:()->scroll(1));
        if (!results.isEmpty()) center((start/page+1)+" / "+((results.size()-1)/page+1)+"  ·  "+results.size()+" 件",px+side/2,py2+4,FAINT);
        int by=y+h-(compact?29:33),bh=compact?19:21;
        int bw=(x+w-(gx-x)-gx-12)/4;
        button("undo",gx,by,bw,bh,Icon.UNDO,"撤销",SAND,"撤销上一步  Ctrl+Z",undo.isEmpty() || busy()?null:this::undo);
        button("empty",gx+bw+4,by,bw,bh,Icon.ERASE,"清空",SAND,"清空九宫格，保留已存配方",empty() || busy()?null:()->{checkpoint();Arrays.fill(grid,"");});
        if (basic) button("defaults",gx+2*(bw+4),by,bw,bh,Icon.REPEAT,"恢复默认",SAND,
            "填回默认材料，保存后生效，可撤销",defaults || busy() || conflict()?null:()->{
                checkpoint();target.defaults.toArray(grid);notice("已填入默认配方，保存后生效");
            });
        else button("disable",gx+2*(bw+4),by,bw,bh,null,disableUntil>now()?"确认禁用":"禁用配方",RED,"删除已保存的配方",!enabled || busy() || conflict()?null:()->save(true));
        if (listed() && conflict())
            button("load",gx+3*(bw+4),by,bw,bh,Icon.REPEAT,"重新载入",WOOD,"载入服务器配方，可按 Ctrl+Z 找回之前的修改",()->{
                checkpoint();
                var current=onServer();
                for (int j=0;j<9;j++) grid[j]=current.get(j);
                original=grid.clone();notice("已载入服务器配方");
            });
        else button("save",gx+3*(bw+4),by,bw,bh,Icon.CHECK,basic?"保存配方":"保存并启用",TEAL,
            basic && !enabled?"保存后可在上方独立开启合成  Ctrl+S":"保存配方  Ctrl+S",
            busy() || empty() || !listed() || basic && !dirty()?null:()->save(false));
    }
}
