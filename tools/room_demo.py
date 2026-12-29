"""Portable comparison of synthetic, non-musical room tests. No remote dependencies."""
import argparse, base64, json, wave
from pathlib import Path
import numpy as np
from qa import WORK,ROOT,JAR,digest
from artifacts import VERSION

SCENES=[
    ('outside','旷野','草地上的反射很轻，敲击结束后很快安静下来。'),
    ('forest','林地','注意短促的散射声。树冠让高频反射变柔和。'),
    ('cliff','山壁','除了脚下的反射，远处还有一道微弱的回声。'),
    ('wool','羊毛房','墙上的羊毛吸收了大部分反射，声音干净而短促。'),
    ('wood','木屋','近墙反射集中在开头，随后的尾音短而温暖。'),
    ('stone','石室','和木屋一样大，换成石墙后，敲击声更亮、更响。'),
    ('hall','音乐厅','留意敲击后逐渐变密的反射。高频先淡去，低频留下温暖的尾音。'),
    ('cave','岩洞','和音乐厅等大。厚岩层形成几次相隔较远的回声，尾音绵长。'),
    ('tunnel','隧道','两侧石壁的反射来得很快，沿通道传回的声音稍晚到达。'),
    ('dive','水下','浸水后，连敲击的开头也柔和下来。低频保留得更多。'),
    ('personalOff','关闭混响','同一段未经处理的合成敲击声，作为所有环境的参照。')
]

def packed(file):
    # Leave trailing silent PCM out of the page. Base64 expands zero bits to
    # A, so restoring the exact suffix also restores the original WAV header
    # and duration without an audio codec, network request or external file.
    data=base64.b64encode(file.read_bytes()).decode().rstrip('=')
    active=data.rstrip('A')
    return dict(wav=active,silence=len(data)-len(active))

def build(prefix):
    report=json.loads((WORK/(prefix+'lab.json')).read_text())
    assert report['sha256']==digest(JAR)
    scenes=[]
    hallText=dict((key,desc) for key,_,desc in SCENES)['hall']
    original="试玩版的大厅反射比较轻。留意敲击后半秒内的尾音，再点「新版」对比。"
    pairs=[(key+'Old',label,'试玩版 · '+description) for key,label,description in SCENES[:-1] if key!='hall']
    for key,label,description in SCENES+[
        ('hallFull','音乐厅',hallText),('hallOld','音乐厅',original),('hallOldFull','音乐厅',original)]+pairs:
        f=WORK/(prefix+'taps')/(key+'.wav')
        row=report['samples'][key]
        assert digest(f)==row['sha256']
        with wave.open(str(f),'rb') as w:
            assert (w.getframerate(),w.getsampwidth(),w.getnchannels(),w.getnframes())==(48000,2,1,144000)
            data=np.frombuffer(w.readframes(w.getnframes()),dtype='<i2').astype(float)
        env=np.max(abs(data.reshape((200,-1))),axis=1)
        # 15 ms bins, logarithmic display, same scale for every scene.
        levels=np.round(np.maximum(0,1+20*np.log10(np.maximum(env,1)/32768)/86)*100,2)
        seconds=row['midSeconds']
        if key.startswith('dive'):stat='高频柔化'
        elif key=='personalOff':stat='原声'
        elif seconds is None:stat='短反射'
        else:stat=f'约 {seconds+1e-8:.2f} 秒'
        scenes.append(dict(key=key,label=label,description=description,levels=levels.tolist(),
            stat=stat,**packed(f)))
    spatial=json.loads((WORK/(prefix+'examples.json')).read_text())
    assert spatial['sha256']==report['sha256'] and spatial['result']=='pass'
    assert spatial['sourceSha256']==report['samples']['personalOff']['sha256']
    descriptions=[
        ('open','开门','唱片机在正前方，声音穿过门洞直接到达。'),
        ('closed','关门','只合上橡木门。留意敲击的高频和尾音。'),
        ('solid','石墙','门洞封成一层石墙，声音变轻，高频衰减更明显。可去隔墙试听页比较不同厚度。'),
        ('over','矮墙','墙高三格，挡住了直线。声音从天花板反射到你这里。'),
        ('east','左侧门洞','唱片机没有动，声音从侧边门洞绕过来。请用双声道耳机试听。'),
        ('west','右侧门洞','把唯一的开口移到另一边。对比两个门洞的声音方向。'),
        ('corner','转角','直线路径被挡住，声音沿 L 形走廊转弯。'),
        ('blockedCorner','封住转角','转角前再加一道墙，绕行被截断。穿墙声极轻，请保持音量不变。')]
    for key,clip in spatial['clips'].items():
        place=clip['scene']
        label,caption=next((label,caption) for k,label,caption in descriptions if k==place)
        f=WORK/(prefix+'examplestaps')/(key+'.wav')
        assert digest(f)==clip['sha256']
        with wave.open(str(f),'rb') as w:
            assert (w.getframerate(),w.getsampwidth(),w.getnchannels(),w.getnframes())==(48000,2,2,144000)
            data=np.frombuffer(w.readframes(w.getnframes()),dtype='<i2').astype(float)
        env=np.max(abs(data.reshape((200,-1))),axis=1)
        levels=np.round(np.maximum(0,1+20*np.log10(np.maximum(env,1)/32768)/86)*100,2)
        left,right=clip['stereo']
        stat={'DIRECT':'直达','TRANSMITTED':'隔墙','EDGE':'绕行','REFLECTED':'反射',None:'轻量'}[clip['route']]
        if not clip['tracing']:
            caption='轻量混响保留了房间音色。声音按唱片机原位置传来，未计算墙面遮挡或绕行。'
        scenes.append(dict(key=key,label=label,description=caption,levels=levels.tolist(),path=True,
            scene=place,hrtf=clip['hrtf'],tracing=clip['tracing'],listener=clip['listener'],turn=clip['turn'],
            left=round(100*left*left/(left*left+right*right)),stat=stat,**packed(f)))
    assert len(scenes)==55
    html=PAGE.replace('__RELEASE__',VERSION.partition('+')[0]).replace('__DATA__',json.dumps(scenes,ensure_ascii=False,separators=(',',':'))).replace('__SHA__',report['sha256'])
    out=ROOT/'docs/环境试听.html'
    stage=out.with_suffix('.html.tmp')
    stage.write_text(html,encoding='utf-8')
    stage.replace(out)
    print('Offline synthetic comparison',len(scenes),out.stat().st_size)

