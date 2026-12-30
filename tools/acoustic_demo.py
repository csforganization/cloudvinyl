"""Generate a portable, offline A/B comparison of the real game mixer taps."""
import argparse
import base64
import html
import io
import json
import math
import statistics
import wave
from hashlib import sha256
from pathlib import Path

import numpy as np
from qa import WORK

SCENES = [
    ('low', '低墙庭院', '2 格石墙', '墙刚高过耳朵，声音容易越过墙顶。留意敲击后很快安静下来的部分。'),
    ('high', '高墙庭院', '12 格石墙', '只把四面石墙加高。声音在墙间多次反射，敲击之后会留下更长的余音。'),
    ('alley', '街巷', '两端敞开', '两侧是 9 格高的平行石墙，前后没有墙。对比侧墙反射和两端开口对余音的影响。'),
    ('shelter', '雨棚', '只有顶棚', '四周没有墙。声音可以从地板和顶棚反射回来，也能从侧面散出去。'),
]


def data(report, recordings):
    if report['result'] != 'pass':
        raise ValueError('Cannot publish recordings from an unfinished test')
    result = []
    for key, title, shape, note in SCENES:
        clips = []
        for mode, weight in [('fixed', 0), ('adaptive', 65)]:
            sample = report['samples'][key+'-'+mode]
            signal = recordings[key+'-'+mode]
            settings=sample['settings']
            if sha256(signal).hexdigest() != sample['audio']['sha256'] or settings['adaptation'] != weight:
                raise ValueError('Audio or setting mismatch in '+key+'-'+mode)
            if [settings[k] for k in ('rays','bounces','range')] != [24,3,50]:
                raise ValueError('Listening samples must use medium sampling')
            with wave.open(io.BytesIO(signal), 'rb') as audio:
                if audio.getparams()[:4] != (2, 2, 48000, 144000):
                    raise ValueError('Unexpected stereo sample format')
                pcm = np.frombuffer(audio.readframes(144000), dtype='<i2').astype(float)
            # 20 ms peak bins, common -90 to 0 dBFS scale. Only the picture
            # uses a logarithm. Embed the exact in-game recordings unchanged.
            peaks = np.abs(pcm.reshape(150, -1)).max(axis=1)
            bars = np.clip(90+20*np.log10(np.maximum(peaks, .001)/32768), 0, 90)
            if peaks.max() != sample['audio']['peak'] or peaks.max() >= 32767:
                raise ValueError('Unexpected peak level')
            clips.append(dict(decay=round(sample['room']['decaySec'], 2), bars=bars.round().astype(int).tolist(),
                              wave=base64.b64encode(signal).decode('ascii')))
        result.append(dict(key=key, title=title, shape=shape, note=note, clips=clips))
    # The chart uses the same three timed passes for both series. Never
    # infer a tick cost from the audio clip or the number of rays.
    costs=[]
    for key,label in [('ECO','节能'),('LOW','低'),('MEDIUM','中'),('HIGH','高'),('ULTRA','极致')]:
        row=dict(label=label)
        for voices in ('1','7'):
            runs=report['timings'][voices][key]
            if len(runs)!=3 or any(r['maxReads']>2048 or r['ticks']<35 for r in runs):
                raise ValueError('Incomplete sampling runs for '+key)
            row[voices]=[statistics.median(r[k] for r in runs) for k in ('meanUs','p95Us')]
            row[voices].append(statistics.median(r['sumReads']/r['ticks'] for r in runs))
            if not all(math.isfinite(v) and v>=0 for v in row[voices]):
                raise ValueError('Invalid timing for '+key)
        costs.append(row)
    host=report.get('environment',{})
    labels=[host.get('cpu'),host.get('system'),host.get('graphics'),' '.join(host.get('jvm',[]))]
    description=' · '.join(s for s in labels if s)
    return result,costs,description


