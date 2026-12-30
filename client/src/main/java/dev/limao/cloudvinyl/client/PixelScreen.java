package dev.limao.cloudvinyl.client;

import com.mojang.blaze3d.platform.cursor.CursorTypes;
import dev.limao.cloudvinyl.CloudVinyl;
import dev.limao.cloudvinyl.Wire;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvents;
import java.util.*;
import java.util.function.*;
import static org.lwjgl.glfw.GLFW.*;

/** Shared pixel controls. Coordinates are scaled GUI pixels, including hit targets and tooltips. */
abstract class PixelScreen extends Screen {
    static final int INK=0xff15262a, WOOD=0xff875636, BRASS=0xffca9051, CREAM=0xfff4e8cd,
        PAPER=0xfffff6e2, SAND=0xffe8d8b8, LINE=0xffd2bf9c, TEXT=0xff302f2b, FAINT=0xff72634f,
        PINE=0xff204744, DEEP=0xff132f30, MINT=0xff92e5c3, GOLD=0xffffcf6a, WHITE=0xfffff9e9,
        TEAL=0xff246d60, RED=0xffa14138, CORAL=0xffffae8c, LIME=0xffd0ead1, SOFT=0xffb7cec0;
    protected enum Icon {
        HOT, NEW, RISE, LISTS, STAR, LEAF, SETTINGS, AUDIO,
        FIND, CLEAR, PREV, NEXT, PLAY, PAUSE, STOP, REPEAT,
        MUTE, BACK, LEFT, RIGHT, PLUS, CHECK, LOCK, COPY,
        GRID, SHIELD, UNDO, ERASE, DISC, ALERT, DOWNLOAD, FILTER,
        LIKE, LIKED, CLOCK, DELETE, LOCATE, QUEUE, ENQUEUE, MORE
    }
    private static final Identifier SYMBOLS=CloudVinyl.id("textures/gui/controls.png");
    private static final Identifier LOGO=CloudVinyl.id("textures/gui/logo.png");
    protected int x,y,w,h,mx,my;
    protected GuiGraphicsExtractor g;
    protected String status = "", pending = "";
    protected boolean doubleClick;
    protected float scrub = -1;
    private long until, timeout, hoverSince, pressTime;
    private int pressX,pressY;
    private String hoverId="", keyboard="";
    private String wheelTarget="";
    private double wheelRemainder;
    private boolean modalOpen,hovering;
    private final Map<String,IntConsumer> sliders=new HashMap<>();
    private BiConsumer<Integer,Integer> drag;
    private Runnable release;
    private final List<Hit> hits = new ArrayList<>();
    private record Hit(String key,int x,int y,int w,int h,BiConsumer<Integer,Integer> click) {
        boolean contains(int px,int py) { return px>=x && py>=y && px<x+w && py<y+h; }
    }
    protected PixelScreen(String title) { super(Component.literal(title)); }
    protected static long now() { return System.nanoTime()/1_000_000L; }
    protected void area(int limitW,int limitH) {
        w=Math.min(limitW,width-8); h=Math.min(limitH,height-8);
        x=(width-w)/2; y=(height-h)/2;
        resetDrag();
        hits.clear(); sliders.clear(); keyboard="";hoverId="";wheelTarget="";
    }
    public void notice(String s) { status=s; until=now()+6000; }
    public void reply(String s) { pending=""; notice(s); }
    protected boolean hasNotice() { return !status.isEmpty() && until>now(); }
    protected boolean busy() { return !pending.isEmpty(); }
    protected void request(String action,long id,String value) { request(action,id,CloudClient.catalog.revision,value); }
    protected void request(String action,long id,long revision,String value) {
        if (busy()) return;
        pending=action;
        timeout=now()+22000;
        CloudClient.send(new Wire.Request(action,id,revision,value));
    }
    @Override public void tick() {
        super.tick();
        if (busy() && now()>timeout) reply("未收到服务器回复，请检查后重试");
    }
    @Override public boolean isPauseScreen() { return false; }
    protected abstract void draw();
    protected int navigationWidth() {return 0;}
    protected void navigation() {if (w>=350) text("CLOUDVINYL",x+85,y+13,MINT);}
    protected void overlay() {}
    protected void modal(Runnable dismiss) {
        modalOpen=true;
        hits.clear();sliders.clear();
        hits.add(new Hit("",0,0,width,height,(a,b)->dismiss.run()));
    }
    @Override public final void extractRenderState(GuiGraphicsExtractor graphics,int mouseX,int mouseY,float delta) {
        g=graphics; mx=mouseX; my=mouseY;
        hits.clear();sliders.clear();
        modalOpen=hovering=false;
        box(x+2,y+4,w,h,0x71080e15);
        box(x,y,w,h,INK);
        bevel(x+1,y+1,w-2,h-2,WOOD,0xffd29457,0xff4e3430);
        box(x+3,y+3,w-6,h-6,INK);
        box(x+4,y+4,w-8,h-8,CREAM);
        box(x+4,y+4,w-8,26,DEEP);
        box(x+4,y+30,w-8,2,BRASS);
        image(LOGO,x+10,y+6,21,21);
        text("云胶唱片",x+36,y+13,WHITE);
        header(x+w-34);
        plain("close",x+w-29,y+7,20,20,Icon.CLEAR,WHITE,"关闭  Esc",this::onClose);
        draw();
        super.extractRenderState(graphics,mouseX,mouseY,delta);
        overlay();
        if (!hovering) hoverId="";
        if (!keyboard.isEmpty()) {
            var focus=hits.stream().filter(t->keyboard.equals(t.key)).findFirst().orElse(null);
            if (focus==null) keyboard="";
            else outline(focus.x-1,focus.y-1,focus.w+2,focus.h+2,0xff52b893);
        }
    }
    protected void header(int end) {
        if (busy() || hasNotice()) {
            String message=busy()?"正在等待服务器…":status;
            int col=busy()?MINT:message.startsWith("已") || message.contains("成功")?MINT:GOLD;
            box(x+81,y+9,1,16,0xff3b6560);
            int fixed=navigationWidth();
            if (fixed>0) navigation();
            fitted(message,x+90+fixed,y+13,end-x-92-fixed,col);
        } else {
            navigation();
            right(title.getString(),end,y+13,GOLD);
        }
    }
    protected void box(int a,int b,int ww,int hh,int color) { if (ww>0 && hh>0) g.fill(a,b,a+ww,b+hh,color); }
    protected void outline(int a,int b,int ww,int hh,int color) {
        box(a,b,ww,1,color);box(a,b+hh-1,ww,1,color);box(a,b,1,hh,color);box(a+ww-1,b,1,hh,color);
    }
    protected void bevel(int a,int b,int ww,int hh,int color,int light,int shade) {
        box(a,b,ww,hh,shade);box(a,b,ww-1,hh-1,light);box(a+1,b+1,ww-2,hh-2,color);
    }
    protected void text(String s,int a,int b,int c) { g.text(font,s,a,b,c,false); }
    protected void right(String s,int a,int b,int c) { text(s,a-font.width(s),b,c); }
    protected void center(String s,int a,int b,int c) { text(s,a-font.width(s)/2,b,c); }
    protected String shorten(String s,int width) {
        if (width<6) return "";
        return font.width(s)<=width?s:font.plainSubstrByWidth(s,Math.max(0,width-font.width("…")))+"…";
    }
    protected void fitted(String value,int a,int b,int ww,int c) {
        String line=shorten(value,ww);text(line,a,b,c);
        if (!line.equals(value)) hint(a,b-2,ww,13,value);
    }
    protected void hint(int a,int b,int ww,int hh,String full) {
        if (drag!=null || !over(a,b,ww,hh) || full.isBlank()) return;
        hovering=true;
        String id=a+"/"+b+"/"+full;
        if (!id.equals(hoverId)) {hoverId=id; hoverSince=now();}
        if (now()-hoverSince>=350) tooltip(full);
    }
    protected void tooltip(String full) {
        g.setTooltipForNextFrame(font.split(Component.literal(full),Math.min(240,width-40)),mx,my);
    }
    protected void image(Identifier id,int a,int b,int ww,int hh) {
        g.blit(RenderPipelines.GUI_TEXTURED,id,a,b,0f,0f,ww,hh,ww,hh);
    }
    protected void glyph(Icon icon,int a,int b,int color) {
        int i=icon.ordinal();
        g.blit(RenderPipelines.GUI_TEXTURED,SYMBOLS,a,b,(i%8)*12f,(i/8)*12f,12,12,96,60,color);
    }
    protected boolean over(int a,int b,int ww,int hh) { return mx>=a && my>=b && mx<a+ww && my<b+hh; }
    protected void zone(String key,int a,int b,int ww,int hh,BiConsumer<Integer,Integer> click) {
        if (ww<=0 || hh<=0) return;
        hits.add(new Hit(key,a,b,ww,hh,click));
        if (over(a,b,ww,hh)) g.requestCursor(CursorTypes.POINTING_HAND);
    }
    protected void zone(String key,int a,int b,int ww,int hh,Runnable click) {
        zone(key,a,b,ww,hh,(u,v)->click.run());
    }
    protected void zone(int a,int b,int ww,int hh,Runnable click) { zone("",a,b,ww,hh,click); }
    protected boolean containsControl(String key,double a,double b) {
        for (var hit:hits) if (key.equals(hit.key) && hit.contains((int)a,(int)b)) return true;
        return false;
    }
    // A touchpad gesture can arrive as many tiny events. Never carry its
    // unfinished step into another control or a reversal of direction.
    protected int wheelSteps(String key,double amount) {
        if (!key.equals(wheelTarget) || wheelRemainder*amount<0) wheelRemainder=0;
        wheelTarget=key;
        wheelRemainder+=Math.clamp(amount,-64,64);
        int steps=(int)wheelRemainder;
        wheelRemainder-=steps;
        return steps;
    }
    protected void plain(String key,int a,int b,int ww,int hh,Icon icon,int color,String tip,Runnable click) {
        boolean hover=over(a,b,ww,hh);
        if (hover && click!=null) box(a,b,ww,hh,color==WHITE || color==MINT || color==GOLD?0x2fffffff:0x20246d60);
        glyph(icon,a+(ww-12)/2,b+(hh-12)/2,click!=null?color:0x70747d71);
        if (click!=null) zone(key,a,b,ww,hh,click);
        hint(a,b,ww,hh,tip);
    }
    protected void button(int a,int b,int ww,int hh,String label,int tint,Runnable action) {
        button(label,a,b,ww,hh,null,label,tint,"",action);
    }
    protected void button(String key,int a,int b,int ww,int hh,Icon icon,String label,int tint,String tip,Runnable action) {
        boolean hover=over(a,b,ww,hh), enabled=action!=null;
        int down=enabled && now()-pressTime<110 && pressX>=a && pressX<a+ww && pressY>=b && pressY<b+hh ? 1 : 0;
        boolean light=tint==SAND || tint==CREAM || tint==GOLD || tint==PAPER || tint==LIME;
        int edge=tint==GOLD?0xff955b25:light?0xffbda57e:INK;
        int color=enabled ? (light?TEXT:WHITE) : 0xff776f60;
        int bg=enabled?tint:0xffded5c0;
        box(a,b+down,ww,hh-down,enabled?edge:LINE);
        box(a+1,b+1+down,ww-2,hh-3-down,bg);
        box(a+1,b+1+down,ww-2,1,light?0x70ffffff:0x37ffffff);
        if (hover && enabled) box(a+1,b+2+down,ww-2,hh-4-down,light?0x55ffffff:0x23ffffff);
        boolean with=icon!=null && (label.isEmpty() || font.width(label)+20<=ww);
        int extra=with?(label.isEmpty()?12:16):0;
        String content=shorten(label,ww-extra-4);
        int ax=a+(ww-extra-font.width(content))/2, cy=b+hh/2+down;
        if (with) glyph(icon,ax,cy-6,color);
        if (!content.isEmpty()) text(content,ax+extra,cy-4,color);
        if (enabled) zone(key,a,b,ww,hh,action);
        else if (hover) g.requestCursor(CursorTypes.NOT_ALLOWED);
        hint(a,b,ww,hh,tip.isEmpty() && !content.equals(label)?label:tip);
    }