PAGE="""<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; media-src data:; img-src data:">
<title>云胶唱片 · 环境试听</title>
<style>
*{box-sizing:border-box}
body{margin:0;color:#173630;background:#f7f0df;font-family:system-ui,'Microsoft Yahei',sans-serif;line-height:1.6}
main{max-width:928px;margin:auto;padding:30px 28px}
header,.row,.transport,.track{display:flex;align-items:center;justify-content:space-between;gap:14px}
header{padding-bottom:16px;border-bottom:1px solid #c4ba9b}
.logo{display:inline-flex;align-items:center;gap:9px;font-size:16px;font-weight:730}
.logo svg{width:36px;height:36px}
header span:last-child,.kicker{font:600 12px ui-monospace,monospace;letter-spacing:.11em}
h1{font-size:clamp(25px,4vw,36px);margin:18px 0 3px;line-height:1.4}
p{margin:0}header span:last-child,.sub,footer{color:#695d4b}
.panel{background:#153a36;color:#fcf6e3;border:2px solid #172d2c;box-shadow:inset 0 0 0 3px #2a524a,0 4px 0 #ac8247;margin:22px 0 18px;padding:24px 30px 25px;position:relative}
.kicker{color:#90d8bc}.scene{font:700 28px/1.4 system-ui;margin:0}
#stat{font-weight:640;color:#ffcf79;font-size:18px}
#caption{color:#dcead7;font-size:15px;min-height:1.8em;margin:5px 0 6px}
.graph{margin:13px 0 16px;color:#bbcfbf;background:#112e2c;padding:8px 13px 7px}
.scale{display:flex;justify-content:space-between;font:12px monospace;color:#b6cec4}
#plot{width:100%;height:103px;display:block}
#legend{font-size:12px;color:#b0c9bd}
button{font:inherit;line-height:1.4;cursor:pointer;border:1px solid #b9ad8d;background:#fff9e9;color:#204a41;min-height:46px;box-shadow:0 2px 0 #c4b495;padding:9px 12px;border-radius:3px;transition:background 100ms}
button:hover{background:#e4ece0}
button:active{transform:translateY(1px);box-shadow:none}
button:focus-visible,input:focus-visible{outline:3px solid #ce7731;outline-offset:3px}
button[aria-pressed=true]{background:#246b59;border-color:#185043;color:white;box-shadow:0 2px 0 #17463d;font-weight:700}
.options{display:grid;grid-template-columns:repeat(5,1fr);gap:10px}
.actions{display:flex;gap:8px;align-items:center}
.actions button{border:0;min-height:40px;box-shadow:none;font-weight:620}
#play{background:#ffcf79;color:#213b33;min-width:122px}
#play:hover{background:#ffe2a5}
#dry{background:#2c574e;color:#e4f8e7}
#dry:hover,#dry[aria-pressed=true]{background:#4b786d;color:white}
#stop{color:#bce7d5;background:none;border:1px solid #5e8173}
#stop:disabled{opacity:.46;cursor:default}
#volume{width:108px;accent-color:#9ae1c0}
label{font-size:13px;color:#d0e5d8;display:flex;align-items:center;gap:7px}
output{font:13px monospace;min-width:32px}
footer{margin:22px 0 0;border-top:1px solid #c4ba9b;padding-top:14px;font-size:13px;line-height:1.85}
footer p+p{margin-top:4px}
.versions,.versions>div{display:flex;align-items:center;gap:4px}
.versions{gap:14px;flex-wrap:wrap;margin:11px 0 0}.versions[hidden]{display:none}
.versions button{background:#234b43;color:#d3e7df;border-color:#538376;font-size:14px;box-shadow:none;min-height:36px;padding:6px 14px}
.versions button:hover{background:#346c5e}.versions [aria-pressed=true]{background:#a6e0bf;color:#193b34;border-color:#a6e0bf}
.versions #compare{border-color:#d2ac6b;color:#ffda96}
@media(max-width:520px){.versions{gap:7px}.versions button{padding:6px 9px}}
#status{font-size:13px;min-width:5em;text-align:right;color:#bbcfbf}
@media(max-width:670px){main{padding:18px 14px}.panel{padding:19px 16px 16px}.transport{flex-wrap:wrap;gap:16px}.options{grid-template-columns:repeat(3,1fr);gap:8px}.options button:last-child{grid-column:span 3}#plot{height:78px}.actions{flex-wrap:wrap;gap:6px}
#caption{min-height:3.2em}.actions button{padding:7px 10px;font-size:14px}#play{min-width:104px}header span:last-child{font-size:10px}#volume{width:min(142px,42vw)}.scene{font-size:24px}#stat{font-size:15px}.sub{font-size:14px}}
@media(max-width:375px){.options button{padding:7px 4px}.actions button{font-size:13px!important;padding:6px}#play{min-width:88px}.actions{width:100%}}

[hidden]{display:none!important}
.modes{display:flex;gap:10px;margin-top:18px}
.modes button{flex:1;font-size:16px;font-weight:650}
#pathChoices{grid-template-columns:repeat(8,1fr);gap:8px}
#pathChoices button{padding-inline:2px}
#ears{display:flex;align-items:center;gap:9px;font-size:12px;color:#b6cec4}
#ears div{flex:1;position:relative;height:6px;background:#55766c}
#balance{width:10px;height:12px;position:absolute;top:-3px;transform:translateX(-50%);background:#ffcf79}
#sequences{gap:6px;margin:8px 0 0}
#sequences button{padding:5px 10px;color:#e6efdf;font-size:13px;min-height:32px;background:none}
#sequences button:hover{background:#2c574e}
#switches{gap:6px 14px}
#switches div{gap:2px}
#switches button{padding-inline:11px}
#switches button.compare{color:#ffda96;border-color:#c8a05a}
#graphic.route{display:grid;grid-template-columns:172px minmax(0,1fr);align-items:center;gap:16px}
#sketch{width:100%;display:block}
#plan{margin:0}.route #plot{height:87px}
#view{font-size:12px;text-align:center;color:#c8decf;line-height:1.3}
#caption{margin-bottom:9px}
@media(max-width:800px){#pathChoices{grid-template-columns:repeat(4,1fr)}}
@media(max-width:670px){.modes button{font-size:15px}#graphic.route{grid-template-columns:132px minmax(0,1fr);gap:10px}
#switches button,#sequences button{font-size:13px;padding:5px 8px}#switches{gap:6px}#caption{font-size:14px}
#pathChoices button{font-size:14px}}
@media(max-width:520px){#graphic.route{grid-template-columns:120px minmax(0,1fr);gap:9px;padding:9px}
.route #legend{display:none}.route #plot{height:67px}.route .scale{font-size:10px}
#view{font-size:11px}#pathChoices{grid-template-columns:repeat(4,1fr);gap:6px}
#pathChoices button{font-size:13px;padding:5px 0}
#switches>div{flex:1 0 100%}#switches button{flex:1}
#switches button.compare{margin-left:5px}
#sequences{display:grid;grid-template-columns:1fr 1fr}
#sequences button{min-height:36px;padding:4px 0}#caption{min-height:4.8em}}
@media(max-width:365px){#pathChoices button{font-size:12px}#switches button,#sequences button{font-size:12px;padding:4px 0}
#graphic.route{grid-template-columns:108px minmax(0,1fr);gap:7px;padding:7px}}
</style>
</head>
<body id="paths"><main>
<header><span class="logo"><svg viewBox="0 0 36 36" aria-hidden="true"><circle cx="18" cy="18" r="17" fill="#1b3934" stroke="#b67b37" stroke-width="2"/><circle cx="18" cy="18" r="10" fill="none" stroke="#48776d"/><circle cx="18" cy="18" r="7" fill="#e8b958"/><circle cx="18" cy="18" r="2" fill="#183a32"/><path d="M5 16a14 14 0 0 1 9-11M31 20a14 14 0 0 1-9 11" stroke="#a0cbbb" stroke-width="2" fill="none"/></svg>云胶唱片</span><span>CLOUDVINYL　__RELEASE__</span></header>
<h1>同一声敲击，不同的空间</h1>
<p class="sub">选一个空间，连听新旧混响。戴上耳机，听声音怎样绕过墙角。 <a style="color:#176451;font-weight:bold" href="隔墙试听.html">对比一至六层石墙 →</a></p>
<nav class="modes" aria-label="试听内容"><button id="roomsMode">十种环境</button><button id="pathsMode">声音路径</button></nav>
<section class="panel" aria-label="试听控制">
<div class="row"><span class="kicker" id="kicker">典藏版 · 新版 100%</span><span id="status" role="status">待播放</span></div>
<div class="row"><h2 class="scene" id="scene"></h2><span id="stat"></span></div>
<p id="caption"></p>
<div class="versions" id="versions">
<div role="group" aria-label="环境版本"><button id="old">试玩版</button><button id="new">新版</button></div>
<div id="strength" role="group" aria-label="音乐厅混响强度"><button id="normal">65%</button><button id="full">100%</button></div>
<button id="compare">新旧连听</button>
</div>
<div class="versions" id="switches" hidden>
<div role="group" aria-label="声学路径追踪"><button id="light">轻量混响</button><button id="trace">路径追踪</button><button id="abTrace" class="compare" aria-label="先听轻量混响再听路径追踪">依次听</button></div>
<div role="group" aria-label="原版定向音频"><button id="plain">立体声</button><button id="hrtf">定向音频</button><button id="abHrtf" class="compare" aria-label="先听立体声再听原版定向音频">依次听</button></div>
</div>
<div class="versions" id="sequences" hidden>
<button id="doors">开门 → 关门 → 石墙</button><button id="roof">石墙 → 矮墙</button><button id="sides">左右门洞连听</button><button id="elbow">转角 → 封路</button>
</div>
<div class="graph" id="graphic">
<figure id="plan" hidden><svg id="sketch" viewBox="0 0 186 117" role="img"></svg><figcaption id="view"></figcaption></figure>
<div><div id="ears" role="img" hidden><span>左</span><div><span id="balance"></span></div><span>右</span></div><div id="legend">声音峰值　·　每格 15 毫秒</div>
<svg id="plot" viewBox="0 0 800 108" preserveAspectRatio="none" aria-label="敲击声随时间衰减的波形" role="img">
<path d="M0 22H800M0 49H800M0 76H800M0 103H800M267 4V103M533 4V103" fill="none" stroke="#2a4d46" stroke-width="1"/>
<g id="bars"></g><path id="needle" d="M0 3V104" stroke="#ffd789" stroke-width="2" opacity="0"/></svg>
<div class="scale"><span>0</span><span>1 s</span><span>2 s</span><span>3 s</span></div></div></div>
<div class="transport"><div class="actions"><button id="play">▶ 听音乐厅</button><button id="dry" aria-pressed="false">听原声</button><button id="stop" disabled>停止</button></div>
<label>音量<input type="range" min="0" max="100" value="45" id="volume"><output id="gain">45%</output></label></div>
</section>
<div class="options" role="group" aria-label="选择试听空间"></div>
<div class="options" id="pathChoices" role="group" aria-label="选择声音路径" hidden></div>
<footer><p>所有样本使用同一声合成敲击。环境对比采用实机测得的参数，由游戏内混响器离线生成单声道片段。十种环境均可听 65% 强度下的新旧区别，音乐厅另有 100% 对照。试玩版样本均与原包输出逐字节核对。</p>
<p>声音路径的 32 段录音来自原版混音器。两名玩家站在同一格，混响强度均为 65%，一人打开游戏定向音频，另一人关闭。每种场景分别录下轻量混响和路径追踪，保留两耳音量和距离衰减。页面选项只切换录音，不会改写游戏设置。</p>
<p>示意图中金色唱片表示声源，薄荷绿标记是听者。实线显示主要声路，虚线表示隔墙或轻量模式下的原始方向。左右标记按录音的两声道能量分布显示。听定向音频时可戴耳机，关闭设备的额外环绕音效。</p>
<p>秒数是用中频能量衰减曲线外推的混响时间，适合比较尾音长短。声卡、方向和距离会影响实际游戏听感。此页只在本地运行，不连接网络。</p></footer>
<noscript>开启浏览器 JavaScript 后可切换试听环境。</noscript>
</main>
<script>
'use strict';
const digest='__SHA__';
const rows=__DATA__;
const el=id=>document.getElementById(id);
const audio=new Audio(), choices=document.querySelector('.options');
const index=key=>rows.findIndex(r=>r.key===key);
const dry=index('personalOff'), hall=index('hall');
const paths=el('pathChoices'),pathRows=rows.filter(r=>r.path&&r.tracing&&!r.hrtf);
let old=false, full=true, next=null, run=0, frame=0, chain=[];
let current='hall', mode='rooms', path='east', trace=true, hrtf=false;
function take(scene,fullPath=trace,directional=hrtf){
  return index(scene+(fullPath?'':'Light')+(directional?'Hrtf':''));
}
function version(previous){return index(current+(previous?'Old':'')+(current==='hall'&&full?'Full':''))}
let selected=version(false);
function gain(){audio.volume=Number(el('volume').value)/100;el('gain').textContent=el('volume').value+'%'}
function sketch(d){
  const over=d.scene==='over',bend=d.scene==='corner'||d.scene==='blockedCorner';
  const X=x=>93-(x-.5)*11,Z=z=>96-(z+4.5)*11;
  const side=z=>25+(z+4.5)*19,Y=y=>100-(y+60)*10.5;
  let tiles='',corners=[];
  const rect=(x,y,w,h,color='#768b7f')=>'<rect x="'+x+'" y="'+y+'" width="'+w+'" height="'+h+'" fill="'+color+'"/>';
  let box,ear;
  if(over){
    box=[side(2.5),Y(-59.5)];ear=[side(-4.5),Y(d.listener[1])];
    tiles=rect(6,Y(-52)-7,174,7)+rect(6,Y(-60),174,6)+rect(side(0),Y(-57),19,Y(-60)-Y(-57));
    if(d.turn)corners=[[side(d.turn[2]),Y(d.turn[1])]];
  }else{
    box=[X(.5),Z(2.5)];ear=[X(d.listener[0]),Z(d.listener[2])];
    if(bend){
      tiles=rect(X(8),Z(1),11*11,110-Z(1));
      if(d.scene==='blockedCorner')tiles+=rect(X(-3),Z(0),4*11,11);
    }else{
      const gap={open:0,closed:0,east:3,west:-3}[d.scene];
      for(let x=-7;x<=7;x++)if(x!==gap)tiles+=rect(X(x+1),Z(1),10.7,11);
      if(d.scene==='closed')tiles+=rect(X(1),Z(.2),11,2.5,'#ca925a');
    }
    if(d.turn){
      const [x,y,z]=d.turn;
      corners=bend?[[X(x),Z(z)]]:[[X(x),Z(1)],[X(x),Z(0)]];
    }
  }
  const dashed=!d.tracing||d.stat==='隔墙';
  const points=[box,...corners,ear].map(p=>p.join(',')).join(' ');
  const pathLine='<polyline points="'+points+'" fill="none" stroke="'+(dashed?'#e5e5cf':'#fbd278')+'" stroke-width="2.5" stroke-linejoin="round"'+(dashed?' stroke-dasharray="5 4"':'')+'/>';
  const reflect=corners.map(([x,y])=>'<circle cx="'+x+'" cy="'+y+'" r="3.2" fill="#fff6d4"/>').join('');
  const disc='<g transform="translate('+box.join(' ')+')"><circle r="9" fill="#182f29" stroke="#f4c166" stroke-width="2"/><circle r="4" fill="#f4c166"/><circle r="1" fill="#132e2a"/></g>';
  const person='<g transform="translate('+ear.join(' ')+') rotate('+(over?90:0)+')"><path d="M-5-6L0-14L5-6ZM-7-4H7V7H-7Z" fill="#91e6be" stroke="#102b2a" stroke-width="1.6"/></g>';
  el('sketch').innerHTML=rect(2,2,182,113,'#1e453d')+tiles+pathLine+reflect+disc+person;
  el('view').textContent=over?'侧视 · 墙高三格':'俯视 · 面朝上方';
  el('sketch').setAttribute('aria-label',el('view').textContent+'，'+d.label+'，'+d.stat);
}
function display(idx){
  const d=rows[idx], stereo=mode==='paths', room=current==='hall';
  el('versions').hidden=stereo;el('strength').hidden=!room;el('sequences').hidden=!stereo;
  el('roomsMode').setAttribute('aria-pressed',String(!stereo));
  el('pathsMode').setAttribute('aria-pressed',String(stereo));
  el('dry').hidden=stereo;choices.hidden=stereo;paths.hidden=!stereo;el('ears').hidden=!stereo;
  el('switches').hidden=el('plan').hidden=!stereo;
  el('graphic').classList.toggle('route',stereo);
  if(stereo){
    sketch(d);
    for(const [id,picked] of Object.entries({trace,light:!trace,hrtf,plain:!hrtf}))
      el(id).setAttribute('aria-pressed',String(picked));
    el('balance').style.left=(100-d.left)+'%';
    el('ears').setAttribute('aria-label','左声道能量 '+d.left+'%，右声道能量 '+(100-d.left)+'%');
  }
  el('kicker').textContent=idx===dry?'原声 · 混响关闭':stereo?(hrtf?'定向音频':'立体声')+' · '+(trace?'路径追踪':'轻量混响'):
      '典藏版 · '+(old?'试玩版':'新版')+' '+(room&&full?'100%':'65%');
  for(const [id,picked] of Object.entries({old,new:!old,normal:!full,full}))
    el(id).setAttribute('aria-pressed',String(picked));
  el('scene').textContent=d.label;el('stat').textContent=d.stat;
  el('caption').textContent=d.description;
  el('bars').innerHTML=d.levels.map((h,i)=>h>0?'<rect x="'+(4*i)+'" width="3" height="'+h+'" y="'+(103-h)+'" fill="'+(i<16?'#f5c275':'#89d6b3')+'"/>':'').join('');
  el('play').textContent='▶ 听'+rows[selected].label;
  el('dry').setAttribute('aria-pressed',String(idx===dry));
  [...choices.children].forEach((b,i)=>b.setAttribute('aria-pressed',String(rows[i].key===current)));
  [...paths.children].forEach((b,i)=>b.setAttribute('aria-pressed',String(pathRows[i].key===path)));
}
function stop(){
  ++run;next=null;chain=[];
  audio.pause();
  cancelAnimationFrame(frame);
  el('needle').setAttribute('opacity','0');
  el('stop').disabled=true;
  el('status').textContent='待播放';
}
function update(){
  el('needle').setAttribute('transform','translate('+(800*audio.currentTime/3)+',0)');
  if(!audio.ended&&!audio.paused)frame=requestAnimationFrame(update);
}
async function play(i,...more){
  stop();
  chain=more;next=chain.length?chain[0]:null;
  if(i!==dry)selected=i;
  if(rows[i].path){
    path=rows[i].scene;trace=rows[i].tracing;hrtf=rows[i].hrtf;
  }else if(i!==dry)old=rows[i].key.includes('Old');
  const session=run;
  display(i);
  const encoded=rows[i].wav+'A'.repeat(rows[i].silence);
  audio.src='data:audio/wav;base64,'+encoded+'='.repeat((4-encoded.length%4)%4);
  el('stop').disabled=false;
  try{
    await audio.play();
    if(session!==run)return;
    el('status').textContent=next===null?'正在试听':mode==='paths'?'连听中':'连听 · 先听试玩版';
    el('needle').setAttribute('opacity','1');
    update();
  }catch(error){
    if(session===run){stop();el('status').textContent='无法播放，请检查浏览器声音设置'}
  }
}
rows.slice(0,dry).forEach((r,i)=>{
  const b=document.createElement('button');
  b.textContent=r.label;b.type='button';
  b.onclick=()=>{current=r.key;play(version(old))};
  choices.appendChild(b);
});
pathRows.forEach(r=>{
  const b=document.createElement('button');b.textContent=r.label;b.type='button';
  b.onclick=()=>play(take(r.key));paths.appendChild(b);
});
function tab(kind){
  stop();mode=kind;selected=kind==='rooms'?version(old):take(path);display(selected);
}
function changeMode(kind){
  history.replaceState(null,'',location.href.split('#')[0]+(kind==='paths'?'#paths':''));
  tab(kind);
}
el('roomsMode').onclick=()=>changeMode('rooms');el('pathsMode').onclick=()=>changeMode('paths');
el('light').onclick=()=>play(take(path,false));
el('trace').onclick=()=>play(take(path,true));
el('plain').onclick=()=>play(take(path,trace,false));
el('hrtf').onclick=()=>play(take(path,trace,true));
el('abTrace').onclick=()=>play(take(path,false),take(path,true));
el('abHrtf').onclick=()=>play(take(path,trace,false),take(path,trace,true));
el('doors').onclick=()=>play(take('open'),take('closed'),take('solid'));
el('roof').onclick=()=>play(take('solid'),take('over'));
el('sides').onclick=()=>play(take('east'),take('west'));
el('elbow').onclick=()=>play(take('corner'),take('blockedCorner'));
el('volume').oninput=gain;
el('play').onclick=()=>play(selected);
el('dry').onclick=()=>play(dry);
el('old').onclick=()=>play(version(true));
el('new').onclick=()=>play(version(false));
el('normal').onclick=()=>{full=false;play(version(old))};
el('full').onclick=()=>{full=true;play(version(old))};
el('compare').onclick=()=>play(version(true),version(false));
el('stop').onclick=stop;
audio.onended=()=>{if(next===null)stop();else play(...chain)};
document.addEventListener('visibilitychange',()=>{if(document.hidden)stop()});
window.addEventListener('hashchange',()=>tab(location.hash==='#paths'?'paths':'rooms'));
gain();display(selected);if(location.hash==='#paths')tab('paths');
</script>
</body></html>
"""

if __name__=='__main__':
    ap=argparse.ArgumentParser()
    ap.add_argument('--prefix',required=True)
    build(ap.parse_args().prefix)