HTML = r"""<!doctype html>
<html lang="zh-CN">
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; media-src data:">
<title>听见空间 · 云胶唱片</title>
<style>
:root{color-scheme:light;--ink:#142f30;--text:#244345;--paper:#fffaf0;--line:#d9d4c1;--green:#166457;--gold:#ffce73}
*{box-sizing:border-box}
body{margin:0;background:#f2eddc;color:var(--ink);font:16px/1.65 system-ui,"Noto Sans CJK SC","Microsoft YaHei",sans-serif}
button,input{font:inherit;accent-color:var(--green)}
button{color:inherit;border:1px solid var(--line);background:var(--paper);cursor:pointer;border-radius:7px;min-height:44px;padding:9px 15px;font-weight:650}
button:hover:enabled{border-color:var(--green);box-shadow:0 2px 0 #1b574932}
button:focus-visible,input:focus-visible{outline:3px solid #cb6b18;outline-offset:3px}
button:disabled{cursor:default;opacity:.54}
header{background:var(--ink);color:#fff9e3;border-bottom:4px solid #d19a56}
header div,main{width:min(1020px,92%);margin:auto}
header div{display:flex;align-items:center;gap:14px;padding:16px 0;font-weight:660;letter-spacing:.08em}
header span{color:#c2ddcc;font-size:13px;font-weight:500;letter-spacing:.03em;margin-left:auto}
.disc{display:block;width:31px;height:31px;border:2px solid var(--gold);border-radius:50%;background:radial-gradient(circle,#172f30 6%,var(--gold) 8% 28%,#163b39 30% 45%,#48877d 46% 52%,#163b39 53%)}
main{padding:28px 0 40px}
h1,h2,p{margin:0}
h1{font-size:clamp(27px,3.7vw,40px);line-height:1.35;letter-spacing:-.02em}
p{color:#50605a}
.intro{margin:8px 0 23px}
#choices{display:grid;grid-template-columns:repeat(4,1fr);gap:10px}
#choices button{display:flex;align-items:center;gap:12px;text-align:left;padding:14px 16px}
#choices button[aria-pressed=true]{color:#fffaf1;background:#1b504b;border-color:#1b504b}
#choices small{display:block;font-size:13px;font-weight:500;opacity:.82}
#choices svg{width:53px;flex:none;fill:currentColor}
#choices circle{fill:#c4892f}
#choices [aria-pressed=true] circle{fill:var(--gold)}
#scene{padding:18px 2px;display:flex;align-items:center;justify-content:space-between;gap:20px}
#scene p{font-size:15px;max-width:670px;color:var(--text)}
#yards{font-size:14px;white-space:nowrap}
#deck{background:var(--paper);border:1px solid #cfcbb5;border-radius:12px;box-shadow:0 4px 0 #143b3110;overflow:hidden}
.tools{display:flex;align-items:center;gap:12px;flex-wrap:wrap;padding:17px 22px;border-bottom:1px solid var(--line)}
#compare{color:white;background:var(--green);border-color:var(--green)}
#state{font-size:14px;color:var(--green);margin-right:auto}
label{display:flex;gap:9px;align-items:center;font-size:14px}
input{width:115px}output{min-width:40px;text-align:right}
output,.duration,#state{font-variant-numeric:tabular-nums}
.take{--color:#966026;display:grid;grid-template-columns:208px minmax(0,1fr);align-items:center;padding:20px 22px 14px;gap:25px}
.take+.take{--color:var(--green);border-top:1px solid var(--line)}
.take.active{background:#fbf0db}.take+.take.active{background:#e6f2e7}
.take button{width:100%;display:flex;align-items:center;gap:10px;border-color:currentColor;background:transparent;color:var(--color)}
.take button[aria-pressed=true]{background:var(--color);color:white}
.play{font-size:13px}
.duration{display:flex;align-items:baseline;justify-content:space-between;margin:6px 0;color:#56645a;font-size:14px}
.duration b{font-size:22px;color:var(--ink)}
.plot{position:relative;background:repeating-linear-gradient(90deg,#b9b9a56b 0 1px,transparent 1px 33.3333%),linear-gradient(0deg,#b9b9a580 0 1px,transparent 1px)}
.plot svg{display:block;width:100%;height:81px;fill:var(--color)}
.head{display:none;position:absolute;top:0;bottom:0;border-left:2px solid #c74123;left:0}
.active .head{display:block}
.ticks{display:flex;justify-content:space-between;font-size:12px;color:#54625d;margin-top:3px}
footer{font-size:13px;margin:19px 2px 0;line-height:1.8}footer p+p{margin-top:6px}
.cost{margin-top:22px;border-top:1px solid #cfcbb5;padding-top:19px}
.cost>div{display:flex;align-items:center;gap:6px;flex-wrap:wrap}
.cost h2{font-size:20px;margin-right:auto}
.cost button{font-size:14px;min-height:36px;padding:5px 14px}
.cost [aria-pressed=true]{background:var(--green);color:white;border-color:var(--green)}
.cost p{font-size:14px;margin-top:7px;overflow-wrap:anywhere}
.cost table{width:100%;border-collapse:collapse;margin-top:12px;table-layout:fixed;font-size:15px;font-variant-numeric:tabular-nums;background:var(--paper)}
.cost th,.cost td{border-bottom:1px solid #e4dfcf;padding:7px 12px;text-align:right}
.cost th:first-child{text-align:left;width:16%}
.cost th:nth-last-child(-n+3){width:16%}
.cost td.meter{padding:0 6px}
.meter i{display:block;height:11px;background:#bbdfca;position:relative}
.meter i b{display:block;height:100%;background:#186856}
.cost thead{background:#e2e8d8}
@media(max-width:600px){.cost h2{font-size:17px}.cost td,.cost th{padding:7px 4px;font-size:13px}.cost th:first-child{width:14%}.cost th:nth-last-child(-n+3){width:19%}.cost button{padding:5px 11px}.cost p{font-size:13px}}
@media(max-width:830px){#choices button{gap:9px;padding:10px}#choices svg{width:38px}.take{grid-template-columns:192px minmax(0,1fr);gap:16px}}
@media(max-width:700px){#choices{grid-template-columns:1fr 1fr}main{padding-top:20px}#scene{display:block;padding:12px 0}#yards{margin-top:12px;width:100%}.tools{padding:14px;gap:8px}#state{order:4;flex:1 1 100%}label{margin-left:auto}input{width:90px}.take{grid-template-columns:1fr;padding:15px;gap:10px}.take>div:first-child{display:flex;gap:14px;align-items:center;justify-content:space-between}.take button{width:auto;flex:auto;justify-content:center}.duration{display:block;text-align:right;line-height:1.2;white-space:nowrap;margin:0;font-size:12px}.duration b{display:block;font-size:19px}.plot svg{height:63px}header span{font-size:11px}header div{gap:9px}}
@media(max-width:485px){label{width:100%;justify-content:space-between}input{flex:1}#compare{flex:1}main{width:94%}.intro{font-size:14px;margin-bottom:14px}#choices{gap:6px}#choices button{font-size:15px}#choices svg{width:33px}#choices small{font-size:12px}header span{letter-spacing:0}header div{font-size:14px}.take button{padding:8px;font-size:14px}}
</style>
<header><div><i class="disc"></i>云胶唱片<span>离线试听　48 kHz · 双声道</span></div></header>
<main>
<h1>听见空间的变化</h1>
<p class="intro">同一声敲击，四种建筑。先听低墙和高墙，再试试关闭环境适应，听余音还差多少。</p>
<nav id="choices" aria-label="选择建筑"></nav>
<div id="scene"><p id="note"></p><button id="yards">对比低墙与高墙 · 65%</button></div>
<section id="deck" aria-label="声音对照">
<div class="tools">
<button id="compare">▶　连续听 A / B</button><button disabled id="stop">停止</button>
<span id="state" aria-live="polite">准备就绪</span>
<label>音量<input id="volume" type="range" min="0" max="100" value="55"><output id="vol">55%</output></label>
</div>
<div id="tracks"></div>
</section>
<footer>
<p><strong>如何读图</strong>　横轴为录音时间，每格 1 秒。竖条表示每 20 毫秒内的峰值，统一采用 −90 到 0 dBFS 的刻度。预计尾音是游戏混响器的目标衰减时间，实际听感还会受到音量和滤波影响。</p>
<p><strong>录音条件</strong>　使用中档采样和 65% 混响强度，固定唱片机、听者和音量。A、B 都开启声学路径追踪，只改变环境适应比例。每段为 3 秒的游戏实录，保留原始电平。建议佩戴耳机，先以较低音量播放。</p>
</footer>
<section class="cost" aria-label="声学计算耗时">
<div><h2>每刻声学计算耗时</h2><button id="one">1 台</button><button id="seven">7 台</button></div>
<p id="costNote" aria-live="polite"></p>
<table aria-label="各预设的声学采样与寻路耗时、平均方块读取次数">
<thead><tr><th scope="col">预设</th><th aria-label="深绿为均值，浅绿到第 95 百分位"></th><th scope="col">均值</th><th scope="col">P95</th><th scope="col">读块数</th></tr></thead>
<tbody id="costRows"></tbody>
</table>
<p>深绿表示平均耗时，浅绿延伸到 P95，即约 95% 的游戏刻耗时不超过这个数。读块数是平均每刻查询方块的次数。各列分别取三轮的中位数，切换台数时图表刻度不变。</p>
<p>听者在高墙庭院沿同一路线移动。这里只计客户端空间采样和声路计算，解码、混音和渲染另计。每刻最多读取 2048 次方块，耗时目标为 300 微秒，个别游戏刻可能超出。受设备负载和采样时机影响，相邻档位的耗时可能交错。</p>
__HOST__
</section>
__GUIDE__
</main>
<script>
const scenes=__DATA__;
const el=id=>document.getElementById(id), audio=new Audio();
const costs=__COSTS__;
const scale=Math.max(1,...costs.flatMap(r=>[...r[1].slice(0,2),...r[7].slice(0,2)]));
function displayCost(n){
  el('one').setAttribute('aria-pressed',n===1);
  el('seven').setAttribute('aria-pressed',n===7);
  el('costNote').textContent=n+' 台唱片机播放典藏唱片 · 耗时单位为微秒（1000 微秒 = 1 毫秒）';
  el('costRows').replaceChildren();
  for(const row of costs){
    const [mean,p95,reads]=row[n],tr=document.createElement('tr');
    tr.innerHTML='<th scope="row">'+row.label+'</th><td class="meter" aria-hidden="true"><i style="width:'+100*p95/scale+'%"><b style="width:'+100*mean/Math.max(p95,.001)+'%"></b></i></td>'+
      '<td>'+mean.toFixed(1)+'</td><td>'+p95.toFixed(1)+'</td><td>'+reads.toFixed(0)+'</td>';
    el('costRows').append(tr);
  }
}
el('one').onclick=()=>displayCost(1);
el('seven').onclick=()=>displayCost(7);
displayCost(7);
let scene=0, active=-1, queue=[], sequence=0, animation=0;
audio.volume=.55;
const shapes=['M2 28h4v6h36v-6h4v10H2z','M2 6h4v28h36V6h4v32H2z','M4 5h6v33H4zM38 5h6v33h-6z','M2 12h44v4H2zM2 34h44v4H2z'];
scenes.forEach((s,i)=>{
  const btn=document.createElement('button');
  btn.innerHTML='<svg viewBox="0 0 48 42" aria-hidden="true"><path d="'+shapes[i]+'"/><circle cx="23" cy="28" r="3"/></svg><span>'+s.title+'<small>'+s.shape+'</small></span>';
  btn.onclick=()=>{stop();choose(i)};el('choices').append(btn);
});
function choose(i){
  scene=i;
  Array.from(el('choices').children).forEach((b,n)=>b.setAttribute('aria-pressed',i===n));
  el('note').textContent=scenes[i].note;
  el('tracks').replaceChildren();
  scenes[i].clips.forEach((clip,k)=>{
    const row=document.createElement('div');
    row.className='take';
    const bars=clip.bars.map((h,n)=>'<rect x="'+4*n+'" y="'+(90-h)+'" width="3" height="'+h+'"/>').join('');
    row.innerHTML='<div><button aria-pressed="false" id="take'+k+'"><span class="play">▶</span>'+(k?'B　环境适应 65%':'A　环境适应 0%')+'</button><div class="duration">预计尾音<b>'+clip.decay.toFixed(2)+' 秒</b></div></div>'+
      '<div><div class="plot"><svg viewBox="0 0 600 90" preserveAspectRatio="none" aria-hidden="true">'+bars+'</svg><i class="head"></i></div><div class="ticks"><span>0</span><span>1</span><span>2</span><span>3 秒</span></div></div>';
    row.querySelector('button').onclick=()=>play([[scene,k]]);
    el('tracks').append(row);
  });
}
function mark(k){
  active=k;
  Array.from(el('tracks').children).forEach((row,n)=>{
    row.classList.toggle('active',n===k);
    row.querySelector('button').setAttribute('aria-pressed',n===k);
  });
  el('stop').disabled=k<0;
}
function stop(message='准备就绪'){
  sequence++;queue=[];cancelAnimationFrame(animation);
  audio.onended=audio.onerror=null;audio.pause();audio.currentTime=0;
  mark(-1);el('state').textContent=message;
}
function next(){
  if(!queue.length){stop('播放完成');return}
  const [i,k]=queue.shift(),token=++sequence;
  cancelAnimationFrame(animation);
  if(scene!==i)choose(i);
  mark(k);
  el('state').textContent=scenes[i].title+' · '+(k?'B  65%':'A  0%');
  audio.src='data:audio/wav;base64,'+scenes[i].clips[k].wave;
  const failed=()=>{if(token===sequence)stop('无法播放，请在浏览器中打开此文件')};
  audio.onended=()=>{if(token===sequence)next()};
  audio.onerror=failed;
  const cursor=el('tracks').children[k].querySelector('.head');
  function frame(){if(token!==sequence)return;cursor.style.left=Math.min(100,audio.currentTime*100/3)+'%';animation=requestAnimationFrame(frame)}
  audio.play().then(frame).catch(failed);
}
function play(list){stop();queue=list;next()}
el('compare').onclick=()=>play([[scene,0],[scene,1]]);
el('yards').onclick=()=>play([[0,1],[1,1]]);
el('stop').onclick=()=>stop('已停止');
el('volume').oninput=e=>{audio.volume=e.target.value/100;el('vol').textContent=e.target.value+'%'};
document.addEventListener('keydown',e=>{if(e.key==='Escape')stop('已停止')});
choose(0);
</script>
</html>
"""


def render(report, recordings, handbook=False):
    samples,costs,host = data(report, recordings)
    page=HTML.replace('__COSTS__',json.dumps(costs,ensure_ascii=False))
    page=page.replace('__HOST__','<p><strong>测试环境</strong>　'+html.escape(host)+'</p>' if host else '')
    guide='<p><a href="index.html#acoustics-help">返回手册 · 调整声学参数</a></p>'
    page=page.replace('__GUIDE__',guide if handbook else '')
    return page.replace('__DATA__', json.dumps(samples, ensure_ascii=False, separators=(',', ':')))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--prefix', required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    name = args.prefix + 'acoustics'
    report = json.loads((WORK/(name+'.json')).read_text())
    recordings = {f.stem:f.read_bytes() for f in (WORK/(name+'taps')).glob('*.wav')}
    args.output.parent.mkdir(parents=True, exist_ok=True)
    page=render(report,recordings,handbook=(args.output.parent/'index.html').is_file())
    args.output.write_text(page, encoding='utf-8')
    print('PASS Eight original stereo WAVs embedded in', args.output)