    protected void bar(String key,int a,int b,int ww,float value,int fill,Consumer<Float> change,boolean continuous) {
        bar(key,a,b,ww,14,value,fill,change,continuous);
    }
    protected void bar(String key,int a,int b,int ww,int targetHeight,float value,int fill,Consumer<Float> change,boolean continuous) {
        if (ww<6) return;
        boolean dragging=scrub>=0 && !continuous;
        int top=b-targetHeight/2;
        boolean hover=over(a,top,ww,targetHeight);
        int point=Math.round(Math.clamp(dragging?scrub:value,0f,1f)*(ww-5));
        box(a,b-2,ww,4,fill==TEAL?LINE:0xff496862);
        box(a,b-2,point+2,4,fill);
        if (change==null) return;
        int thumb=targetHeight>=18?7:5;
        box(a+point-1,b-thumb,7,thumb*2,fill==TEAL?PAPER:INK);
        box(a+point,b-thumb+1,5,thumb*2-2,hover || dragging?(fill==TEAL?PINE:WHITE):fill);
        zone(key,a,top,ww,targetHeight,(u,v)->{
            // Grab the thumb where it was pressed. A click without movement must
            // preserve the exact value, even on a short track with many steps.
            boolean grabbed=continuous && u>=a+point && u<a+point+5;
            startDrag(u,v,(px,py)->{
                if (!continuous) {
                    scrub=Math.clamp((px-a)/(float)(ww-1),0f,1f);
                    return;
                }
                float fraction=grabbed?value+(px-u)/(float)(ww-5):(px-a-2)/(float)(ww-5);
                change.accept(Math.clamp(fraction,0f,1f));
            },continuous?null:()->change.accept(scrub));
        });
        if (hover) g.requestCursor(CursorTypes.RESIZE_EW);
    }
    /** Opt-in so Tab never activates a seek or changes a slider to its midpoint. */
    protected void keyboardSlider(String key,IntConsumer step) {sliders.put(key,step);}
    protected void startDrag(int u,int v,BiConsumer<Integer,Integer> move,Runnable finish) {
        drag=move;release=finish;drag.accept(u,v);
    }
    private void resetDrag() { drag=null; release=null; scrub=-1; }
    protected EditBox field(int a,int b,int ww,int hh,String hint,String value,int max) {
        return field(a,b,ww,hh,hint,value,max,false);
    }
    protected EditBox field(int a,int b,int ww,int hh,String hint,String value,int max,boolean clearable) {
        int py=b+(hh-8)/2;
        int pad=clearable?Math.clamp(hh-2,16,22):0;
        var input=new EditBox(font,a+5,py,ww-10-pad,10,Component.literal(hint)) {
            @Override public boolean isMouseOver(double px,double py) {
                return active && visible && px>=a && px<a+ww-(getValue().isEmpty()?0:pad) && py>=b && py<b+hh;
            }
            @Override public void extractWidgetRenderState(GuiGraphicsExtractor graphics,int mouseX,int mouseY,float delta) {
                int color=isFocused() && active?TEAL:isMouseOver(mouseX,mouseY)?BRASS:LINE;
                box(a,b,ww,hh,color);
                box(a+1,b+1,ww-2,hh-2,!active?SAND:isFocused()?0xfffffdf3:PAPER);
                box(a+1,b+1,ww-2,1,0x16000000);
                if (getValue().isBlank() && !isFocused()) text(shorten(getMessage().getString(),ww-10),a+5,py,FAINT);
                super.extractWidgetRenderState(graphics,mouseX,mouseY,delta);
                if (active && clearable && !getValue().isEmpty())
                    plain("clear",a+ww-pad-1,b+1,pad,hh-2,Icon.CLEAR,FAINT,"清空输入",()->clearField(this));
            }
        };
        input.setBordered(false);
        input.setTextShadow(false);
        input.setTextColor(TEXT);
        input.setMaxLength(max);
        input.setValue(value);
        return addRenderableWidget(input);
    }
    protected void focus(EditBox input,boolean selectAll) {
        keyboard="";
        setFocused(input);
        if (selectAll) {input.moveCursorToEnd(false); input.setHighlightPos(0);}
    }
    protected void toggleButton(String key,int a,int b,int ww,int hh,String label,boolean on,String hint,Runnable action) {
        boolean hover=over(a,b,ww,hh),enabled=action!=null;
        int pad=ww<55?2:Math.clamp((ww-64)/16,4,9);
        int size=hh>=24 && ww>=118?12:10;
        int sx=a+ww-pad-(size*2-1), sy=b+(hh-size)/2;
        box(a,b,ww,hh,!enabled?0xffe5dcc7:hover?LIME:PAPER);
        box(sx,sy,size*2-1,size,enabled?(on?TEAL:0xff948972):0xffb6ac94);
        box(sx+(on?size:1),sy+1,size-2,size-2,on && enabled?MINT:WHITE);
        String content=shorten(label,sx-a-pad-3);
        text(content,a+pad,b+(hh-8)/2,enabled?TEXT:FAINT);
        if (action!=null) zone(key,a,b,ww,hh,()->{if (!doubleClick) action.run();});
        else if (hover) g.requestCursor(CursorTypes.NOT_ALLOWED);
        hint(a,b,ww,hh,(label.equals(content)?"":label+"\n")+(on?"已开启 · ":"已关闭 · ")+hint);
    }
    protected void clearField(EditBox input) {input.setValue("");focus(input,false);}
    @Override public boolean mouseReleased(MouseButtonEvent event) {
        if (drag!=null && event.button()==0) {
            drag.accept((int)event.x(),(int)event.y());
            if (release!=null) release.run();
            resetDrag();
            return true;
        }
        return super.mouseReleased(event);
    }
    @Override public boolean mouseDragged(MouseButtonEvent event,double dx,double dy) {
        if (drag!=null && event.button()==0) {drag.accept((int)event.x(),(int)event.y());return true;}
        return super.mouseDragged(event,dx,dy);
    }
    private void click(Hit target,int u,int v,boolean dbl) {
        clearFocus();
        pressX=u;pressY=v;pressTime=now();
        doubleClick=dbl;
        minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK,1f));
        try {target.click.accept(u,v);}
        finally {doubleClick=false;}
    }
    @Override public boolean mouseClicked(MouseButtonEvent event,boolean dbl) {
        resetDrag();keyboard="";hoverId="";wheelTarget="";
        if (event.button()==0) {
            for (var hit:hits.reversed()) if (hit.contains((int)event.x(),(int)event.y())) {
                click(hit,(int)event.x(),(int)event.y(),dbl);
                return true;
            }
        }
        if (super.mouseClicked(event,dbl)) return true;
        clearFocus();return false;
    }
    protected boolean focusedButton() {return !keyboard.isEmpty();}
    protected boolean keyboardFocused(String key) {return keyboard.equals(key);}
    protected void clearKeyboardFocus() {keyboard="";}
    protected void focusButton(String key) {clearFocus();keyboard=key;}
    protected boolean tabStop(String key) {
        return !key.isEmpty() && (!key.startsWith("bar.") || sliders.containsKey(key))
            && !key.startsWith("item.") && !key.startsWith("row.");
    }
    @Override public boolean keyPressed(KeyEvent e) {
        if (e.isEscape() && (getFocused() instanceof EditBox || focusedButton())) {
            clearFocus(); keyboard=""; return true;
        }
        if (e.key()==GLFW_KEY_TAB) {
            var targets=new ArrayList<Object>();
            if (!modalOpen) for (var child:children())
                if (child instanceof EditBox input && input.active && input.isVisible()) targets.add(input);
            for (var hit:hits) if (tabStop(hit.key)) targets.add(hit.key);
            if (!targets.isEmpty()) {
                int pos=targets.indexOf(focusedButton()?keyboard:getFocused());
                if (pos<0 && e.hasShiftDown()) pos=0;
                var next=targets.get(Math.floorMod(pos+(e.hasShiftDown()?-1:1),targets.size()));
                clearFocus();
                if (next instanceof EditBox field) focus(field,true); else focusButton(next.toString());
                return true;
            }
        }
        var slider=sliders.get(keyboard);
        if (slider!=null) {
            int direction=switch (e.key()) {
                case GLFW_KEY_LEFT,GLFW_KEY_DOWN->-1;
                case GLFW_KEY_RIGHT,GLFW_KEY_UP->1;
                default->0;
            };
            if (direction!=0) {slider.accept(direction);return true;}
            if (e.key()==GLFW_KEY_SPACE || e.isConfirmation()) return true;
        }
        if (focusedButton() && (e.key()==GLFW_KEY_SPACE || e.isConfirmation())) {
            for (var hit:hits) if (keyboard.equals(hit.key)) {
                click(hit,hit.x+hit.w/2,hit.y+hit.h/2,false);
                return true;
            }
        }
        return super.keyPressed(e);
    }
    @Override public void removed() { resetDrag(); Preferences.save(); }
}
