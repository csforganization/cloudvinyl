package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.CloudVinyl;
import dev.limao.cloudvinyl.Wire;
import dev.limao.cloudvinyl.compat.ZstdNetLink;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.SoundOptionsScreen;
import net.minecraft.sounds.SoundSource;

/** Personal playback and nearby collector effects share one responsive page. */
public final class SettingsScreen extends PlaybackPage {
    private final Screen parent;
    private AcousticSettingsScreen acousticPage;
    private long resetUntil;
    private float last=.65f;
    public SettingsScreen(Screen parent) {super(Tab.PLAYBACK,null);this.parent=parent;}
    // The undo stack belongs to this visit to settings, across all three tabs.
    AcousticSettingsScreen acoustics() {
        if (acousticPage==null) acousticPage=new AcousticSettingsScreen(this);
        return acousticPage;
    }
    private ZstdNetLink.Route route;
    @Override protected void init() {
        super.init();
        resetUntil=0;
        var session=minecraft.getConnection();
        route=ZstdNetLink.route(session==null?null:session.getConnection());
    }
    void machineUpdated(Wire.State state) {
        if (parent instanceof ShopScreen shop) shop.updated(state);
    }
    void exitSettings() {
        if (parent instanceof ShopScreen shop && shop.requiresOperator() && minecraft.player!=null && !CloudClient.operator) {
            minecraft.gui.setScreen(null);
            return;
        }
        minecraft.gui.setScreen(parent);
    }
    private void volume(float value) {
        float v=Math.round(Math.clamp(value,0f,1f)*100)/100f;
        if (v>0) last=v;
        Preferences.data.previewVolume=v;
    }
    private void strength(float value) {
        var prefs=Preferences.data;
        float next=Math.round(Math.clamp(value,0f,1f)*100)/100f;
        if (prefs.reverbStrength==next) return;
        prefs.reverbStrength=next;
        prefs.collectorReverb=prefs.reverbStrength>0;
    }
    @Override public boolean mouseScrolled(double a,double b,double dx,double dy) {
        if (dy!=0 && b>=layout.labelY()-7 && b<layout.sliderY()+layout.target()/2+1) {
            if (a>=left && a<left+half) {
                int steps=wheelSteps("bar.1",dy);
                if (steps!=0) volume(Preferences.data.previewVolume+.05f*steps);
                return true;
            }
            if (a>=rightColumn && a<rightColumn+half) {
                int steps=wheelSteps("reverbStrength",dy);
                if (steps!=0) strength(Preferences.data.reverbStrength+.05f*steps);
                return true;
            }
        }
        return super.mouseScrolled(a,b,dx,dy);
    }
    private String networkDetails() {
        if (route==ZstdNetLink.Route.OFFLINE) return "未连接服务器 · 所有更改仅保存到本机";
        return route.label+" · 本次连接收到 "+CloudClient.mixPackets+" 个合并包，共 "+
            CloudClient.mixEvents+" 条唱片机更新。网易云和直链由本机直连，管理员上传的文件从服务器按需读取。"+
            (route==ZstdNetLink.Route.PROXY?"实际压缩或透传模式由 ZstdNet 管理。":"");
    }
    private void reset() {
        if (resetUntil>now()) {
            Preferences.data=new Preferences();
            acousticPage=null;
            NativeReverb.enable(true);DirectionalBass.enabled(true);CollectorModel.settingsChanged();
            Listening.directPolicyChanged();
            last=.65f;resetUntil=0;
            notice("已恢复个人默认设置");
        } else {resetUntil=now()+3500;notice("再点一次恢复默认设置");}
    }
    private void overview() {
        int top=layout.panelY(),height=layout.panelHeight(),cy=top+height/2;
        box(left,top,end-left,height,PINE);
        int inset=4,side=height-2*inset;
        image(CloudVinyl.id("textures/gui/sleeve2.png"),left+inset,top+inset,side,side);
        int tx=left+side+inset*2+3;
        int bh=layout.scale(19,21),controls=end-inset;
        if (CloudClient.jadeSettings!=null) {
            int jadeWidth=w<366?34:57;
            controls-=jadeWidth;
            button("jadeSettings",controls,cy-bh/2,jadeWidth,bh,null,jadeWidth==34?"Jade":"Jade 设置",
                TEAL,"分别设置 Jade 的设备与唱片机提示",()->CloudClient.jadeSettings.accept(this));
            controls-=inset;
        }
        int sounds=w<366?53:82;
        controls-=sounds;
        boolean captions=minecraft.options.showSubtitles().get();
        button("sounds",controls,cy-bh/2,sounds,bh,Icon.AUDIO,w<366?"声音":"原版声音设置",TEAL,
            "调整唱片机音量、定向音频和隐藏式字幕（当前"+(captions?"开":"关")+"）",this::soundOptions);
        int level=Math.round(100*minecraft.options.getFinalSoundSourceVolume(SoundSource.RECORDS));
        int room=controls-tx-4;
        String volume=level>0?"唱片机音量 "+level+"%":"唱片机已静音";
        String subtitle=" · 字幕"+(captions?"开":"关");
        fitted(volume+(font.width(volume+subtitle)<=room?subtitle:""),tx,cy-10,room,level>0?WHITE:CORAL);
        text(shorten(route.label,room),tx,cy+2,MINT);
        hint(left,top,controls-left,height,networkDetails());
    }
    private void sliders(boolean audible) {
        var p=Preferences.data;
        int cy=layout.labelY(),sy=layout.sliderY(),size=layout.target();
        float v=p.previewVolume;
        plain("speaker.1",left,cy-size/2,size+4,size,v==0?Icon.MUTE:Icon.AUDIO,v==0?RED:TEAL,
            v==0?"恢复试听音量":"点击静音",()->volume(v>0?0:last));
        text("本地试听",left+size+8,cy-4,TEXT);
        right(Math.round(v*100)+"%",left+half-3,cy-4,v==0?RED:TEAL);
        bar("bar.1",left+3,sy,half-6,size,v,TEAL,this::volume,true);
        keyboardSlider("bar.1",dir->volume(p.previewVolume+.05f*dir));
        hint(left,sy-size/2,half,size,"本机试听音量 · 滚轮或方向键每次调节 5%");
        glyph(Icon.DISC,rightColumn+3,cy-6,audible?TEAL:FAINT);
        text("混响强度",rightColumn+22,cy-4,audible?TEXT:FAINT);
        int end=rightColumn+half;
        right(Math.round(p.reverbStrength*100)+"%",end-3,cy-4,audible?TEAL:FAINT);
        bar("reverbStrength",rightColumn+3,sy,half-6,size,p.reverbStrength,TEAL,this::strength,true);
        keyboardSlider("reverbStrength",dir->strength(p.reverbStrength+.05f*dir));
        hint(rightColumn,cy-7,half,sy-cy+size/2+7,"只影响典藏版。拖到 0 关闭混响，调高即可开启");
    }
    private void soundOptions() {minecraft.gui.setScreen(new SoundOptionsScreen(this,minecraft.options));}
    private void personal() {
        var p=Preferences.data;
        int bh=layout.rowHeight();
        toggleButton("listen",left,layout.row(0),half,bh,"附近的唱片机",p.listen,
            "关闭后不再播放附近的云胶唱片",()->p.listen=!p.listen);
        toggleButton("covers",left,layout.row(1),half,bh,"联网封面",p.covers,"关闭后改用模组内置像素封面",()->{
            p.covers=!p.covers;
            if (!p.covers) Covers.clear();
        });
        toggleButton("history",left,layout.row(2),half,bh,"记录播放历史",p.recordHistory,
            "将听过的歌曲保存在本机，关闭后保留已有记录",()->p.recordHistory=!p.recordHistory);
        boolean allowed=CloudClient.catalog.collectorJukebox;
        toggleButton("collectorJukebox",left,layout.row(3),half,bh,allowed?"典藏唱片机材质":"材质 · 全服关闭",p.collectorJukebox,
            allowed?"放入典藏唱片后，格栅四角显示黄铜铆钉，投碟槽带有细边":"服务器已关闭材质，保留本机偏好",()->{
                p.collectorJukebox=!p.collectorJukebox;CollectorModel.settingsChanged();
            });
    }
    private void effects() {
        var p=Preferences.data;
        int a=rightColumn,bh=layout.rowHeight();
        boolean reverb=CloudClient.catalog.collectorReverb;
        toggleButton("collectorReverb",a,layout.row(0),half,bh,reverb?"典藏环境混响":"混响 · 全服关闭",p.collectorReverb,
            reverb?"根据空间和材质调整反射，潜水时声音变柔和。标准版和试听保持原声":"服务器已关闭混响，保留本机偏好",()->{
                p.collectorReverb=!p.collectorReverb;
                if (p.collectorReverb && p.reverbStrength<=0) p.reverbStrength=.65f;
            });
        String name="声学追踪 · "+p.acoustics.label();
        toggleButton("pathTracing",a,layout.row(1),half,bh,name,p.pathTracing,
            "在上方「声学追踪」选预设或单独调整参数。关闭追踪后保留轻量混响",this::toggleTracing);
        var backend=NativeReverb.backend();
        boolean fallback=p.nativeAcceleration && backend==NativeReverb.Backend.JAVA;
        toggleButton("nativeAcceleration",a,layout.row(2),half,bh,fallback?"加速 · Java 回退":"原生加速 · "+backend.label,p.nativeAcceleration,
            "仅影响典藏版混响。使用内置 SIMD，无法加载时自动使用 Java",()->{
                p.nativeAcceleration=!p.nativeAcceleration;
                NativeReverb.enable(p.nativeAcceleration);
                notice(p.nativeAcceleration && NativeReverb.backend()==NativeReverb.Backend.JAVA
                    ?"原生加速不可用，已切回 Java":"已选择 "+NativeReverb.backend().label+" 混响");
            });
        boolean directional=minecraft.options.directionalAudio().get();
        toggleButton("bassCompensation",a,layout.row(3),half,bh,"低频补偿 · "+(DirectionalBass.available()?"定向开":directional?"未生效":"定向关"),p.bassCompensation,
            (directional?(DirectionalBass.available()?"定向音频已生效。":"定向音频已打开，当前设备未启用 HRTF。"):"原版定向音频已关闭，可在声音设置中开启。")+"补偿方块、生物和唱片机等单声道空间音效。界面音、背景音乐和试听保持原声",()->{
                p.bassCompensation=!p.bassCompensation;
                DirectionalBass.enabled(p.bassCompensation);
                notice(!p.bassCompensation?"低频补偿已关闭":DirectionalBass.active()?"低频补偿已开启":directional?"当前音频设备未启用 HRTF":"启用原版定向音频后生效");
            });
    }
    @Override protected void draw() {
        var p=Preferences.data;
        overview();
        sliders(reverbAudible());
        personal();
        effects();
        String env=Listening.environment();
        boolean muted=minecraft.options.getFinalSoundSourceVolume(SoundSource.RECORDS)<=0;
        if (muted) info("请在原版声音设置中调高主音量和唱片机音量",RED);
        else if (!p.listen) info("已关闭附近的唱片机，本机试听仍可使用",FAINT);
        else if (!CloudClient.catalog.collectorReverb) info("服务器已关闭混响，本机保留音效偏好",FAINT);
        else if (!reverbAudible()) info("打开「典藏环境混响」即可恢复音效",FAINT);
        else if (!env.isEmpty()) info("典藏声场 · "+env,TEAL);
        else if (!Listening.status().isEmpty()) info(Listening.status(),Listening.failed()?RED:TEAL);
        else info(p.pathTracing?"声学追踪仅影响典藏唱片，标准版和试听保持原声":"当前使用轻量混响，声学参数已保留",FAINT);
        int bottom=layout.footerY(),size=layout.footerHeight(),resetWidth=w<352?68:83;
        boolean confirming=resetUntil>now();
        button("reset",left,bottom,resetWidth,size,confirming?Icon.ALERT:Icon.REPEAT,confirming?"再次确认":"恢复默认",
            confirming?GOLD:SAND,"恢复三个标签页和歌曲筛选的偏好，保留收藏和历史",this::reset);
        int from=left+resetWidth+4,to=end-doneWidth()-4;
        if (CloudClient.operator && minecraft.player!=null && !(parent instanceof ShopScreen)) {
            int width=Math.min(to-from,110);
            button("admin",from,bottom,width,size,Icon.SHIELD,"OP 管理面板",SAND,"需要 OP 等级 2",()->CloudClient.request("open",0,""));
            from+=width+4;
        }
        if (to-from>=56) right("即时生效",to-5,bottom+(size-8)/2,TEAL);
        done();
    }
}
