package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.client.AcousticSettings.Parameter;
import dev.limao.cloudvinyl.client.AcousticSettings.Quality;
import dev.limao.cloudvinyl.client.AcousticSettings.Section;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import java.util.ArrayDeque;
import static org.lwjgl.glfw.GLFW.*;

/** Local tuning is available even when the server disables collector effects. */
final class AcousticSettingsScreen extends PlaybackPage {
    private static final Section[] SECTIONS=Section.values();
    private static final Quality[] PRESETS=Quality.values();
    private Section section=Section.BASIC;
    private final ArrayDeque<AcousticSettings> undo=new ArrayDeque<>(),redo=new ArrayDeque<>();
    private AcousticLayout grid;
    private boolean draggingBar;
    private long resetUntil;
    AcousticSettingsScreen(SettingsScreen parent) {super(Tab.ACOUSTICS,parent);}
    @Override protected void init() {
        super.init();
        draggingBar=false;
        resetUntil=0;
        status="";
        grid=new AcousticLayout(layout,x,w);
    }
    private void choose(AcousticSettings next) {
        var previous=Preferences.data.acoustics;
        if (previous==next) return;
        if (!draggingBar) {
            if (undo.size()>=32) undo.removeLast();
            undo.push(previous);
        }
        redo.clear();
        Preferences.data.acoustics=next;
        status="";
        resetUntil=0;
    }
    private void restore(boolean forward) {
        var source=forward?redo:undo;
        if (source.isEmpty()) return;
        (forward?undo:redo).push(Preferences.data.acoustics);
        Preferences.data.acoustics=source.pop();
        status="";
        resetUntil=0;
    }
    @Override protected boolean tabStop(String key) {
        // Arrow buttons and the reset value duplicate the slider's keyboard actions.
        return !key.endsWith(".less") && !key.endsWith(".more") && !key.endsWith(".default") && super.tabStop(key);
    }
    @Override public boolean keyPressed(KeyEvent e) {
        if (e.hasControlDownWithQuirk() && (e.key()==GLFW_KEY_Z || e.key()==GLFW_KEY_Y)) {
            if (!draggingBar) restore(e.hasShiftDown() || e.key()==GLFW_KEY_Y);
            return true;
        }
        if (!draggingBar && (e.key()==GLFW_KEY_HOME || e.key()==GLFW_KEY_END || e.key()==GLFW_KEY_BACKSPACE)) {
            for (var p:section.rows) if (keyboardFocused("bar."+p.key)) {
                set(p,e.key()==GLFW_KEY_HOME?p.min:e.key()==GLFW_KEY_END?p.max:AcousticSettings.AUTO.get(p));
                return true;
            }
        }
        return super.keyPressed(e);
    }
    @Override public boolean mouseClicked(MouseButtonEvent e,boolean dbl) {
        draggingBar=false;
        return super.mouseClicked(e,dbl);
    }
    @Override public boolean mouseReleased(MouseButtonEvent e) {
        boolean handled=super.mouseReleased(e);
        if (e.button()==0) draggingBar=false;
        return handled;
    }
    private void dragTo(Parameter param,float fraction) {
        var current=Preferences.data.acoustics;
        int steps=(param.max-param.min)/param.step;
        set(param,param.min+Math.round(fraction*steps)*param.step);
        if (current!=Preferences.data.acoustics) draggingBar=true;
    }
    private void set(Parameter p,int value) {
        choose(Preferences.data.acoustics.with(p,value));
    }
    private void adjust(Parameter p,int dir) {
        set(p,Preferences.data.acoustics.get(p)+dir*p.step);
    }
    @Override public boolean mouseScrolled(double a,double b,double dx,double dy) {
        if (dy!=0) for (int i=0;i<section.rows.length;i++) {
            var p=section.rows[i];
            int left=grid.column(i/4),top=grid.row(i%4);
            if (a>=left && a<left+grid.cardWidth() && b>=top && b<top+grid.rowHeight()) {
                int steps=wheelSteps(p.key,dy);
                if (steps!=0) adjust(p,steps);
                return true;
            }
        }
        return super.mouseScrolled(a,b,dx,dy);
    }
    private void preset(int i,String id,String label,boolean selected,String tip,Runnable action) {
        int width=grid.presetWidth(i);
        button("quality."+id,grid.presetLeft(i),grid.presetY(),width,grid.presetHeight(),
            selected && width>font.width(label)+23?Icon.CHECK:null,label,selected?TEAL:SAND,tip,action);
    }
    private void presets(AcousticSettings current) {
        var recommended=AcousticSettings.RECOMMENDED;
        String auto=(grid.presetWidth(0)>=58?"自动 · ":"自动·")+recommended.label;
        preset(0,"AUTO",auto,current.automatic,"本机推荐 · "+recommended.label+
            "\n"+summary(recommended)+
            "\n"+Runtime.getRuntime().availableProcessors()+" 个可用线程，游戏内存上限 "+
            (Runtime.getRuntime().maxMemory()>>20)+" MiB"+(ClientPlatform.ANDROID?"，移动端":"")+
            "\n每次启动时重新选择，手动预设不会被覆盖",()->choose(current.followDevice()));
        for (var q:PRESETS) {
            preset(q.ordinal()+1,q.name(),q.label,!current.automatic && current.quality==q,
                summary(q)+"\n单段 "+q.range+" 格 · 总声程 "+
                q.pathLength+" 格\n切换预设会保留最近一次自定义参数",
                ()->choose(current.with(q)));
        }
        preset(6,"CUSTOM","自定义",current.quality==null,
            current.hasCustom()?"找回最近一次手调的四组参数":"修改任一参数后会自动记在这里",
            current.hasCustom()?()->choose(current.recall()):null);
    }
    private static String summary(Quality q) {
        return q.rays+" 条射线 · "+q.bounces+" 次反射 · "+q.bends+" 次转折";
    }
    private void sections() {
        for (var group:SECTIONS) {
            int i=group.ordinal(),a=grid.sectionLeft(i),b=grid.sectionY();
            int width=grid.sectionWidth(i),height=grid.sectionHeight();
            boolean active=group==section;
            if (active || over(a,b,width,height)) box(a,b,width,height,active?PINE:LIME);
            if (active) box(a,b+height-2,width,2,BRASS);
            center(group.label,a+width/2,b+(height-8)/2,active?WHITE:PINE);
            zone("section."+group.name(),a,b,width,height,()->{section=group;resetUntil=0;});
        }
    }
    private void card(AcousticSettings settings,int i) {
        var p=section.rows[i];
        int col=i/4,row=i%4;
        int x=grid.column(col),y=grid.row(row),width=grid.cardWidth(),height=grid.rowHeight();
        int inset=grid.inset(),a=x+inset,end=x+width-inset,button=grid.stepSize();
        int cy=grid.barY(row),labelY=grid.labelY(row);
        int value=settings.get(p),normal=AcousticSettings.AUTO.get(p);
        String unit=p.unit;
        int labelWidth=width>=205?55:42;
        int valueHeight=Math.min(button,2*(labelY-y));
        box(x,y,width,height,over(x,y,width,height)?0xfffffbed:PAPER);
        text(p.label,a+2,labelY-4,TEXT);
        hint(x,y,width-labelWidth-inset,cy-y-button/2,p.help);
        int top=cy-button/2;
        button(p.key+".less",a,top,button,button,Icon.LEFT,"",SAND,"减少 "+p.step+unit,
            value==p.min?null:()->adjust(p,-1));
        int track=a+button+5,span=end-track-button-5;
        bar("bar."+p.key,track,cy,span,button,(value-p.min)/(float)(p.max-p.min),TEAL,
            fraction->dragTo(p,fraction),true);
        keyboardSlider("bar."+p.key,dir->adjust(p,dir));
        hint(track,top,span,button,p.help);
        button(p.key+".more",end-button,top,button,button,Icon.RIGHT,"",SAND,"增加 "+p.step+unit,
            value==p.max?null:()->adjust(p,1));
        int valueX=end-labelWidth,valueY=labelY-valueHeight/2;
        boolean changed=value!=normal;
        boolean hover=over(valueX,valueY,labelWidth,valueHeight);
        if (hover || changed) box(valueX,valueY,labelWidth,valueHeight,hover?LIME:0xffe3efdb);
        center(value+unit,valueX+labelWidth/2,labelY-4,TEAL);
        zone(p.key+".default",valueX,valueY,labelWidth,valueHeight,()->set(p,normal));
        hint(valueX,valueY,labelWidth,valueHeight,"点击恢复本机默认值 "+normal+unit);
    }
    @Override protected void draw() {
        var s=Preferences.data.acoustics;
        presets(s);
        sections();
        for (int i=0;i<section.rows.length;i++) card(s,i);
        var p=Preferences.data;
        String line=!CloudClient.catalog.collectorReverb?"服务器已关闭混响，本机保留参数":
            !p.listen?"已关闭附近的唱片机，本机保留参数":
            !reverbAudible()?"请在播放设置中开启典藏环境混响":
            !p.pathTracing?"追踪已关闭，保留当前参数":Listening.acousticInfo();
        boolean live=p.listen && reverbAudible() && p.pathTracing;
        if (live) for (var param:section.rows) if (keyboardFocused("bar."+param.key)) {
            line=param.label+" · 方向键微调   Backspace 复位   Home / End 取最小或最大值";
            break;
        }
        info(line,live?TEAL:FAINT);
        int foot=layout.footerY(),bh=layout.footerHeight(),size=w<355?65:74;
        boolean confirm=resetUntil>now();
        button("acousticReset",left,foot,size,bh,Icon.REPEAT,confirm?"再次确认":"重置四组",confirm?GOLD:SAND,
            "清除四组自定义参数并恢复设备自动选择，保留混响强度和追踪开关",()->{
                if (resetUntil>now()) {
                    choose(AcousticSettings.AUTO);
                    resetUntil=0;
                    notice("已恢复自动选择");
                } else resetUntil=now()+3500;
            });
        int ax=left+size+3,back=w>=370?50:bh;
        button("undo",ax,foot,back,bh,Icon.UNDO,back>bh?"撤销":"",SAND,
            "撤销上一次调参或切换预设  Ctrl+Z\n重做  Ctrl+Y",undo.isEmpty()?null:()->restore(false));
        int trackWidth=w>=370?95:77;
        int tx=end-doneWidth()-4-trackWidth;
        if (tx-ax-back>=82) center("点击数值复位",(tx+ax+back)/2,foot+(bh-8)/2,FAINT);
        toggleButton("pathTracing",tx,foot,trackWidth,bh,"路径追踪",p.pathTracing,
            "关闭后保留轻量混响和已调整的参数",this::toggleTracing);
        done();
    }
}
