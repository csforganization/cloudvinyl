package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.client.Preferences.Motion;

/** Local comfort controls never change world lighting or other players. */
final class StageSettingsScreen extends PlaybackPage {
    private int first,step,bh;
    StageSettingsScreen(SettingsScreen parent) {super(Tab.STAGE,parent);}
    @Override protected void init() {
        super.init();
        first=layout.panelY()+layout.scale(16,19);
        step=(layout.infoY()-first)/4;
        bh=step-17;
    }
    private void caption(int a,int row,String help) {
        fitted(help,a+4,first+row*step+bh+3,half-8,FAINT);
    }
    private void toggle(int a,int row,String key,String title,boolean value,String help,Runnable action) {
        toggleButton(key,a,first+row*step,half,bh,title,value,help,action);
        caption(a,row,help);
    }
    private void heading(int a,String title,String scope) {
        int ty=layout.panelY()+2;
        text(title,a+3,ty,PINE);
        right(scope,a+half-3,ty,TEAL);
        box(a,ty+11,half,1,LINE);
    }
    private void motion(int index,Motion option,String label,String help) {
        int from=rightColumn+index*(half+2)/3,to=rightColumn+(index+1)*(half+2)/3-2;
        var p=Preferences.data;
        button("danceMotion."+option.name(),from,first+step,to-from,bh,null,label,
            p.danceMotion==option?TEAL:SAND,help,()->p.danceMotion=option);
    }
    @Override protected void draw() {
        var p=Preferences.data;
        var c=CloudClient.catalog;
        heading(left,"灯光与音源",c.spotlights?"半径 "+c.spotlightRange+" 格":"射灯已停用");
        toggle(left,0,"stageLights","射灯光束",p.stageLights,"关闭后保留方块照明",()->p.stageLights=!p.stageLights);
        toggle(left,1,"beamShader","内置着色器",p.beamShader,BeamShader.status(),()->p.beamShader=!p.beamShader);
        toggle(left,2,"calmLights","舒缓灯效",p.calmLights,"减慢扫动，减少明暗变化",()->p.calmLights=!p.calmLights);
        toggle(left,3,"directPlayback","直链自动播放",p.directPlayback,"允许连接外部音频站点",()->{
            p.directPlayback=!p.directPlayback;Listening.directPolicyChanged();
        });

        String action=p.danceMotion.spins(c.spinDancers)?"单向旋转":"左右摆动";
        heading(rightColumn,"角色动作",!c.dancing?"全服关闭":p.danceModels?action:"本机关闭");
        toggle(rightColumn,0,"danceModels","角色蹦迪",p.danceModels,"仅影响本机的模型动作",()->p.danceModels=!p.danceModels);
        motion(0,Motion.FOLLOW,half>=159?"跟随服务器":"跟随","跟随服务器的动作设置");
        motion(1,Motion.SWAY,"左右摆动","固定为左右摆动");
        motion(2,Motion.SPIN,"单向旋转","固定为单向旋转");
        caption(rightColumn,1,"服务器当前为"+(c.spinDancers?"单向旋转":"左右摆动"));
        toggle(rightColumn,2,"playerMotion","玩家跟随动作",p.playerMotion && c.playerMotion,
            c.playerMotion?"玩家和 YSM 角色也参与":"全服仅允许随节拍起伏",
            c.playerMotion?()->p.playerMotion=!p.playerMotion:null);
        toggle(rightColumn,3,"danceCamera","第一人称起伏",p.danceCamera,"随音乐起伏，不转动视角",()->p.danceCamera=!p.danceCamera);

        int foot=layout.footerY(),size=layout.footerHeight(),cy=foot+size/2;
        int control=w>=380?46:32,value=w>=380?57:48;
        int ax=left+45,cx=end-doneWidth()-value-control-9,bx=cx+control+3;
        String sync="动作晚了就提前，抢拍就延后，每步 10 毫秒。仅调整本机灯光和动作";
        info("动作晚了就提前，抢拍就延后。点击毫秒数归零",FAINT);
        text("节拍校准",left+2,cy-4,TEXT);
        button("stageEarlier",ax,foot,control,size,Icon.LEFT,"提前",SAND,sync,
            p.stageOffsetMs<=-250?null:()->offset(p.stageOffsetMs-10));
        int a=ax+control+5,len=cx-a-5;
        bar("bar.stage",a,cy,len,size,(p.stageOffsetMs+250)/500f,TEAL,
            fraction->offset(Math.round(fraction*50)*10-250),true);
        keyboardSlider("bar.stage",dir->offset(p.stageOffsetMs+10*dir));
        hint(a,foot,len,size,sync);
        button("stageLater",cx,foot,control,size,Icon.RIGHT,"延后",SAND,sync,
            p.stageOffsetMs>=250?null:()->offset(p.stageOffsetMs+10));
        button("stageReset",bx,foot,value,size,null,(p.stageOffsetMs>0?"+":"")+p.stageOffsetMs+" ms",PAPER,
            "点击恢复自动同步",()->offset(0));
        done();
    }
    private void offset(int ms) {Preferences.data.stageOffsetMs=Math.clamp(ms,-250,250);}
    @Override public boolean mouseScrolled(double a,double b,double dx,double dy) {
        if (dy!=0 && a>=left && a<end-doneWidth()-6 && b>=layout.footerY() && b<layout.footerY()+layout.footerHeight()) {
            offset(Preferences.data.stageOffsetMs+wheelSteps("bar.stage",dy)*10);
            return true;
        }
        return super.mouseScrolled(a,b,dx,dy);
    }
}
