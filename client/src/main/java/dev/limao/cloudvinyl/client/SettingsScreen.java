package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.CloudVinyl;
import dev.limao.cloudvinyl.Wire;
import dev.limao.cloudvinyl.compat.ZstdNetLink;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.SoundOptionsScreen;
import net.minecraft.sounds.SoundSource;

/** Local playback settings, available from Mod Menu even before joining a world. */
public final class SettingsScreen extends PixelScreen {
    private final Screen parent;
    private long resetUntil;
    private float last=.65f;
    public SettingsScreen(Screen parent) {super("播放设置");this.parent=parent;}
    private ZstdNetLink.Route route;
    private PlaybackLayout layout;
    @Override protected void init() {
        area(400,PlaybackLayout.MAX_HEIGHT);
        layout=PlaybackLayout.fit(y,h);
        var session=minecraft.getConnection();
        route=ZstdNetLink.route(session==null?null:session.getConnection());
    }
    void machineUpdated(Wire.State state) {
        if (parent instanceof ShopScreen shop) shop.updated(state);
    }
    @Override public void onClose() {
        if (parent instanceof ShopScreen shop && shop.requiresOperator() && minecraft.player!=null && !CloudClient.operator) {
            minecraft.gui.setScreen(null);
            return;
        }
        minecraft.gui.setScreen(parent);
    }
    private void volume(float value) {
        float v=Math.clamp(value,0f,1f);
        if (v>0) last=v;
        Preferences.data.previewVolume=v;
    }
    private void strength(float value) {
        var prefs=Preferences.data;
        prefs.reverbStrength=Math.round(Math.clamp(value,0f,1f)*100)/100f;
        prefs.collectorReverb=prefs.reverbStrength>0;
    }
    @Override public boolean mouseScrolled(double a,double b,double dx,double dy) {
        if (a>=x+14 && a<x+w-14 && Math.abs(b-layout.strengthY())<=8) {
            strength(Preferences.data.reverbStrength+(float)Math.signum(dy)*.05f);return true;
        }
        if (a>=x+14 && a<x+w-14 && Math.abs(b-layout.volumeY())<=8) {
            volume(Preferences.data.previewVolume+(float)Math.signum(dy)*.05f);return true;
        }
        return super.mouseScrolled(a,b,dx,dy);
    }
    private String networkDetails() {
        return route.label+" · 本次连接收到 "+CloudClient.mixPackets+" 个合并包，共 "+
            CloudClient.mixEvents+" 条唱片机更新。网易云和直链由本机直连，管理员上传的文件从服务器按需读取。"+
            (route==ZstdNetLink.Route.PROXY?"实际压缩或透传模式由 ZstdNet 管理。":"");
    }
    @Override protected int navigationWidth() {return 106;}
    @Override protected void navigation() {
        button("stageSettings",x+88,y+7,102,20,Icon.STAR,"演出与音源",TEAL,
            "射灯、角色动作、第一人称起伏与直链播放",()->minecraft.gui.setScreen(new StageSettingsScreen(this)));
    }
    @Override protected void draw() {
        var prefs=Preferences.data;
        int a=x+14,end=x+w-14,span=end-a,sy=layout.panelY();
        int panel=layout.panelHeight();
        box(a,sy,span,panel,PINE);
        int side=panel-10;
        image(CloudVinyl.id("textures/gui/sleeve2.png"),a+5,sy+5,side,side);
        int tx=a+side+13;
        var environment=Listening.environment();
        int controls=end-27;
        if (CloudClient.jadeSettings!=null) {
            int jadeWidth=w<366?37:58;
            controls-=jadeWidth+4;
            button("jadeSettings",controls,sy+panel/2-9,jadeWidth,18,null,jadeWidth==37?"Jade":"Jade 设置",
                TEAL,"分别设置 Jade 的设备与唱片机提示",()->CloudClient.jadeSettings.accept(this));
        }
        fitted(environment.isEmpty()?"个人播放设置":"典藏环境 · "+environment,tx,sy+panel/2-12,controls-tx-3,WHITE);
        int level=Math.round(100*minecraft.options.getFinalSoundSourceVolume(SoundSource.RECORDS));
        fitted(level>0?"唱片机跟随原版音量 · "+level+"%":"游戏主音量或唱片机音量为零",tx,sy+panel/2+3,controls-tx-3,level>0?MINT:CORAL);
        plain("reset",end-23,sy+panel/2-9,20,18,Icon.REPEAT,GOLD,"恢复个人默认设置，保留收藏和历史",()->{
            if (resetUntil>now()) {
                Preferences.data=new Preferences();NativeReverb.enable(true);DirectionalBass.enabled(true);CollectorModel.settingsChanged();resetUntil=0;
                notice("已恢复个人默认设置");
            } else { resetUntil=now()+3500;notice("再点一次恢复默认设置"); }
        });
        int cy=layout.volumeY();
        float v=prefs.previewVolume;
        plain("speaker.1",a,cy-8,19,16,v==0?Icon.MUTE:Icon.AUDIO,v==0?RED:TEAL,
            v==0?"恢复音量":"点击静音",()->{
                if (v>0) last=v;
                volume(v>0?0:last);
            });
        text("本地试听",a+23,cy-4,TEXT);
        bar("bar.1",a+82,cy,span-122,v,TEAL,this::volume,true);
        right(Math.round(v*100)+"%",end-3,cy-4,v==0?RED:TEXT);
        int ry=layout.strengthY();
        boolean reverb=CloudClient.catalog.collectorReverb;
        boolean audible=reverb && prefs.collectorReverb && prefs.reverbStrength>0;
        glyph(Icon.DISC,a+3,ry-6,audible?TEAL:FAINT);
        text("混响强度",a+23,ry-4,audible?TEXT:FAINT);
        bar("reverbStrength",a+82,ry,span-122,prefs.reverbStrength,TEAL,this::strength,true);
        right(Math.round(prefs.reverbStrength*100)+"%",end-3,ry-4,audible?TEAL:FAINT);
        hint(a,ry-7,span,14,"调节典藏版的环境混响，拖到 0 可关闭");
        int ty=layout.row(0),half=(span-6)/2;
        int bh=layout.rowHeight(),next=layout.row(1);
        toggleButton("listen",a,ty,half,bh,"附近的唱片机",prefs.listen,"关闭后不再播放附近的云胶唱片",()->prefs.listen=!prefs.listen);
        toggleButton("covers",a+half+6,ty,half,bh,"联网封面",prefs.covers,"关闭后改用模组内置像素封面",()->{
            prefs.covers=!prefs.covers;
            if (!prefs.covers) Covers.clear();
        });
        toggleButton("history",a,next,half,bh,"记录播放历史",prefs.recordHistory,
            "将听过的歌曲保存在本机，关闭后保留已有记录",()->prefs.recordHistory=!prefs.recordHistory);
        button("sounds",a+half+6,next,half,bh,Icon.AUDIO,"原版声音设置",SAND,
            "调整唱片机音量、定向音频和隐藏式字幕",()->minecraft.gui.setScreen(new SoundOptionsScreen(this,minecraft.options)));
        int textureY=layout.row(2);
        boolean allowed=CloudClient.catalog.collectorJukebox;
        toggleButton("collectorJukebox",a,textureY,half,bh,allowed?"典藏唱片机材质":"材质 · 全服关闭",prefs.collectorJukebox,
            allowed?"放入典藏唱片后，格栅四角显示黄铜铆钉，投碟槽带有细边":"服务器已关闭材质，保留本机偏好",()->{
                prefs.collectorJukebox=!prefs.collectorJukebox;
                CollectorModel.settingsChanged();
            });
        toggleButton("collectorReverb",a+half+6,textureY,half,bh,reverb?"典藏环境混响":"混响 · 全服关闭",prefs.collectorReverb,
            reverb?"根据空间和材质调整反射，潜水时声音变柔和。标准版和试听保持原声":"服务器已关闭混响，保留本机偏好",()->{
                prefs.collectorReverb=!prefs.collectorReverb;
                if (prefs.collectorReverb && prefs.reverbStrength<=0) prefs.reverbStrength=.65f;
            });
        boolean directional=minecraft.options.directionalAudio().get();
        boolean captions=minecraft.options.showSubtitles().get();
        int nativeY=layout.row(3);
        var backend=NativeReverb.backend();
        boolean fallback=prefs.nativeAcceleration && backend==NativeReverb.Backend.JAVA;
        toggleButton("nativeAcceleration",a,nativeY,half,bh,fallback?"加速 · Java 回退":"原生加速 · "+backend.label,prefs.nativeAcceleration,
            "仅影响典藏版混响。使用内置 SIMD，无法加载时自动使用 Java",()->{
                prefs.nativeAcceleration=!prefs.nativeAcceleration;
                NativeReverb.enable(prefs.nativeAcceleration);
                notice(prefs.nativeAcceleration && NativeReverb.backend()==NativeReverb.Backend.JAVA
                    ?"原生加速不可用，已切回 Java":"已选择 "+NativeReverb.backend().label+" 混响");
            });
        toggleButton("pathTracing",a+half+6,nativeY,half,bh,"声学路径追踪",prefs.pathTracing,
            "典藏混响开启时，按材质追踪穿透、绕行和反射。F3＋8 显示路径。关闭后保留轻量混响",()->{
                prefs.pathTracing=!prefs.pathTracing;
                notice(!prefs.pathTracing?"已切换到轻量混响":audible?"已开启声学路径追踪":"路径追踪已保存，开启典藏混响后生效");
            });
        int note=layout.row(4);
        toggleButton("bassCompensation",a,note,half,bh,(DirectionalBass.available()?"定向开":directional?"未生效":"定向关")+" · 低频补偿",prefs.bassCompensation,
            (directional?(DirectionalBass.available()?"定向音频已生效。":"定向音频已打开，当前设备未启用 HRTF。"):"原版定向音频已关闭，可在声音设置中开启。")+"补偿方块、生物和唱片机等单声道空间音效。界面音、背景音乐和试听保持原声",()->{
                prefs.bassCompensation=!prefs.bassCompensation;
                DirectionalBass.enabled(prefs.bassCompensation);
                notice(!prefs.bassCompensation?"低频补偿已关闭":DirectionalBass.active()?"低频补偿已开启":directional?"当前音频设备未启用 HRTF":"启用原版定向音频后生效");
            });
        int captionY=note+(bh-8)/2;
        box(a+half+6,note,half,bh,SAND);
        fitted("隐藏式字幕",a+half+11,captionY,half-56,TEXT);
        right(captions?"已开启":"已关闭",end-5,captionY,captions?TEAL:FAINT);
        hint(a+half+6,note,half,bh,"隐藏式字幕跟随原版声音设置");
        int row=layout.networkY();
        boolean online=route!=ZstdNetLink.Route.OFFLINE;
        box(a+3,row+2,4,4,online?TEAL:FAINT);
        String detail=online?"按音源获取音频":"仅保存到本机";
        text(shorten(route.label,span-font.width(detail)-24),a+11,row,online?TEAL:FAINT);
        right(detail,end-3,row,FAINT);
        if (online && over(a,row-2,span,12)) hint(a,row-2,span,12,networkDetails());
        int bottom=layout.footerY();
        if (CloudClient.operator && minecraft.player!=null && !(parent instanceof ShopScreen))
            button("admin",a,bottom,half,21,Icon.SHIELD,"打开 OP 管理面板",GOLD,"需要 OP 等级 2",()->CloudClient.request("open",0,""));
        else if (parent instanceof ShopScreen && !Listening.status().isEmpty())
            fitted(Listening.status(),a,bottom+6,half,Listening.failed()?RED:TEAL);
        else text("更改即时生效",a+2,bottom+6,TEAL);
        button("done",a+half+6,bottom,half,21,Icon.CHECK,"完成",TEAL,"保存并返回",this::onClose);
    }
}
