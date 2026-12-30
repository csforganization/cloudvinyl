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
    private final List<Ingredient> recent=new ArrayList<>();
    private final Deque<String[]> undo=new ArrayDeque<>(),redo=new ArrayDeque<>();
    private List<Ingredient> results;
    private EditBox filter;
    private WorkshopLayout page;
    private WorkshopLayout.Recipe layout;
    private int start,cursor,cols,rows,cell,gx,gy,px,py,side,drawButton=-1,previous=-1;
    private boolean changes,erasing;
    private long discardUntil,disableUntil;
    private Ingredient brush;
    private String[] original;
    private String saving;
    public RecipeScreen(ShopScreen parent,Track song) {
        this(parent,new Target(song.title(),"recipe",song.id(),new Disc(song,true).stack(),null,
            c->c.recipes.getOrDefault(song.id(),Collections.nCopies(9,""))));
    }
    static RecipeScreen basic(PixelScreen parent,BaseRecipe base) {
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
        var bounds=WorkshopLayout.recipeSize(width,height);
        area(bounds.width(),bounds.height());
        page=WorkshopLayout.fit(x,y,w,h);
        layout=page.recipe();
        cell=layout.cell();gx=layout.gx();gy=layout.gy();
        px=layout.materials();side=layout.side();py=layout.gridY();
        cols=layout.cols();rows=layout.rows();
        if (materials.isEmpty()) {
            for (var item:BuiltInRegistries.ITEM) {
                if (item==Items.AIR) continue;
                var stack=new ItemStack(item);
                String id=BuiltInRegistries.ITEM.getKey(item).toString();
                String name=Component.translatable(item.getDescriptionId()).getString().toLowerCase(Locale.ROOT);
                materials.put(id,new Ingredient(id,name,stack));
            }
        }
        int old=cursor,pad=page.actionHeight()+3;
        String q=filter==null?"":filter.getValue();
        filter=field(px+pad,page.top(),side-pad,page.actionHeight(),"搜索材料名称或 ID",q,160,true);
        filter.setResponder(this::search);
        search(q);
        selectResult(old);
        drawButton=-1;
    }
    @Override public void resize(int width,int height) {
        boolean editing=filter!=null && filter.isFocused();
        int at=editing?filter.getCursorPosition():0;
        boolean selected=editing && !filter.getHighlighted().isEmpty();
        int focused=focusedCell();
        super.resize(width,height);
        if (editing) {
            focus(filter,selected);
            if (!selected) filter.moveCursorTo(at,false);
        } else if (focused>=0) focusButton("row.bench."+focused);
    }
    private void search(String s) {
        String q=s.strip().toLowerCase(Locale.ROOT),path=":"+q;
        // Prefer a full identifier, then a bare exact path or localized name, before partial matches.
        results=q.isEmpty()?List.copyOf(materials.values()):materials.values().stream()
            .filter(i->i.id.contains(q) || i.name.contains(q))
            .sorted(Comparator.comparingInt(i->i.id.equals(q)?0:i.name.equals(q) || i.id.endsWith(path)?1:2)).toList();
        cursor=start=0;
    }
    private void selectResult(int index) {
        cursor=Math.clamp(index,0,Math.max(0,results.size()-1));
        start=cursor/(cols*rows)*(cols*rows);
    }
    private void choose(Ingredient item) {
        brush=item;
        erasing=false;
        recent.remove(item);
        recent.addFirst(item);
        if (recent.size()>9) recent.removeLast();
    }
    private void checkpoint() {
        undo.addLast(grid.clone());
        if (undo.size()>48) undo.removeFirst();
        redo.clear();
        discardUntil=disableUntil=0;
    }
    private void restore(boolean forward) {
        var from=forward?redo:undo;
        if (from.isEmpty() || busy()) return;
        drawButton=-1;
        (forward?undo:redo).addLast(grid.clone());
        System.arraycopy(from.removeLast(),0,grid,0,9);
        discardUntil=disableUntil=0;
    }
    private boolean dirty() {return !Arrays.equals(grid,original);}
    private boolean listed() {return target.basic() || CloudClient.catalog.collection.containsKey(target.id);}
    private List<String> onServer() {return target.pattern.apply(CloudClient.catalog);}
    private boolean conflict() {return !busy() && !onServer().equals(Arrays.asList(original));}
    private boolean empty() {return Arrays.stream(grid).allMatch(String::isEmpty);}
    @Override public void onClose() {
        if (dirty() && (now()>discardUntil || doubleClick) && CloudClient.operator) {
            discardUntil=now()+4000;notice("配方尚未保存，再点一次关闭将放弃修改");return;
        }
        minecraft.gui.setScreen(CloudClient.operator?parent:null);
    }
    private void scroll(int delta) {
        int size=cols*rows;
        selectResult(Math.clamp(start+delta*size,0,Math.max(0,(results.size()-1)/size*size)));
    }
    private void save(boolean disable) {
        if (busy()) return;
        if (!listed()) {notice("歌曲已被移出典藏列表");return;}
        if (conflict()) {notice("配方已被其他管理员更新，请重新载入");return;}
        if (!disable && empty()) {notice("请先放入合成材料");return;}
        if (target.basic() && (disable || !dirty())) {notice("当前配方没有修改");return;}
        if (disable && now()>disableUntil) {disableUntil=now()+4000;notice("再次确认后将删除已保存配方");return;}
        drawButton=-1;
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
    private int focusedCell() {
        if (focusedButton()) for (int i=0;i<9;i++) if (keyboardFocused("row.bench."+i)) return i;
        return -1;
    }
    private void stamp(int slot,boolean erase) {
        if (busy() || !erase && brush==null) return;
        drawButton=-1;
        changes=false;
        put(slot,erase?"":brush.id);
    }
    @Override public boolean keyPressed(KeyEvent event) {
        if (event.hasControlDownWithQuirk()) {
            if (event.key()==GLFW_KEY_F) {focus(filter,true);return true;}
            if (event.key()==GLFW_KEY_S) {save(false);return true;}
            if (!filter.isFocused() && (event.key()==GLFW_KEY_Z || event.key()==GLFW_KEY_Y)) {
                restore(event.key()==GLFW_KEY_Y || event.hasShiftDown());
                return true;
            }
        }
        if (event.key()==GLFW_KEY_PAGE_UP || event.key()==GLFW_KEY_PAGE_DOWN) {
            scroll(event.key()==GLFW_KEY_PAGE_UP?-1:1);
            return true;
        }
        int slot=focusedCell();
        if (slot>=0) {
            if (event.key()==GLFW_KEY_DELETE || event.key()==GLFW_KEY_BACKSPACE) {
                stamp(slot,true);
                return true;
            }
            int next=switch (event.key()) {
                case GLFW_KEY_LEFT->slot%3==0?slot:slot-1;
                case GLFW_KEY_RIGHT->slot%3==2?slot:slot+1;
                case GLFW_KEY_UP->slot<3?slot:slot-3;
                case GLFW_KEY_DOWN->slot>=6?slot:slot+3;
                default->-1;
            };
            if (next>=0) {focusButton("row.bench."+next);return true;}
        }
        if (filter.isFocused()) {
            if (event.isUp() || event.isDown()) {
                selectResult(cursor+(event.isDown()?1:-1));
                return true;
            }
            if (event.isConfirmation()) {
                if (!results.isEmpty()) {choose(results.get(cursor));focusButton("row.bench.4");}
                else notice("没有匹配的物品");
                return true;
            }
        } else if (!focusedButton() && (event.key()==GLFW_KEY_HOME || event.key()==GLFW_KEY_END)) {
            selectResult(event.key()==GLFW_KEY_HOME?0:results.size()-1);
            return true;
        }
        return super.keyPressed(event);
    }
    @Override public boolean mouseScrolled(double a,double b,double dx,double dy) {
        if (a>=px && a<px+side && b>=page.top()+page.actionHeight() && b<page.footer() && dy!=0) {
            int pages=wheelSteps("materials",-dy);
            if (pages!=0) scroll(pages);
            return true;
        }
        return super.mouseScrolled(a,b,dx,dy);
    }
    private int cellAt(MouseButtonEvent e) {
        int a=(int)e.x()-gx,b=(int)e.y()-gy;
        return a>=0 && b>=0 && a<cell*3 && b<cell*3?b/cell*3+a/cell:-1;
    }
    private void paint(int slot) {
        if (slot<0) {previous=-1;return;}
        String id=drawButton==1 || erasing?"":brush.id;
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
        drawButton=-1;
        int slot=cellAt(event);
        if (slot<0 || event.button()>GLFW_MOUSE_BUTTON_MIDDLE) return super.mouseClicked(event,dbl);
        clearFocus();
        clearKeyboardFocus();
        if (busy()) return true;
        if (event.button()==GLFW_MOUSE_BUTTON_MIDDLE) {
            var held=materials.get(grid[slot]);
            if (held!=null) choose(held);
            else notice("请在已有材料的格子上取样");
            return true;
        }
        if (event.button()==0 && brush==null && !erasing) {notice("请先在右侧选择材料");return true;}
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
            if (hover && drawButton<0) g.setTooltipForNextFrame(font,item,mx,my);
        } else if (hover && brush!=null && !erasing && drawButton!=1 && !busy()) {
            g.fakeItem(brush.stack,a+(size-16)/2,b+(size-16)/2);
            box(a+1,b+1,size-3,size-3,0x80fff6e2);
        }
    }
    private void workbench(boolean basic,boolean enabled,boolean defaults) {
        int a=page.left(),span=layout.span();
        String name=target.name+(basic?(defaults?" · 默认":" · 自定义"):"");
        fitted(name,a,page.top()+2,span,TEXT);
        int cy=layout.state()+(layout.toggleHeight()-8)/2;
        if (basic) {
            int toggleWidth=Math.clamp(span*3/5,76,116);
            toggleButton("toggleRecipe",a,layout.state(),toggleWidth,layout.toggleHeight(),enabled?"可合成":"不可合成",enabled,
                "只影响"+target.name+" · 关闭后保留配方。开关立即生效，编辑的材料需另行保存",
                busy() || conflict()?null:()->request("toggleRecipe",target.id,""));
            if (dirty() || conflict()) {
                String change=conflict()?"冲突":span-toggleWidth>=48?"尚未保存":"未存";
                fitted(change,a+toggleWidth+page.gap(),cy,span-toggleWidth-page.gap(),conflict()?RED:WOOD);
            }
        } else {
            String state=!listed()?"已移出典藏列表":conflict()?"其他管理员已修改":dirty()?"有未保存的修改":
                enabled?"已启用有序配方":"当前不可合成";
            fitted(state,a,cy,span,!listed() || conflict()?RED:dirty()?WOOD:enabled?TEAL:FAINT);
        }
        for (int i=0;i<9;i++) {
            int sx=gx+i%3*cell,sy=gy+i/3*cell;
            var material=materials.get(grid[i]);
            icon(material==null?ItemStack.EMPTY:material.stack,sx,sy,cell,false);
            if (material==null && !grid[i].isEmpty()) {
                glyph(Icon.ALERT,sx+cell/2-6,sy+cell/2-6,RED);
                hint(sx,sy,cell,cell,"客户端缺少物品 "+grid[i]);
            }
            if (!busy() && (erasing || brush!=null)) {
                int index=i;
                zone("row.bench."+index,sx,sy,cell,cell,()->stamp(index,erasing));
            }
            if ((erasing || drawButton==1) && over(sx,sy,cell,cell)) outline(sx,sy,cell-1,cell-1,RED);
        }
        int lane=gx+cell*3,mid=gy+cell*3/2,product=layout.product();
        glyph(Icon.RIGHT,lane+page.gap()/2,mid-6,WOOD);
        icon(target.output,lane+12+page.gap(),mid-product/2,product,true);
        int top=layout.brush(),size=page.actionHeight(),eraser=span<122?30:41;
        box(a,top,span-eraser-3,size,erasing?SAND:PAPER);
        int label=a+4;
        if (brush!=null && !erasing) {
            icon(brush.stack,a,top,size,true);
            label=a+size+4;
        }
        String tool=erasing?"擦除模式":brush==null?"选择右侧材料":brush.stack.getHoverName().getString();
        fitted(tool,label,top+size/2-4,a+span-eraser-label-5,erasing?RED:brush==null?FAINT:TEXT);
        button("eraser",a+span-eraser,top,eraser,size,erasing?Icon.CHECK:Icon.ERASE,
            erasing?"取消":"擦除",erasing?TEAL:SAND,"切换擦除模式。再次点击或选择材料即可退出",
            busy()?null:()->{if (!doubleClick) erasing=!erasing;});
        int info=layout.help(),step=layout.lineHeight();
        if (focusedCell()>=0) {
            fitted("方向键移动 · 回车放置",a,info,span,TEAL);
            fitted("Delete 擦除 · Esc 退出",a,info+step,span,FAINT);
        } else {
            fitted(filter.isFocused()?"上下选材 · 回车取样":erasing?"左键拖动擦除":"左键点击或拖动放置",
                a,info,span,filter.isFocused()?TEAL:erasing?RED:FAINT);
            fitted("右键擦除 · 中键取样",a,info+step,span,FAINT);
        }
        if (layout.shortcuts()) fitted("Ctrl+Z 撤销  Ctrl+S 保存",a,info+step*2,span,FAINT);
    }
    private void palette() {
        int height=page.actionHeight(),tile=layout.tile(),size=cols*rows;
        int divider=(page.left()+layout.span()+px)/2;
        box(divider,page.top(),1,page.footer()-page.gap()-page.top(),LINE);
        plain("find",px,page.top(),height,height,Icon.FIND,TEAL,"搜索材料  Ctrl+F\n上下键选择，回车取材",()->focus(filter,true));
        for (int i=0;i<size && i+start<results.size();i++) {
            int index=i+start;
            var item=results.get(index);
            int sx=layout.gridX()+i%cols*tile,sy=py+i/cols*tile;
            icon(item.stack,sx,sy,tile,!erasing && brush==item);
            if (filter.isFocused() && index==cursor) outline(sx,sy,tile-1,tile-1,BRASS);
            zone("item."+i,sx,sy,tile,tile,()->{choose(item);cursor=index;});
        }
        if (results.isEmpty()) {
            int center=py+rows*tile/2;
            center("没有匹配的物品",px+side/2,center-16,FAINT);
            button("clearSearch",px+(side-96)/2,center,96,height,Icon.CLEAR,"清空搜索",SAND,"",()->clearField(filter));
        }
        int b=layout.paging(),prior=page.end()-layout.pageWidth(),more=page.end()-height;
        int last=sampleBar(b);
        String count=results.size()+" 件";
        if (font.width("共 "+count)<=prior-last-page.gap())
            right("共 "+count,prior-page.gap(),b+height/2-4,FAINT);
        button("prior",prior,b,height,height,Icon.LEFT,"",SAND,"上一页  Page Up",start==0?null:()->scroll(-1));
        button("more",more,b,height,height,Icon.RIGHT,"",SAND,"下一页  Page Down",start+size>=results.size()?null:()->scroll(1));
        String position=results.isEmpty()?"0 / 0":(start/size+1)+" / "+((results.size()-1)/size+1);
        center(shorten(position,more-prior-height-2),(prior+height+more)/2,b+height/2-4,FAINT);
        hint(prior+height,b,more-prior-height,height,"第 "+position+" 页，共 "+count+"。滚轮可翻页");
    }
    // Reuse an ingredient without replacing the current search. The draft's
    // original materials remain reachable even before the first brush stroke.
    private int sampleBar(int top) {
        var samples=new ArrayList<>(recent);
        for (var id:grid) {
            if (samples.size()>=layout.samples()) break;
            var item=materials.get(id);
            if (item!=null && !samples.contains(item)) samples.add(item);
        }
        if (samples.isEmpty()) return px;
        int size=layout.tile(),a=px+26,b=top+(page.actionHeight()-size)/2;
        text("取样",px,top+page.actionHeight()/2-4,TEAL);
        hint(px,top,24,page.actionHeight(),"最近选择和配方中的材料。点击取样，保留当前搜索");
        for (int i=0;i<Math.min(layout.samples(),samples.size());i++) {
            var item=samples.get(i);
            icon(item.stack,a,b,size,!erasing && item==brush);
            zone("sample."+i,a,b,size,size,()->{if (!doubleClick) choose(item);});
            a+=size;
        }
        return a+page.gap();
    }
    private void actions(boolean basic,boolean enabled,boolean defaults) {
        int a=page.left(),b=page.footer(),bh=page.actionHeight(),gap=page.gap();
        int bw=(layout.span()-gap)/2,step=bw+gap;
        int available=side-2*gap,clear=available/4,wide=available/3;
        int reset=px+clear+gap,saveX=reset+wide+gap;
        button("undo",a,b,bw,bh,Icon.UNDO,"撤销",SAND,"撤销上一步  Ctrl+Z",undo.isEmpty() || busy()?null:()->restore(false));
        button("redo",a+step,b,layout.span()-step,bh,Icon.REPEAT,"重做",SAND,"重做  Ctrl+Y 或 Ctrl+Shift+Z",redo.isEmpty() || busy()?null:()->restore(true));
        button("empty",px,b,clear,bh,Icon.ERASE,"清空",SAND,"清空九宫格，保留已存配方",empty() || busy()?null:()->{checkpoint();Arrays.fill(grid,"");});
        if (basic) button("defaults",reset,b,wide,bh,Icon.REPEAT,"恢复默认",SAND,
            "填回默认材料，保存后生效，可撤销",defaults || busy() || conflict()?null:()->{
                checkpoint();target.defaults.toArray(grid);notice("已填入默认配方，保存后生效");
            });
        else button("disable",reset,b,wide,bh,null,disableUntil>now()?"确认禁用":"禁用配方",RED,"删除已保存的配方",
            !enabled || busy() || conflict()?null:()->{if (!doubleClick) save(true);});
        if (listed() && conflict())
            button("load",saveX,b,page.end()-saveX,bh,Icon.REPEAT,"重新载入",WOOD,"载入服务器配方，可按 Ctrl+Z 找回之前的修改",()->{
                checkpoint();
                onServer().toArray(grid);
                original=grid.clone();notice("已载入服务器配方");
            });
        else button("save",saveX,b,page.end()-saveX,bh,Icon.CHECK,basic?"保存配方":"保存并启用",TEAL,
            basic && !enabled?"保存后可在上方独立开启合成  Ctrl+S":"保存配方  Ctrl+S",
            busy() || empty() || !listed() || basic && !dirty()?null:()->save(false));
    }
    @Override protected void draw() {
        boolean basic=target.basic();
        boolean enabled=basic?active():CloudClient.catalog.recipes.containsKey(target.id);
        boolean defaults=basic && target.defaults.equals(Arrays.asList(grid));
        workbench(basic,enabled,defaults);
        palette();
        actions(basic,enabled,defaults);
    }
}
