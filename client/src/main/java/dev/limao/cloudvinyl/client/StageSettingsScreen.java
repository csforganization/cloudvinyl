package dev.limao.cloudvinyl.client;

/** Local comfort controls never change the world's light engine or other players. */
final class StageSettingsScreen extends PixelScreen {
    private final SettingsScreen parent;
    StageSettingsScreen(SettingsScreen parent) {super("演出与音源");this.parent=parent;}
    @Override protected void init() {area(406,298);}
    @Override public void onClose() {Preferences.save();minecraft.gui.setScreen(parent);}
    @Override protected void draw() {
        var p=Preferences.data;
        int a=x+13,span=w-26,top=y+41,step=(h-78)/7;
        box(a,top,span,20,PINE);
        text("本机偏好",a+6,top+6,GOLD);
        var c=CloudClient.catalog;
        right(!c.spotlights?"服务器已停用射灯":c.dancing?"舞池半径 "+c.spotlightRange+" 格":"服务器已停用动作",a+span-6,top+6,MINT);
        String[] titles={"射灯光束","内置着色器","舒缓灯效","角色蹦迪","第一人称起伏","直链自动播放"};
        String[] help={"关闭后仍保留方块照明",BeamShader.status(),"缓慢扫动并减少明暗变化","只改变外观和动作","随音乐上下移动，不转动视角","允许连接外部音频站点"};
        boolean[] on={p.stageLights,p.beamShader,p.calmLights,p.danceModels,p.danceCamera,p.directPlayback};
        String[] keys={"stageLights","beamShader","calmLights","danceModels","danceCamera","directPlayback"};
        Runnable[] flip={()->p.stageLights=!p.stageLights,()->p.beamShader=!p.beamShader,()->p.calmLights=!p.calmLights,()->p.danceModels=!p.danceModels,
            ()->p.danceCamera=!p.danceCamera,()->{p.directPlayback=!p.directPlayback;Listening.directPolicyChanged();}};
        int control=span*44/100;
        for (int i=0;i<keys.length;i++) {
            int yy=top+(i+1)*step;
            toggleButton(keys[i],a,yy,control,20,titles[i],on[i],help[i],flip[i]);
            int col=a+control+5,room=span-control-5;
            if (keys[i].equals("danceModels")) {
                String action=p.danceMotion.spins(c.spinDancers)?"单向旋转":"左右摆动";
                String label=(p.danceMotion==Preferences.Motion.FOLLOW?"随服 · ":"本机 · ")+action;
                button("danceMotion",col,yy,room,20,Icon.REPEAT,label,SAND,
                    "依次切换跟随服务器、左右摆动、单向旋转\n只影响本机看到的模型",()->p.danceMotion=p.danceMotion.next());
            } else if (keys[i].equals("danceCamera")) {
                toggleButton("playerMotion",col,yy,room,20,"玩家跟随动作",p.playerMotion && c.playerMotion,
                    c.playerMotion?"让玩家和 YSM 小人也摆动或旋转\n关闭后仍随节拍起伏，视角始终不会转动":"服务器只允许玩家随节拍起伏",
                    c.playerMotion?()->p.playerMotion=!p.playerMotion:null);
            } else fitted(help[i],col+3,yy+6,room-4,FAINT);
        }
        int foot=y+h-32;
        String sync="动作晚了就提前，抢拍就延后。每次 10 毫秒\n只调整本机光束、模型与视角，不改变音频";
        text("节拍校准",a+1,foot+6,TEXT);
        hint(a,foot,51,20,sync);
        button("stageEarlier",a+52,foot,42,20,Icon.LEFT,"提前",SAND,sync,
            p.stageOffsetMs<=-250?null:()->p.stageOffsetMs=Math.max(-250,p.stageOffsetMs-10));
        button("stageReset",a+96,foot,62,20,null,(p.stageOffsetMs>0?"+":"")+p.stageOffsetMs+" ms",PAPER,
            "点击恢复自动同步",()->p.stageOffsetMs=0);
        button("stageLater",a+160,foot,42,20,Icon.RIGHT,"延后",SAND,sync,
            p.stageOffsetMs>=250?null:()->p.stageOffsetMs=Math.min(250,p.stageOffsetMs+10));
        button("return",a+209,foot,span-209,20,Icon.CHECK,"完成",TEAL,"保存个人偏好",this::onClose);
    }
}
