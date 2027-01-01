package dev.limao.cloudvinyl.client;

import net.minecraft.client.input.KeyEvent;
import static org.lwjgl.glfw.GLFW.*;

/** Three peer pages. Switching tabs never nests screens or changes the exit target. */
abstract class PlaybackPage extends PixelScreen {
    enum Tab {
        PLAYBACK("return","播放设置",Icon.AUDIO,"试听音量、附近的唱片机和音效"),
        ACOUSTICS("acousticSettings","声学追踪",Icon.GRID,"调整声学预设、绕行与转折、反射采样和混响细节"),
        STAGE("stageSettings","演出与音源",Icon.STAR,"射灯、角色动作、节拍校准和直链播放");
        final String key,label,tip;
        final Icon icon;
        Tab(String key,String label,Icon icon,String help) {
            this.key=key;this.label=label;this.icon=icon;
            tip=help+"  Ctrl+"+(ordinal()+1);
        }
    }
    private static final Tab[] TABS=Tab.values();
    private final Tab page;
    private final SettingsScreen main;
    protected PlaybackLayout layout;
    protected int left,rightColumn,half,end;
    protected PlaybackPage(Tab page,SettingsScreen main) {
        super(page.label);this.page=page;this.main=main;
    }
    final SettingsScreen playback() {return main!=null?main:(SettingsScreen)this;}
    @Override protected void init() {
        area(PlaybackLayout.widthFor(width),PlaybackLayout.heightFor(height));
        layout=PlaybackLayout.fit(y,h);
        int pad=layout.gutter(w);
        left=x+pad;end=x+w-pad;
        half=(end-left-layout.columnGap(w))/2;
        rightColumn=end-half;
    }
    private void show(Tab tab) {
        if (tab==page) return;
        var settings=playback();
        minecraft.gui.setScreen(switch (tab) {
            case PLAYBACK -> settings;
            case ACOUSTICS -> settings.acoustics();
            case STAGE -> new StageSettingsScreen(settings);
        });
    }
    @Override protected final void header(int limit) {
        int a=x+83,span=limit-a;
        for (var tab:TABS) {
            int i=tab.ordinal(),start=a+i*span/3,width=a+(i+1)*span/3-start-1;
            boolean active=tab==page;
            int color=active?GOLD:WHITE;
            if (active || over(start,y+5,width,25))
                box(start,y+5,width,25,active?PINE:TEAL);
            if (active) box(start+1,y+28,width-2,2,GOLD);
            boolean icon=font.width(tab.label)+24<=width;
            int tx=start+(width-font.width(tab.label)-(icon?16:0))/2;
            if (icon) glyph(tab.icon,tx,y+11,active?GOLD:MINT);
            text(tab.label,tx+(icon?16:0),y+13,color);
            if (!active) zone(tab.key,start,y+5,width,25,()->show(tab));
            hint(start,y+5,width,25,tab.tip);
        }
    }
    @Override public boolean keyPressed(KeyEvent e) {
        if (e.hasControlDownWithQuirk()) {
            int i=e.key()-GLFW_KEY_1;
            if (e.key()==GLFW_KEY_TAB) i=Math.floorMod(page.ordinal()+(e.hasShiftDown()?-1:1),TABS.length);
            if (i>=0 && i<TABS.length) {show(TABS[i]);return true;}
        }
        if (e.isEscape()) {onClose();return true;}
        return super.keyPressed(e);
    }
    @Override protected boolean tabStop(String key) {
        // Escape and the primary Done action already provide two equivalent exits.
        return !key.equals("close") && super.tabStop(key);
    }
    @Override public void onClose() {playback().exitSettings();}
    protected int doneWidth() {return Math.clamp(w/5,64,84);}
    protected void done() {
        button("done",end-doneWidth(),layout.footerY(),doneWidth(),layout.footerHeight(),
            Icon.CHECK,"完成",TEAL,"保存到本机并退出设置  Esc",this::onClose);
    }
    protected void info(String line,int color) {
        int b=layout.infoY();
        if (hasNotice()) {
            line=status;color=line.startsWith("已")?TEAL:RED;
        }
        box(left+3,b+2,4,4,color);
        fitted(line,left+12,b,end-left-14,color);
    }
    protected static boolean reverbAudible() {
        var p=Preferences.data;
        return CloudClient.catalog.collectorReverb && p.collectorReverb && p.reverbStrength>0;
    }
    protected void toggleTracing() {
        var p=Preferences.data;
        p.pathTracing=!p.pathTracing;
        if (!reverbAudible()) notice("已保存偏好，典藏环境混响开启后生效");
        else notice(p.pathTracing?"已开启声学路径追踪":"已切换到轻量混响");
    }
}
