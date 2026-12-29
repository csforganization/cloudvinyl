"""Build a self-contained comparison from two sets of unscaled OpenAL recordings."""
import argparse, base64, json, wave
from hashlib import sha256
from io import BytesIO
from pathlib import Path
from artifacts import JAR, PROBE, SERVER_JAR, ROOT, VERSION
from qa import digest, WORK
from wall_taps import BASELINE, CASES, FRAMES, RATE


MODES=('plain','hrtf')
# The published pre-fix run used an older server. Pin its entire report,
# including both artifact identities, the synthetic signal and every clip.
PUBLISHED_REPORT='63f0d829515c150ce4121fa413032cae52c83c9519fc4e16d52790ec1c9c227d'


def require(condition, message):
    if not condition:
        raise ValueError(message)


def published_clips(path):
    text=(ROOT/'docs/evidence/baseline/wall-taps-previous.json').read_text(encoding='utf-8')
    require(sha256(text.encode('utf-8')).hexdigest()==PUBLISHED_REPORT, 'Unexpected published baseline report')
    old=json.loads(text)
    # Read the JSON literal only. Never execute the page or reuse its "new" rows.
    page=path.read_text(encoding='utf-8')
    marker='const rows='
    require(page.count(marker)==1 and f'<code>{BASELINE}</code>' in page, 'Unrecognized wall demo')
    rows,end=json.JSONDecoder().raw_decode(page,page.index(marker)+len(marker))
    require(isinstance(rows,list) and page[end:end+1]==';', 'Malformed wall demo rows')
    clips={}
    for row in rows:
        if row['version']!='old':continue
        key=mode,scene=row['mode'],row['scene']
        require(mode in MODES and scene in CASES and key not in clips, f'Unexpected or repeated old clip {key}')
        ref=old['clips'][mode][scene]
        require((row['db'],row['peak'])==(ref['deltaDb'],ref['peak']), f'Unexpected old levels {key}')
        clips[key]=base64.b64decode(row['wav'],validate=True)
    require(len(clips)==len(MODES)*len(CASES), 'Incomplete published baseline')
    return old,clips


def checked_wav(payload, row, label):
    require(sha256(payload).hexdigest()==row['sha256'], f'WAV digest mismatch: {label}')
    with wave.open(BytesIO(payload),'rb') as w:
        params=(w.getframerate(),w.getnchannels(),w.getsampwidth(),w.getnframes(),w.getcomptype())
        require(params==(RATE,2,2,FRAMES,'NONE') and row['frames']==FRAMES, f'Unexpected WAV format: {label}')
        require(len(w.readframes(FRAMES))==FRAMES*4, f'Truncated WAV: {label}')
    return base64.b64encode(payload).decode('ascii')


def build(prefix, reference=None, work=WORK, *, published=None):
    require((reference is None)!=(published is None), 'Select exactly one baseline source')
    rows=[]
    name=prefix+'walltaps'
    new=json.loads((work/(name+'.json')).read_text(encoding='utf-8'))
    require(new['instance']==name and new['result']=='pass', 'Expected a successful run for this prefix')
    require(new['sha256']==digest(JAR) and new['serverSha256']==digest(SERVER_JAR), 'Unexpected current build')
    note=''
    if published is None:
        old=json.loads((reference/'originalwalltaps.json').read_text(encoding='utf-8'))
        require(old['serverSha256']==new['serverSha256'], 'Baseline and current servers differ')
    else:
        require(new['testSha256']==digest(PROBE), 'Unexpected current test probe')
        old,embedded=published_clips(published)
        note=('<p>改动前的 14 段录音取自已发布的隔墙试听页，已按历史报告逐段校验。'
              '新版 14 段录音来自本次测试。两次测试使用相同的合成脉冲和房间布局。</p>'
              f'<p>改动前的服务端 SHA-256<br><code>{old["serverSha256"]}</code></p>'
              f'<p>新版服务端 SHA-256<br><code>{new["serverSha256"]}</code></p>')
    require(old['sha256']==BASELINE and old['result']=='baseline', 'Unexpected baseline build')
    require(new['sampleRate']==RATE, 'Unexpected sample rate')
    for field in ('sourceSha256','signalSha256','geometry','strength','sampleRate','requests'):
        require(old[field]==new[field], f'Unmatched comparison field: {field}')
    for tag,doc,folder in [('old',old,reference),('new',new,work)]:
        require(set(doc['clips'])==set(MODES), f'Unexpected {tag} listening modes')
        for mode in MODES:
            require(set(doc['clips'][mode])==set(CASES), f'Unexpected {tag} {mode} scenes')
            for scene in CASES:
                row=doc['clips'][mode][scene]
                if tag=='old' and published is not None:
                    payload=embedded[mode,scene]
                else:
                    path=folder/(doc['instance']+'clips')/(scene+'-'+mode+'.wav')
                    payload=path.read_bytes()
                rows.append(dict(scene=scene,mode=mode,version=tag,db=row['deltaDb'],peak=row['peak'],
                                 wav=checked_wav(payload,row,f'{tag} {mode} {scene}')))
    page=PAGE.replace('__VERSION__',VERSION.partition('+')[0]).replace('__BASE__',BASELINE)
    page=page.replace('__ARCHIVE_NOTE__',note)
    page=page.replace('__CURRENT__',new['sha256']).replace('__ROWS__',json.dumps(rows,separators=(',',':')))
    output=ROOT/'docs/隔墙试听.html'
    tmp=output.with_suffix('.html.tmp')
    tmp.write_text(page,encoding='utf-8')
    tmp.replace(output)
    print('Wrote',output.name,len(rows),'unscaled stereo WAVs',output.stat().st_size,'bytes')


PAGE=r'''<!doctype html>
<html lang="zh-CN"><head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; media-src data:; img-src data:; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'none'">
<title>云胶唱片 · 隔墙试听</title>
<style>
:root{color-scheme:light;--ink:#173a34;--light:#fffcf3;--green:#126354;--leaf:#2e7661;--gold:#ae6b24;--line:#d8c9aa;--muted:#635c4e}
*{box-sizing:border-box}body{margin:0;font-family:"Noto Sans CJK SC","Microsoft Yahei",system-ui,sans-serif;background:#f5eedf;color:var(--ink);line-height:1.55}
main{width:min(1020px,93vw);margin:auto;padding:26px 0 32px}header,nav,.row,.control,.volume,.pair,.brand,.status,.split{display:flex;align-items:center;gap:12px}header,.row,.control,.split{justify-content:space-between}
header{border-bottom:1px solid var(--line);padding-bottom:15px}.brand{font-weight:750;font-size:19px;letter-spacing:.07em}.badge{width:35px;height:35px;border-radius:50%;background:radial-gradient(circle,#133a32 0 7%,#e5b359 8% 28%,#173a34 29% 42%,#4b7664 43% 47%,#173a34 48% 63%,#bd8742 64% 68%,#173a34 69%)}
nav{font-size:14px;gap:18px}a{color:var(--green);text-decoration-thickness:1px;text-underline-offset:4px}nav strong{font-weight:700;border-bottom:2px solid #bc7b2c}h1,h2,p,figure{margin:0}h1{font-size:clamp(27px,4.2vw,42px);letter-spacing:-.025em;line-height:1.25}
.intro{padding:26px 0 20px;align-items:flex-end}.intro p{margin-top:8px;color:var(--muted);font-size:15px}.modes{display:flex;flex-shrink:0;padding:4px;background:#e7ddc7;border-radius:10px;gap:4px}
button,input{font:inherit;color:inherit}button{background:transparent;cursor:pointer;border:1px solid transparent;border-radius:8px;padding:9px 15px;font-size:15px;font-weight:650;transition:background .1s,border-color .1s}button:disabled{cursor:default;opacity:.56}
button:focus-visible,input:focus-visible,a:focus-visible{outline:3px solid #c2832f;outline-offset:3px}button:hover:not(:disabled){border-color:var(--leaf)}button:active:not(:disabled){transform:translateY(1px)}.modes button{padding:7px 14px;font-size:14px}.modes [aria-pressed=true]{color:#fff;background:var(--ink)}
.panel{border-radius:18px;background:var(--light);border:1px solid var(--line);box-shadow:0 5px 0 #e7dcc5;padding:22px}
.layout{display:grid;grid-template-columns:308px minmax(0,1fr);gap:26px;align-items:stretch}.map{background:#173d37;display:flex;flex-direction:column;border-radius:11px;padding:16px;color:#fff4d6;justify-content:space-between}
figcaption,.caption{font-size:13px;letter-spacing:.04em}.map figcaption{color:#f4ebcf}.map svg{width:100%;height:235px;display:block;margin:6px 0}
.key{font-size:12px;color:#eadfbd;text-align:center}.key i{display:inline-block;width:9px;height:9px;margin-left:10px;margin-right:4px;border-radius:2px}.key i:first-child{margin-left:0}
.detail{display:flex;flex-direction:column;justify-content:center;gap:12px;min-width:0}.caption{font-weight:650;color:var(--green)}.number,output,small,code,.pill{font-family:ui-monospace,"Cascadia Mono",monospace;font-variant-numeric:tabular-nums}
.number{font-size:12px;color:#9c5922;letter-spacing:.08em}h2{font-size:26px}.desc{color:#4f5749;min-height:3.1em;font-size:15px}.pair{display:grid;grid-template-columns:1fr 1fr;gap:10px}
.card{display:grid;grid-template-columns:1fr auto;align-items:center;text-align:left;border-color:#d4c7ac;background:#f8f0df;border-radius:12px;padding:13px 15px;color:#80501e;gap:5px}
#new{background:#e9f2e7;border-color:#bdcfb9;color:#185849}.card[aria-pressed=true]{box-shadow:inset 0 0 0 2px currentColor}
.card .value{font-size:clamp(21px,2.5vw,30px);font-weight:750;font-variant-numeric:tabular-nums;line-height:1.3}.unit{font-size:14px;margin-left:4px;font-weight:500}.triangle{background:currentColor;height:29px;width:29px;border-radius:50%;display:grid;place-items:center;grid-row:span 2}.triangle:before{content:"";border:5px solid transparent;border-left:8px solid white;margin-left:7px}
.control{flex-wrap:wrap;gap:10px}.transport,.volume{display:flex;align-items:center;gap:8px}#compare{color:white;background:var(--green);min-width:134px}#compare:hover{background:#104e42}#stop{border-color:#bfb399}input[type=range]{cursor:pointer;accent-color:var(--green);width:115px;margin:0}.volume{font-size:14px}output{min-width:39px;font-size:14px;text-align:right}
.status{font-size:13px;color:var(--muted);min-height:22px}.bar{height:5px;flex:1;background:#e5dcc8;border-radius:6px;overflow:hidden}.bar div{height:100%;width:0;background:var(--green)}#state{min-width:80px}.tip{margin-top:19px;font-size:14px;color:#785122;background:#f7e6c0;border-radius:8px;padding:10px 15px}
#choices{display:grid;grid-template-columns:repeat(7,1fr);gap:8px;margin-top:12px}.choice{border-color:#d9cfb5;background:#fffaf0;padding:10px 8px;display:grid;gap:6px;text-align:center;justify-content:stretch;min-width:0;font-size:14px}.choice[aria-pressed=true]{border-color:var(--green);background:#e9f2e7;box-shadow:inset 0 0 0 1px var(--green)}
.meter{display:flex;flex-direction:column;gap:4px;width:100%;border-left:1px solid #c5b99e;border-right:1px solid #c5b99e;background:linear-gradient(90deg,transparent 49%,#e2d9c5 49%,#e2d9c5 51%,transparent 51%)}
.meter i{height:6px;background:#c58940;border-radius:0 2px 2px 0}.meter i+i{background:var(--leaf)}.choice small{font-size:12px;color:var(--green);font-weight:600}.section{margin-top:24px}.section h2{font-size:18px}.legend{font-size:13px;color:var(--muted)}.legend b{color:#8c541b}.legend strong{color:var(--green)}details{margin:21px 0 15px;border-top:1px solid var(--line);padding-top:15px;color:#645947;font-size:14px}summary{cursor:pointer;color:var(--ink);font-weight:650}details p{margin:.65em 0}code{font-size:12px;word-break:break-all}footer{font-size:13px;color:var(--muted)}footer span{letter-spacing:.06em}
@media(max-width:850px){.layout{grid-template-columns:236px minmax(0,1fr);gap:16px}.map{padding:12px}.panel{padding:15px}.intro{align-items:flex-start;flex-direction:column}.card{padding:10px}#choices{grid-template-columns:repeat(4,1fr)}.volume input{width:92px}.map svg{height:210px}}
@media(max-width:690px){main{padding-top:15px}.brand{font-size:16px;gap:7px}.badge{width:27px;height:27px}nav{font-size:13px;gap:11px}header{padding-bottom:12px}.intro{padding:17px 0 12px}.intro p{font-size:14px}.intro .modes{align-self:stretch}.modes button{flex:1;padding:6px}.layout{grid-template-columns:1fr;gap:13px}.map{display:grid;grid-template-columns:1fr 140px;grid-template-rows:1fr 1fr;align-items:center;padding:8px 12px}.map figcaption{flex-direction:column;gap:3px;align-items:flex-start}.map svg{grid-area:1/2/3/3;height:133px;margin:0}.key{display:grid;grid-template-columns:13px auto;align-items:center;text-align:left;gap:1px}.key i{margin:0}.panel{padding:12px}.detail{gap:10px}.desc{min-height:0;font-size:14px}.tip{margin-top:13px;font-size:13px;padding:8px 10px}.control,.volume{width:100%}.transport{width:100%}#compare{flex:1}.volume input{flex:1;min-width:0}.card{display:block;position:relative;padding:10px}.card .value{display:block}.triangle{position:absolute;top:12px;right:10px;width:19px;height:19px}.triangle:before{border-width:4px;border-left-width:6px;margin-left:5px}.section{flex-direction:column;align-items:start;gap:4px;margin-top:18px}.choice{padding:8px 3px}#choices{gap:6px}.choice small{font-size:11px}.number{font-size:11px}h2{font-size:22px}}
@media(max-width:370px){.map{grid-template-columns:1fr 110px}.map svg{height:115px}#choices{grid-template-columns:repeat(3,1fr)}.pill{font-size:12px}.card .value{font-size:19px}.unit{font-size:12px}.status{font-size:12px}.legend{font-size:12px}.volume{gap:5px}nav{gap:8px;font-size:12px}.brand{font-size:15px}.caption{font-size:12px}.triangle{right:7px}}
</style></head>
<body><main>
<header><div class="brand"><div class="badge" aria-hidden="true"></div>云胶唱片</div><nav><a href="环境试听.html">环境试听</a><strong>隔墙试听</strong></nav></header>
<div class="split intro"><div><h1>石墙能挡住多少声音</h1><p>固定同一台唱片机和听音位置，听石墙、门洞和侧向绕行的区别。</p></div>
<div class="modes" role="group" aria-label="游戏音频模式"><button id="plain" aria-pressed="true">普通立体声</button><button id="hrtf" aria-pressed="false">原版定向音频</button></div></div>
<section class="panel" aria-label="播放与比较">
<div class="layout"><figure class="map"><figcaption class="row"><b>房间俯视图</b><span class="pill">相距 11 格</span></figcaption>
<svg id="plan" role="img" viewBox="-2 -2 208 232"></svg>
<div class="key"><i style="background:#f0c572"></i>唱片机<i style="background:#80e5ca"></i>听者<i style="background:#a4b1b4"></i>石墙</div></figure>
<div class="detail"><div><div class="row"><span class="caption">典藏版 · 混响 65%</span><span class="number" id="index"></span></div><h2 id="title"></h2></div>
<p class="desc" id="desc"></p>
<div class="pair"><button class="card" id="old"><span>改动前</span><i class="triangle"></i><span class="value"></span></button>
<button class="card" id="new"><span>新版</span><i class="triangle"></i><span class="value"></span></button></div>
<div class="control"><div class="transport"><button id="compare">先旧后新</button><button id="stop" disabled>停止</button></div>
<label class="volume" for="volume">统一音量<input id="volume" type="range" min="0" max="100" value="65"><output id="vol">65%</output></label></div>
<div class="status"><span id="state" role="status">待播放</span><div class="bar"><div id="progress"></div></div><span id="seconds" class="pill">0.0 / 3.5 s</span></div></div></div>
<p class="tip">请先用「无遮挡」调好音量。新版六层石墙后的声音极轻，保持音量不变，避免切回无遮挡时过响。</p>
<div class="row section"><h2>切换墙体</h2><span class="legend"><b>上条 改动前</b>　<strong>下条 新版</strong>　范围 −60 到 0 dB</span></div>
<div id="choices" role="group" aria-label="七种布局"></div>
</section>
<details><summary>录音方法与版本</summary>
<p>两个隔离客户端在同一位置听 48 kHz 合成噪声脉冲，一个使用普通立体声，另一个开启原版定向音频。选用对应客户端的双声道 OpenAL 实录，建议戴耳机试听。所有录音共用一根音量滑杆，未单独放大、限幅或归一化。</p>
<p>上方的分贝数取自 0.20 至 0.95 秒的双声道均方根电平，相对于各自版本、各自模式下的无遮挡录音。下方各场景标注新版的变化量。脉冲偏低频，和测试报告中宽带白噪声的结果不同。</p>
<p>房间内部为 17 × 19 格，高 8 格。图中每个方格对应一个方块，路线仅标出主要传播方向。唱片机与玩家水平相距 11 格，耳朵比唱片机中心高 1.12 格。</p>
<p>改动前的客户端 SHA-256<br><code>__BASE__</code></p><p>新版客户端 SHA-256<br><code>__CURRENT__</code></p>__ARCHIVE_NOTE__</details>
<footer class="row"><span>CLOUDVINYL　__VERSION__</span>28 段离线录音</footer>
<noscript>请开启 JavaScript 播放内嵌录音。</noscript>
</main>
<script>
const rows=__ROWS__;
const scenes=[
  ['air','无遮挡','无遮挡','这里没有石墙。先听两版的原始响度，再选择下方的墙体。',0],
  ['stone1','一层','一层石墙','石墙横跨整个房间，封到天花板。留意沙沙声的高频和声音停止后的尾音。',1],
  ['stone2','两层','两层石墙','第二层紧贴第一层，厚度沿直达路径累加。注意声音的亮度和音量如何变化。',2],
  ['stone3','三层','三层石墙','厚度增加到三格，穿墙声以低频为主。连听两版，比较高频的损失。',3],
  ['stone6','六层','六层石墙','房间完全隔开。新版仍有极轻的低频透过，普通环境里可能听不见。',6],
  ['bore','正面打通','六层石墙 · 正面打通','在同一面六层石墙上打通一格宽、三格高的直通道。声音沿通道直接到达。',6],
  ['side','侧门','一层石墙 · 侧门','门洞在听者左前方，离中心线三格。戴上耳机，听声音从门洞方向绕过来。',1]
];
const el=id=>document.getElementById(id),choices=el('choices'),audio=new Audio();
let index=0,mode='plain',active='',queued=false,serial=0;
const nameOf=version=>version==='old'?'改动前':'新版';
const row=(version,i=index)=>rows.find(v=>v.scene===scenes[i][0]&&v.mode===mode&&v.version===version);
const fmt=db=>(db>0?'+':'')+db.toFixed(1).replace('-','−');
const meter=db=>Math.min(100,Math.max(0,(db+60)/.6)).toFixed(3);
function sketch(){
 const [key,,title,,depth]=scenes[index],plan=el('plan');
 plan.setAttribute('aria-label',title+'，上方是唱片机，下方是听者');
 let svg='<defs><pattern id="grid" width="12" height="12" patternUnits="userSpaceOnUse"><path d="M12 0H0V12" stroke="#50736a" stroke-width=".8" fill="none"/></pattern>'+
  '<pattern id="stone" width="12" height="12" patternUnits="userSpaceOnUse"><rect width="11.25" height="11.25" rx=".9" fill="#91a4a4"/><path d="M1 9.8V.9H10" stroke="#c5cebc" fill="none"/><path d="M4 9H10V5" stroke="#687d7f" fill="none"/></pattern></defs>'+
  '<rect width="204" height="228" rx="2" stroke="#b68a52" stroke-width="3" fill="url(#grid)"/>';
 if(depth){
   svg+='<rect x="0" y="84" width="204" height="'+12*depth+'" fill="url(#stone)"/>';
   if(key==='bore'||key==='side')svg+='<rect x="'+(key==='bore'?96:60)+'" y="84" width="12" height="'+12*depth+'" fill="#204b43"/>';
 }
 let sealed=key.startsWith('stone');
 let path=key==='side'?'102,66 66,85 66,96 102,198':'102,66 102,198';
 svg+='<polyline points="'+path+'" stroke="'+(sealed?'#ffc277':'#8fefd1')+'" fill="none" stroke-width="2.7" stroke-linecap="round" '+(sealed?'stroke-dasharray="4 6"':'')+'/>';
 if(sealed)svg+='<rect x="122" y="'+(84+depth*6-9)+'" width="47" height="18" rx="4" fill="#143732"/><text x="145" y="'+(84+depth*6+4)+'" text-anchor="middle" font-size="11" fill="#fdf0d1">'+depth+' 格厚</text>';
 svg+='<g transform="translate(102 66)"><rect x="-12" y="-12" width="24" height="24" rx="4" fill="#f0c572"/><circle r="9" fill="#26382f"/><circle r="3.5" fill="#e7b462"/><path d="M-6 -1Q-6 -5 -1 -6" stroke="#f9e8ac" fill="none"/></g>'+
 '<g transform="translate(102 198)" fill="#80e5ca"><circle r="5"/><path d="M-10 0a10 10 0 0 1 20 0" stroke="#80e5ca" stroke-width="3" fill="none"/><rect x="-12" y="-2" width="5" height="10" rx="2"/><rect x="7" y="-2" width="5" height="10" rx="2"/></g>';
 plan.innerHTML=svg;
}
function draw(){
 const [key,,title,desc]=scenes[index];
 el('title').textContent=title;
 el('desc').textContent=desc;
 el('index').textContent='0'+(index+1)+' / 07';
 for(const modeId of ['plain','hrtf'])el(modeId).setAttribute('aria-pressed',modeId===mode);
 for(const version of ['old','new']){
   const rec=row(version);
   const btn=el(version);
   btn.querySelector('.value').innerHTML=fmt(rec.db)+'<span class="unit">dB</span>';
   btn.setAttribute('aria-label','播放'+nameOf(version)+'，'+title+'，相对无遮挡 '+fmt(rec.db)+' 分贝');
 }
 scenes.forEach((item,i)=>{
   const button=choices.children[i],a=row('old',i).db,b=row('new',i).db;
   button.setAttribute('aria-pressed',i===index);
   button.setAttribute('aria-label',item[2]+'，改动前 '+fmt(a)+' 分贝，新版 '+fmt(b)+' 分贝');
   button.innerHTML='<span>'+item[1]+'</span><span class="meter"><i style="width:'+meter(a)+'%"></i><i style="width:'+meter(b)+'%"></i></span><small>'+fmt(b)+' dB</small>';
 });
 sketch();
}
function playback(){
 el('progress').style.width=(Math.min(1,audio.currentTime/3.5)*100)+'%';
 el('seconds').textContent=audio.currentTime.toFixed(1)+' / 3.5 s';
}
function mark(text){
 el('state').textContent=text;
 el('stop').disabled=!active;
 for(const k of ['old','new'])el(k).setAttribute('aria-pressed',k===active);
 el('compare').textContent=queued?'连听中 1 / 2':'先旧后新';
}
function stop(text='已停止'){
 ++serial;queued=false;active='';audio.pause();audio.currentTime=0;
 mark(text);playback();
}
function play(version,chain=false,last=false){
 stop('正在载入');
 const token=serial;active=version;queued=chain;
 audio.src='data:audio/wav;base64,'+row(version).wav;
 mark((chain?'1 / 2 · ':last?'2 / 2 · ':'正在播放 · ')+nameOf(version));
 audio.play().catch(()=>{if(serial===token)stop('无法播放，请重试')});
}
audio.onended=()=>{if(queued)play('new',false,true);else stop('播放完成')};
audio.ontimeupdate=playback;
for(const tag of ['old','new'])el(tag).onclick=()=>play(tag);
el('compare').onclick=()=>play('old',true);
el('stop').onclick=()=>stop();
for(const id of ['plain','hrtf'])el(id).onclick=()=>{
 if(mode===id)return;
 stop('待播放');mode=id;draw();
};
el('volume').oninput=()=>{audio.volume=Number(el('volume').value)/100;el('vol').value=el('volume').value+'%'};
el('volume').oninput();
scenes.forEach((scene,i)=>{
 const choice=document.createElement('button');choice.className='choice';
 choice.onclick=()=>{stop('待播放');index=i;draw()};
 choices.append(choice);
});
document.addEventListener('keydown',e=>{if(e.key==='Escape')stop()});
document.addEventListener('visibilitychange',()=>{if(document.hidden && active)stop()});
draw();mark('待播放');
</script></body></html>'''

if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--work',type=Path,default=WORK)
    ap.add_argument('--prefix',required=True)
    sources=ap.add_mutually_exclusive_group(required=True)
    sources.add_argument('--wall-baseline',type=Path,help='Original work directory with report and WAVs')
    sources.add_argument('--published-baseline',nargs='?',type=Path,metavar='HTML',const=ROOT/'docs/隔墙试听.html',
                         help='Reuse only the 14 verified old WAVs from a local published page (default: docs/隔墙试听.html)')
    args=ap.parse_args()
    build(args.prefix,args.wall_baseline,args.work,published=args.published_baseline)
