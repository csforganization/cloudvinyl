"""Build the portable offline handbook from the shipped Markdown, art and measured data."""
import base64,json,re
from PIL import Image
from xml.etree import ElementTree as ET
from pathlib import Path
from markdown import markdown
from artifacts import VERSION
release_version=VERSION.partition("+")[0]

root=Path(__file__).resolve().parents[1]
docs=root/'docs'
art=root/'client/src/main/resources/assets/cloudvinyl/icon.png'
icon='data:image/png;base64,'+base64.b64encode(art.read_bytes()).decode('ascii')

def chart():
    evidence=docs/'evidence'
    sessions=[json.loads((evidence/name).read_text()) for name in ('spatial.json','spatial-hrtf.json')]
    assert all(data['result']=='pass' and data['directionalAudio']==bool(i) for i,data in enumerate(sessions))
    def svg(file,title,caption,height,content):
        (evidence/file).write_text(f'''<svg xmlns="http://www.w3.org/2000/svg" width="728" height="{height}" viewBox="0 0 728 {height}" role="img">
<title>{title}</title><desc>{caption}</desc>
<rect width="728" height="{height}" fill="#faf4e6"/>
<g font-family="sans-serif" font-size="16" fill="#254542">
<text x="25" y="35" font-size="21" font-weight="bold" fill="#173c3b">{title}</text>
<text x="25" y="62" font-size="15" fill="#6b5544">{caption}</text>
{''.join(content)}
</g>
</svg>\n''')
    rows=[]
    for i,(name,distance) in enumerate([('near',4),('middle',32),('far',56),('outside',110)]):
        y=95+i*55
        rows.append(f'<text x="68" y="{y+13}" text-anchor="end" font-weight="bold">{distance} 格</text>')
        for j,session in enumerate(sessions):
            data=session['windows'][name]
            ratio=sum(data['moving'])/sum(data['reference'])
            value=f'{ratio*100:.1f}%' if ratio else '0%'
            color=('#92602d','#1a7064')[j]
            label=('关闭','开启')[j]
            top=y+j*20
            rows.append(f'''<text x="130" y="{top+4}" font-size="14" fill="{color}" text-anchor="end">{label}</text>
<rect x="145" y="{top-9}" width="475" height="14" fill="#e7dcc5"/>
<rect x="145" y="{top-9}" width="{475*ratio:.2f}" height="14" fill="{color}"/>
<text x="704" y="{top+4}" text-anchor="end" fill="{color}" font-weight="bold">{value}</text>''')
    svg('distance.svg','原版唱片机的距离衰减','按游戏定向音频开关分组，数值为移动玩家与 4 格处固定玩家的双声道平均 RMS 之比。',310,rows)

    sound=[]
    scale=max(1.0,max(v for data in sessions for name in ('left','turned') for v in data['windows'][name]['moving']))
    for j,data in enumerate(sessions):
        x=24+350*j
        label=('定向音频关闭','定向音频开启')[j]
        sound.append(f'<rect x="{x}" y="82" width="330" height="185" fill="#efe4cc"/>')
        sound.append(f'<text x="{x+15}" y="108" font-weight="bold">{label}</text>')
        for k,(name,desc) in enumerate([('left','转身前'),('turned','转身后')]):
            a,b=data['windows'][name]['moving']
            y=138+69*k
            sound.append(f'<text x="{x+15}" y="{y+16}" font-size="15">{desc}</text>')
            for n,(value,color,ear) in enumerate([(a,'#25695e','左'),(b,'#9d612b','右')]):
                ty=y+n*23
                sound.append(f'''<text x="{x+77}" y="{ty+4}" fill="{color}" font-size="14">{ear}</text>
<rect x="{x+99}" y="{ty-9}" width="141" height="14" fill="#dacfb6"/>
<rect x="{x+99}" y="{ty-9}" width="{141*value/scale:.3f}" height="14" fill="{color}"/>
<text x="{x+314}" y="{ty+4}" text-anchor="end" fill="{color}" font-weight="bold">{value:.3f}</text>''')
    svg('direction.svg','站在同一处，原地转身 180°','唱片机与玩家水平相距 8 格。左右声道按同一刻度绘制，数字为 16 位 PCM 的 RMS。',287,sound)

    bank=json.loads((evidence/'many-boxes.json').read_text())
    assert bank['result']=='pass' and bank['sha256']==sessions[0]['sha256']
    groups=[]
    for x,label in [(26,'附近摆放'),(163,'正在发声的通道'),(431,'使用中的音频流')]:
        groups.append(f'<text x="{x}" y="103" fill="#775633" font-size="15">{label}</text>')
    for row,(name,label) in enumerate([('fourDuplicates','4 台 · 同曲'),('mixed','7 台 · 混播'),
                                     ('frontRow','14 台 · 同曲'),('dense','14 台 · 混播'),('forty','40 台 · 混播')]):
        sample=bank['samples'][name]
        channels,feeds=map(int,re.search(r'channels=(\d+) feeds=(\d+)',sample['state']).groups())
        y=133+42*row
        groups.append(f'<text x="26" y="{y+6}" font-weight="bold">{label}</text>')
        for count,x,color in [(channels,163,'#216c60'),(feeds,431,'#9c5c26')]:
            for i in range(7):
                fill=color if i<count else '#e8dcc1'
                groups.append(f'<rect x="{x+30*i}" y="{y-13}" width="25" height="21" fill="{fill}"/>')
            groups.append(f'<text x="{x+220}" y="{y+5}" fill="{color}" font-weight="bold">{count}</text>')
    svg('streams.svg','多台唱片机同时播放','单个客户端实测。每个色块代表一个通道或一份播放流，同曲可以共享音频流。',341,groups)

    previous=json.loads((evidence/'baseline/focus-previous.json').read_text())
    current=json.loads((evidence/'focus.json').read_text())
    assert current['sha256']==bank['sha256'] and previous['dynamicFPS']==current['dynamicFPS']
    svg('pause-focus.svg','暂停后切换窗口，唱片何时重新发声？',
        '装有 Dynamic FPS 的单人世界。每根柱子代表一段实测输出的 16 位采样峰值，0 表示静音。',
        310,focus_bars(previous,current))

def focus_bars(previous,current):
    def peaks(row):
        return [row['playing']['peak'],row['beforeSwitch']['peak'],
                *(switch['wave']['peak'] for switch in row['switches']),row['after']['peak']]
    old,now=peaks(previous),peaks(current)
    scale=99/max(old+now)
    rows=['<rect x="124" y="112" width="480" height="147" rx="5" fill="#eee2c9"/>',
          '<text x="364" y="131" text-anchor="middle" font-size="14" fill="#745632">暂停菜单保持打开</text>',
          '<path d="M24 253H704" stroke="#b5a58a" stroke-width="1.5"/>']
    for index,(values,color,label) in enumerate(((old,'#aa542d','修复前'),(now,'#12675b','修复后'))):
        left=25+index*105
        rows.append(f'<rect x="{left}" y="81" width="16" height="16" fill="{color}"/>'
                    f'<text x="{left+23}" y="95" font-size="15" fill="{color}">{label}</text>')
        for i,v in enumerate(values):
            x=73+97*i+(17 if index else -17)
            y=253-scale*v
            shape=(f'<rect x="{x-12}" y="{y:.1f}" width="24" height="{253-y:.1f}" fill="{color}"/>'
                   if v else f'<path d="M{x-12} 253h24" stroke="{color}" stroke-width="3"/>')
            rows.append(shape+f'<text x="{x}" y="{y-7:.1f}" fill="{color}" text-anchor="middle" font-size="14" font-weight="bold">{v}</text>')
    for i,label in enumerate(('播放','按 Esc','切出','切回','再切出','再切回','继续游戏')):
        rows.append(f'<text x="{73+97*i}" y="283" text-anchor="middle" font-size="15">{label}</text>')
    return rows

report_version=re.search(r'^# CloudVinyl ([^+ ]+)',(docs/'测试报告.md').read_text()).group(1)
chapters=[
('start','快速开始','../README.md'),
('guide','安装与管理','安装与管理.md'),
('quests','FTB 任务奖励','FTB任务奖励.md'),
('gallery','实机截图','实机截图.md'),
('stage','射灯与音源实测','演出验收.md'),
('tuning','调谐与拆机实测','调谐验收.md'),
('release','正式版发布验证','发布验证.md'),
('tests',report_version+' 测试报告','测试报告.md'),
('build','开发与复现','开发与测试.md')]
links={path:'#'+code for code,_,path in chapters}
links['index.html']='#start'
shortcuts=[
    ('stage-help','射灯、舞池和玩家动作','射灯与舞蹈'),
    ('custom-help','自定义音乐与音源管理','上传与直链'),
    ('unseal-help','解印台与标记重置','解印台'),
    ('graphics-help','光影和渲染兼容','光影与 Vulkan'),
    ('mark-help','铭刻台与唱片保护','绑定与循环'),
    ('group-help','调谐台与频道换歌','调谐与换歌'),
    ('material-help','查看声路与材质损耗','F3 + 8 声路'),
    ('bass-help','定向音频低频补偿','低频补偿'),
    ('paths-help','声学路径追踪','声学路径追踪'),
    ('acoustics-help','调整声学参数','声学参数'),
    ('jade-help','Jade 方块提示','Jade 设置'),
    ('zstd-help','ZstdNet 游戏连接','ZstdNet 联动'),
    ('native-help','原生混响加速','原生加速'),
    ('reverb-help','典藏环境混响','环境试听'),
    ('press-help','用刻录机制作标准版','刻录与取碟'),
    ('quality-help','唱片音质与格式','音质和格式'),
    ('inventory-help','四个管理入口','背包入口'),
    ('filter-help','歌曲筛选','歌曲筛选'),
    ('solo-help','试听时的游戏声音','试听静音'),
    ('library-help','收藏和播放历史','收藏和历史'),
    ('cabinet-help','典藏唱片机材质','典藏唱片机材质'),
    ('subtitle-help','原版隐藏式字幕','原版字幕'),
    ('pause-help','单人游戏暂停','单人暂停'),
    ('base-recipes','修改基础配方','修改基础配方'),
    ('preview-help','试听没有声音时','试听排错'),
    ('collection-help','典藏唱片在创造栏和 JEI 中的显示','创造栏与 JEI'),
    ('directional-help','定向音频跟随原版','定向音频'),
    ('mix-help','同曲叠放与多曲混播','多台混播'),
    ('retry-help','唱片机断声后怎么办','断声恢复'),
    ('controls-help','键盘和鼠标','键盘和鼠标')]
links.update({'index.html#'+anchor:'#'+anchor for anchor,_,_ in shortcuts})
links['安装与管理.md#调整声学参数']='#acoustics-help'
links['安装与管理.md#键盘和鼠标']='#controls-help'
links['index.html#performance-help']='#performance-help'

def performance_view():
    """Use only measured batches. No interpolation or estimates for the reader's hardware."""
    source=docs/'evidence'
    data=json.loads((source/'geometry.json').read_text())
    pcm=json.loads((source/'path-benchmark.json').read_text())
    live=json.loads((source/'sound-cost.json').read_text())
    assert data['sha256']==pcm['sha256']==live['sha256']
    cpu={r['rays']:r['medianUs'] for r in data['java']['firstHits']}
    gpu=[]
    for r in data['hardware']['tests']:
        count=r['rays']
        times=[cpu[count],r['cpu']['median'],r['resident']['median'],r['updated']['median']]
        gpu.append((str(count)+' 条',times))
    dsp=[]
    for row in pcm['runs']:
        title=str(row['voices'])+' 路 · '+('切换' if row['moving'] else '固定')
        if row['reserve']:title+=' · 慢帧'
        dsp.append((title,[row[k]['oneCorePercent'] for k in ('java','native')]))
    def render(name,title,caption,labels,unit,states,index):
        controls=''.join(f'<button type="button" data-points="{" ".join(map(str,v))}" aria-pressed="{str(i==index).lower()}">{label}</button>'
                         for i,(label,v) in enumerate(states))
        values=states[index][1]
        bars=''.join(f'<div class="perf-row"><span>{text}</span><div><i style="width:{v/max(values)*100:.4f}%"></i></div>'
                     f'<b>{v:.3f}{unit}</b></div>' for text,v in zip(labels,values,strict=True))
        return f'''<div class="perf-box" data-unit="{unit}" id="{name}">
<strong>{title}</strong><div class="perf-buttons" role="group" aria-label="{title}">{controls}</div>
<div aria-live="polite" aria-atomic="true">{bars}</div><p>{caption}</p></div>'''
    rays=render('ray-comparison','同一批射线，哪种处理更快？',
                '按中位耗时比较，数值越小越快。中档预设每刻最多推进四条共享反射路径，整组共 24 条。这里仅测第一次碰撞，GPU 两组均包含结果读回。',
                ['Java 路径代码','C 对照程序','GPU 网格常驻','GPU 更新网格'],' μs',gpu,1)
    effect=render('dsp-comparison','改变声源数量，混响占用多少单核时间？',
                  '48 kHz。固定组持续模拟音乐厅，切换组每两页改变一次实测声路。常规每页约 71 毫秒，慢帧约 125 毫秒。仅计混响和复制。',
                  ['Java 回退',pcm['backend']+' 加速'],'%',dsp,3)
    modes=('dry','light','java','native')
    runs=[('中位数',[live['summary'][mode]['oneCorePercent'] for mode in modes])]
    for n in range(4):
        by_mode={r['mode']:r['oneCorePercent'] for r in live['samples'][4*n:4*n+4]}
        runs.append((f'第 {n+1} 轮',[by_mode[mode] for mode in modes]))
    mixer=render('mixer-comparison','七台唱片机混播三首，游戏声音线程用多少 CPU？',
                 '同一客户端，原版定向音频开启。每轮经过同一组位置，轮换四种模式的测试顺序。数值为游戏声音线程占用的单核时间，不含游戏主线程、解码、设备混音和渲染。',
                 ['关闭混响','轻量 · '+live['backend'],'追踪 · Java','追踪 · '+live['backend']],'%',runs,0)
    return f'<section class="perf" aria-label="本机性能实测">{rays}{effect}{mixer}</section>'

def playback_trace():
    """Render the actual order and counter deltas offline, without a live connection."""
    source='tuning/many-boxes.json' if report_version!=release_version else 'evidence/many-boxes.json'
    data=json.loads((docs/source).read_text())['samples']
    events=[
        ('catalog','浏览曲库','重复浏览榜单、歌单和同一个搜索结果，尚未请求音频。'),
        ('fourDuplicates','4 台同时放同一首','测试曲只有一个实际音质档，两版共用数据，4 台各自保留声源位置。'),
        ('mixed','7 台混播 3 首','增加一台错时播放的 A 和两首新歌。两处 A 的进度分开解码，共享一份音频。'),
        ('hrtf','开启原版定向音频','声源继续跟随游戏的定向音频选项，重载设备沿用原有缓冲。'),
        ('pausedWorld','试听、拖动 4 次再暂停','面板试听单独获得一次授权。拖动和重载没有再次请求。暂停后仅世界唱片机继续发声。'),
        ('plusPreview','继续试听，8 个通道满载','试听占用一个通道，其余通道静音。6 个唱片机位置继续跟踪全部 3 首歌的进度。'),
        ('muted','将唱片机音量调至零','7 台仍在跟踪。播放器停止输出，短时保留已有缓冲。'),
        ('unmuted','短时静音后恢复','原来的 3 条流重新用于 7 个位置。'),
        ('outside','移动到 110 格外','超出范围，唱片机声源全部停止。'),
        ('reentered','迅速返回范围内','原先的唱片还在播放，按各自的最新进度接回。'),
        ('ejected','取出 2 张同曲唱片','只有对应的 2 个位置停止发声，A 仍有 3 个位置。'),
        ('lastCopyRemoved','取出剩余的 A','A 的最后一张已被取走，B、C 照常播放。'),
        ('dense','14 台混播 3 首','重新插入 12 张 A。这是新一次播放，需再申请一次。B 和 C 都保留通道。'),
        ('denseMoved','沿 14 台的一侧移动','切换到靠近玩家的同曲声源，3 条流不变。'),
        ('empty','移除 14 台','移除所有已跟踪的唱片机后，声音和缓冲池均已清空。'),
        ('forty','40 台混播 8 首','优先选择不同曲目，只请求入选的 7 首。还有 8 台超出当前跟踪上限。'),
        ('fortyMoved','走近第 8 首','H 首次获得播放通道，新增一条音频请求。'),
        ('fortyBack','返回原先位置','刚才让出通道的歌曲再次入选，直接复用尚未释放的数据。'),
        ('emptyAfterForty','取走 40 张唱片','没有位置在发声。刚离开跟踪范围的数据按短时保留规则释放。'),
        ('frontRow','两排各 7 台同曲','最近的 7 台发声，后排 7 台在跟踪。玩家静止时专服复用已有列表。'),
        ('backRow','同时取走前排 7 张','后排切换到发声状态，沿用同一份数据，各自从当前进度接上。'),
        ('afterClock','校时中断后恢复','模拟 16 秒未收到服务器校时，声源先静音。收到真实进度包后，7 个位置全部恢复。'),
        ('emptyAfterRows','移除后排 7 台','最后一排移除，全部通道和缓冲均已释放。'),
        ('failedGroup','20 台同曲故障，另 1 台正常','20 台同曲共收到一次 503。另 1 台的 B 正常播放，合计发起 2 次音频请求。'),
        ('failedAfterHeartbeat','故障后再等一次校时','20 台共用重试倒计时，首次失败后只补了两次请求，分别至少间隔 1 秒和 2 秒。B 一直正常播放。'),
        ('stopped','全部取出','故障和正常曲目的记录均已清空。'),
        ('disconnected','离开服务器','退出世界后，客户端不再持有本轮播放的数据。')]
    assert [e[0] for e in events]==list(data)
    previous=0
    options=[]
    for i,(key,title,detail) in enumerate(events,1):
        row=data[key]
        state=row['state']
        values=re.search(r'tracked=(\d+) ready=(\d+) channels=(\d+) feeds=(\d+) windows=(\d+)',state)
        tracked,ready,channels,feeds,windows=map(int,values.groups())
        assert channels==ready
        used,total=map(int,re.search(r'\+ (\d+)/(\d+)',state).groups())
        counts=re.findall(r'(9000\d\d)=(\d+)',state)
        sounds=''.join(chr(65+int(song)-900001)*int(n) for song,n in counts)
        assert len(sounds)==channels and len(counts)==feeds and 0<=channels<=used<=total
        if 'cloudvinyl:stream' in state: sounds+='*'
        sounds=sounds.ljust(used,'+').ljust(total,'-')
        n=sum(count for p,count in row['requests'].items() if p.startswith('/signal/'))
        assert n>=previous
        metrics=f'{tracked} {channels} {feeds} {windows} {n-previous}'
        options.append(f'<option value="{key}" data-metrics="{metrics}" data-slots="{sounds}" data-note="{detail}">{i:02}　{title}</option>')
        previous=n
    fields=['跟踪位置','发声位置','世界音频流','解码进度','新增请求']
    stats=''.join(f'<div><dt>{label}</dt><dd>0</dd></div>' for label in fields)
    jumps=''.join(f'<button type="button" data-seek="{key}">{title}</button>' for key,title in
        [('fourDuplicates','4 台同曲'),('mixed','7 台混播'),('frontRow','两排同曲'),('forty','40 台混播'),('failedGroup','故障')])
    return f"""<section class="trace" hidden aria-label="多台唱片机实测记录">
<div class="trace-head"><strong>多机实测回放</strong><span>单个客户端 · {len(events)} 步</span></div>
<div class="trace-jump">{jumps}</div>
<div class="trace-steps"><button type="button" aria-label="上一步" data-step="-1">←</button>
<select aria-label="选择实测步骤">{''.join(options)}</select>
<button type="button" aria-label="下一步" data-step="1">→</button></div>
<div aria-live="polite" aria-atomic="true"><dl>{stats}</dl>
<div class="trace-slots" role="img"></div><p class="trace-note"></p></div>
<p class="trace-caption">每格为一个原版流式通道，字母相同表示同一首歌。新增请求按实测顺序与前一步比较，只统计此客户端发起的音频请求，包含试听和失败响应。</p>
<a href="{source}">查看原始计数</a></section>"""


def article(code,label,path):
    md=(docs/path).read_text()
    if code=='start':
        # GitHub offers downloads here. Readers of the extracted manual already have the files.
        md=re.sub(r'<!-- github:start -->.*?<!-- github:end -->', '', md, flags=re.S)
        md=md.replace('](docs/','](').replace('](LICENSE)','](../LICENSE)')
    html=markdown(md,extensions=['fenced_code','tables','sane_lists'])
    if code=='guide':
        for anchor,heading,_ in shortcuts:
            title=f'<h3>{heading}</h3>'
            assert html.count(title)==1,heading
            html=html.replace(title,f'<h3 id="{anchor}">{heading}</h3>')
        title='<h3 id="mix-help">同曲叠放与多曲混播</h3>'
        html=html.replace(title,title+playback_trace())
    if code=='start':
        jump=''.join(f'<a href="#{anchor}">{label}</a>' for anchor,_,label in shortcuts)
        html=html.replace('</p>',f'</p><div class="quick" role="navigation" aria-label="常用操作">{jump}</div>',1)
    if code=='tests':
        title='<h3>CPU 和 GPU 对照</h3>'
        assert html.count(title)==1
        html=html.replace(title,'<h3 id="performance-help">CPU 和 GPU 对照</h3>'+performance_view())
    html=re.sub(r'href="([^"]+)"',lambda m:'href="'+links.get(m[1],m[1])+'"',html)
    html=html.replace('<table>','<div class="grid"><table>').replace('</table>','</table></div>')
    def picture(m):
        src=m[2]; desc=m[1]
        # Reserve the final height before a lazy image loads so chapter links stay put.
        if src.endswith('.svg'):
            svg=ET.parse(docs/src).getroot()
            width,height=svg.attrib['width'],svg.attrib['height']
        else:
            with Image.open(docs/src) as image:
                width,height=image.size
        return f'<figure><a href="{src}" title="查看原图"><img loading="lazy" width="{width}" height="{height}" alt="{desc}" src="{src}"></a><figcaption>{desc}</figcaption></figure>'
    html=re.sub(r'<p><img alt="([^"]+)" src="([^"]+)"\s*/?></p>',picture,html)
    if code=='guide':
        marker='<figure><a href="screenshots/collector-cabinet.png"'
        assert html.count(marker)==1
        html=html.replace(marker,'''<div class="cabinet-switch" role="group" aria-label="比较唱片机材质" hidden>
<strong>同一视角</strong>
<button type="button" aria-pressed="true" data-image="collector-cabinet">开启典藏材质</button>
<button type="button" aria-pressed="false" data-image="cabinet-disabled">关闭典藏材质</button>
</div>'''+marker)
    html=html.replace('href="evidence/','target="_blank" rel="noopener" href="evidence/')
    return f'<article id="{code}">{html}<a class="back" href="#contents">↑ 返回目录</a></article>'

CSS="""
:root{--ink:#193735;--pine:#133a39;--leaf:#226b5c;--mint:#acddc6;--beige:#efe6d5;--cream:#fffbf1;--gold:#ffcd75;--line:#dcccb4}
*{box-sizing:border-box}
html{scroll-padding-top:24px}
body{padding:0;margin:0;font:16px/1.8 system-ui,"Noto Sans CJK SC","Microsoft YaHei",sans-serif;color:#302d27;background:var(--cream)}
a{color:#136458;text-underline-offset:.26em;text-decoration-color:#7eac94}
a:hover{color:#97430d}
aside{display:flex;flex-direction:column;position:fixed;left:0;top:0;bottom:0;width:249px;background:var(--pine);color:var(--cream);padding:37px 22px;overflow:auto;border-right:5px solid #ce9253}
.brand{font-size:24px;line-height:1.35;font-weight:730;letter-spacing:.03em}
.brand img{width:74px;display:block;image-rendering:pixelated;margin:0 0 18px 3px}
.brand span{display:block;color:var(--mint);font:600 12px/1.55 ui-monospace,monospace;letter-spacing:.16em;margin-top:5px}
nav{margin:42px 0 32px}
nav a{display:flex;align-items:center;color:#d8e8dc;text-decoration:none;padding:11px 10px 11px 15px;border-left:3px solid transparent;gap:15px}
nav a b{color:var(--mint);font:14px/1 monospace}
nav a:hover,nav a.current{border-color:var(--gold);background:#25534f;color:white}
nav a.current b{color:var(--gold)}
.quick{display:flex;gap:6px 18px;flex-wrap:wrap;margin:0 0 18px;font-size:15px}
.quick a{font-weight:600;text-decoration-thickness:1px}
.quick a::after{content:' ↓';color:#905321}
.cabinet-switch:not([hidden]){display:flex;gap:8px;align-items:center;flex-wrap:wrap}
.cabinet-switch strong{font-size:14px;color:var(--pine);margin-right:5px}
.cabinet-switch button{font:inherit;font-size:14px;cursor:pointer;background:transparent;border:1px solid var(--leaf);padding:5px 12px;color:var(--pine);border-radius:3px}
.cabinet-switch button[aria-pressed=true]{color:#fff;background:var(--leaf)}
.cabinet-switch button:hover{box-shadow:inset 0 0 0 2px #d8a553}
.cabinet-switch+figure{margin-top:10px}
.perf{display:grid;gap:14px;margin:12px 0 24px}
.perf-box{min-width:0;padding:18px;background:#f5efdf;border:1px solid #d4c6ac}
.perf-buttons{display:flex;gap:6px;flex-wrap:wrap;margin:12px 0 18px}
.perf-buttons button{font:inherit;font-size:14px;border:1px solid #aaa792;border-radius:3px;color:var(--ink);background:var(--cream);padding:7px 12px;cursor:pointer}
.perf-buttons button:hover{border-color:var(--leaf);text-decoration:underline}
.perf-buttons button[aria-pressed=true]{background:var(--leaf);border-color:var(--leaf);color:white;font-weight:bold}
.perf-row{display:grid;grid-template-columns:120px 1fr 100px;align-items:center;margin:9px 0;font-size:15px}
.perf-row div{background:#e6dbc4;height:13px}
.perf-row i{display:block;height:100%;background:#247868;min-width:1px}
.perf-row:nth-child(2) i{background:#468d70}
.perf-row:nth-child(3) i{background:#a35f25}
.perf-row:nth-child(4) i{background:#c18a38}
.perf-row b{text-align:right;font:600 14px ui-monospace,monospace}
.perf-box p{font-size:14px;line-height:1.65;color:#65563e;margin:14px 0 0}
@media(max-width:560px){.perf-box{padding:12px}.perf-row{grid-template-columns:1fr auto;gap:3px;margin:10px 0}
.perf-row div{grid-row:2;grid-column:1/3;height:9px}.perf-buttons button{padding:8px 10px}}
@media print{.perf{display:none}}
.trace{border:1px solid #b6c9b7;padding:20px;margin:20px 0 30px;background:#f6f1df;color:var(--ink);font-size:14px;line-height:1.6}
.trace-head,.trace-jump{display:flex;align-items:center;flex-wrap:wrap;gap:6px}
.trace-head{justify-content:space-between;margin-bottom:13px;color:#525e4b}
.trace-head strong{font-size:19px}
.trace-steps{display:grid;grid-template-columns:44px 1fr 44px;gap:7px;margin:14px 0 20px}
.trace select,.trace button{font:inherit;color:var(--ink);background:var(--cream);border:1px solid #b0b59e;padding:8px 10px;min-width:0;cursor:pointer;border-radius:2px}
.trace select{font-size:16px;font-weight:650;max-width:100%;width:100%;text-overflow:ellipsis}
.trace-steps button{font-size:18px;padding:4px}
.trace button[aria-pressed=true]{background:#22594f;color:white;border-color:#22594f}
.trace button:disabled{opacity:.38;cursor:default}
.trace button:enabled:hover{background:#ffe2a7;color:#3f3924;border-color:#be824b}
.trace dl,.trace-slots{display:grid;grid-template-columns:repeat(5,1fr);gap:5px;margin:0;text-align:center}
.trace dl>div{background:var(--cream);padding:10px 3px}
.trace dl>div:last-child{background:#f6d493}
.trace dd{font:700 28px/1.25 ui-monospace,monospace;margin:2px 0 0}
.trace-slots{grid-template-columns:repeat(8,1fr);margin-top:12px;font-weight:bold;gap:4px}
.trace-slots span{padding:9px 0;color:white;background:#2c6e62;border-bottom:3px solid #0003}
.trace-slots [data-part="B"]{background:#965328}
.trace-slots [data-part="C"]{background:#4d5385}
.trace-slots [data-part="D"]{background:#804461}
.trace-slots [data-part="E"]{background:#446937}
.trace-slots [data-part="F"]{background:#2c6684}
.trace-slots [data-part="G"]{background:#6d4c7c}
.trace-slots [data-part="H"]{background:#81572a}
.trace-slots [data-part="*"]{background:#ecbd70;color:#3c3626}
.trace-slots [data-part="+"]{background:#5d635c}
.trace-slots [data-part="-"]{background:#e8dfc9;color:#6e6859}
.trace-note{margin:14px 0 0;font-size:16px;font-weight:600;min-height:3.2em}
.trace-caption{font-size:13px;color:#65563e;margin:7px 0}
@media(max-width:1000px){.trace{padding:12px}.trace dt{font-size:12px}.trace dd{font-size:23px}}
@media(max-width:550px){.trace dl{grid-template-columns:repeat(6,1fr)}.trace dl>div{grid-column:span 2;padding:7px 2px}
.trace dl>div:nth-child(n+4){grid-column:span 3}.trace-note{min-height:4.8em;font-size:15px}.trace-jump button{padding:7px 8px}.trace-slots{grid-template-columns:repeat(4,1fr)}
.trace-steps{grid-template-columns:36px minmax(0,1fr) 36px;gap:4px;margin:12px 0}.trace select{font-size:14px;padding:6px 3px}.trace-steps button{height:40px}}
@media print{.trace{display:none}}
small{color:var(--mint);margin-top:auto;font-size:13px}
small strong{color:var(--gold)}
.back{display:none}
main{max-width:1024px;margin-left:max(249px,calc((100% - 775px)/2));padding:38px 54px 84px}
article{padding-bottom:46px}
article+article{border-top:3px solid var(--ink);padding-top:31px}
h1,h2,h3{color:var(--ink);line-height:1.42}
h1{font-size:clamp(26px,3.2vw,38px);margin:0 0 17px;letter-spacing:-.025em}
h2{font-size:24px;margin:38px 0 13px;border-left:5px solid #bd7936;padding-left:12px}
h3{font-size:19px;margin:28px 0 12px}
p{margin:10px 0 18px}
li{margin:6px 0}
ul,ol{padding-left:25px}
li::marker{color:var(--leaf);font-weight:bold}
strong{color:var(--ink)}
img{max-width:100%;height:auto}
figure{margin:22px 0 30px}
figure img{display:block;border:2px solid var(--ink);width:100%;background:var(--beige)}
figure a img{cursor:zoom-in}
figcaption{font-size:13px;color:#665542;margin-top:6px}
dialog{width:min(1390px,96vw);max-width:96vw;max-height:95dvh;padding:0;border:2px solid #4a8278;background:#122f2e;color:#fff8e7}
dialog::backdrop{background:#051b1be0}
dialog img{display:block;margin:0 auto;max-height:calc(95dvh - 96px);object-fit:contain}
dialog footer{display:flex;align-items:center;gap:9px;padding:13px 14px;background:var(--pine);flex-wrap:wrap}
dialog span{flex:1 1 210px;line-height:1.4}
dialog a{font-size:14px;color:var(--mint);text-decoration-color:var(--mint);padding:6px}
dialog a:hover{color:var(--gold)}
dialog button{padding:7px 12px;font:inherit;line-height:1.5;border:1px solid #59867d;background:#25534f;color:white;cursor:pointer}
dialog button:hover{background:#346c60}
dialog button:last-child{background:var(--gold);border-color:var(--gold);color:var(--ink)}
html:has(dialog[open]){overflow:hidden}
.grid{overflow-x:auto;max-width:100%;margin:18px 0 25px}
table{width:100%;border-spacing:0;font-size:15px;border-bottom:1px solid var(--line)}
tr:nth-child(even){background:#f6efdf}
th,td{text-align:left;padding:.63em .85em}
th{color:white;background:#235b53;white-space:nowrap}
td{vertical-align:top;border-top:1px solid #ebdfc8}
code{font: .88em/1.5 ui-monospace,Consolas,monospace;color:#744521;background:#f0e5d4;padding:2px 5px;overflow-wrap:anywhere}
pre{padding:14px 19px;overflow:auto;background:var(--pine);border-left:4px solid #c6884d}
pre code{color:#effbe4;background:none;font-size:14px;padding:0}
:focus-visible{outline:3px solid #cd8134;outline-offset:3px}
@media(max-width:810px){
aside{position:relative;width:100%;border-right:0;border-bottom:4px solid #ce9253;padding:19px}
.brand{font-size:21px}
.brand img{width:51px;margin:0 12px 0 0;float:left}
nav{display:flex;flex-wrap:wrap;margin:16px 0 0;gap:3px}
nav a{padding:5px 9px;font-size:14px}
nav a b,small{display:none}
main{padding:24px 18px 50px;margin:0}
h2{font-size:21px}
body{font-size:15px}
td{min-width:85px}
td:first-child{min-width:105px}
.grid{border-right:1px solid var(--line)}
.back{display:block;text-align:right;color:var(--leaf);font-size:14px}
dialog img{max-height:calc(95dvh - 154px)}
dialog span{flex-basis:100%}
dialog footer{padding:10px;gap:6px}
dialog button{padding:6px 9px}
}
@media print{aside{display:none}main{margin:0;padding:0}body{background:white;font-size:10pt}
article+article{break-before:page}figure,tr,pre{break-inside:avoid}pre{white-space:pre-wrap}pre code{color:black}th{color:black}}
"""
JS="""
const menu=[...document.querySelectorAll('nav a')];
const chapters=menu.map(a=>document.querySelector(a.hash));
function highlight(){
 let current=0;
 for(let i=0;i<chapters.length;i++)if(chapters[i].getBoundingClientRect().top<innerHeight*.35)current=i;
 menu.forEach((a,i)=>a.classList.toggle('current',i===current));
}
addEventListener('scroll',highlight,{passive:true});highlight();
for(const box of document.querySelectorAll('.perf-box')){
 const buttons=box.querySelectorAll('button');
 const rows=box.querySelectorAll('.perf-row');
 for(const button of buttons) button.onclick=()=>{
  const values=button.dataset.points.split(' ').map(Number);
  const max=Math.max(...values);
  buttons.forEach(b=>b.setAttribute('aria-pressed',b===button?'true':'false'));
  rows.forEach((r,i)=>{
   r.querySelector('i').style.width=(values[i]/max*100)+'%';
   r.querySelector('b').textContent=values[i].toFixed(3)+box.dataset.unit;
  });
 };
}
const trace=document.querySelector('.trace');
if(trace){
 const chooser=trace.querySelector('select');
 const steps=trace.querySelectorAll('[data-step]');
 const jumps=trace.querySelectorAll('[data-seek]');
 const cells=trace.querySelector('.trace-slots');
 const labels={'+':'其他','*':'试听','-':'空闲'};
 function showStep(i){
  const row=chooser.options[i];
  if(!row) return;
  chooser.selectedIndex=i;
  const counts=row.dataset.metrics.split(' ');
  trace.querySelectorAll('dd').forEach((v,j)=>v.textContent=counts[j]);
  trace.querySelector('.trace-note').textContent=row.dataset.note;
  const slots=[...row.dataset.slots];
  cells.setAttribute('aria-label','原版流式通道占用情况，'+slots.map(k=>labels[k]||'歌曲 '+k).join('，'));
  cells.replaceChildren(...slots.map(k=>{
   const view=document.createElement('span');
   view.dataset.part=k;
   view.textContent=labels[k]||k;
   return view;
  }));
  steps.forEach(btn=>btn.disabled=!chooser.options[i+Number(btn.dataset.step)]);
  jumps.forEach(btn=>btn.setAttribute('aria-pressed',String(chooser.value===btn.dataset.seek)));
 }
 steps.forEach(btn=>btn.onclick=()=>showStep(chooser.selectedIndex+Number(btn.dataset.step)));
 jumps.forEach(btn=>btn.onclick=()=>{chooser.value=btn.dataset.seek;showStep(chooser.selectedIndex);});
 chooser.onchange=()=>showStep(chooser.selectedIndex);
 showStep(1);
 trace.hidden=false;
}
const viewer=document.querySelector('dialog');
const cabinet=document.querySelector('.cabinet-switch');
if(cabinet){
 const figure=cabinet.nextElementSibling, photo=figure.querySelector('img');
 const caption=figure.querySelector('figcaption');
 const on=photo.alt;
 caption.setAttribute('aria-live','polite');
 const buttons=cabinet.querySelectorAll('button');
 for(const button of buttons)button.onclick=()=>{
  const which=button.dataset.image;
  const alt=which==='collector-cabinet'?on:'左边仍放着典藏唱片，关闭材质后两台唱片机外观相同';
  const path='screenshots/'+which+'.png';
  photo.src=path;photo.alt=alt;
  figure.querySelector('a').href=path;
  caption.textContent=alt;
  for(const b of buttons)b.setAttribute('aria-pressed',String(b===button));
 };
 cabinet.hidden=false;
}
if(typeof viewer.showModal==='function'){
 const links=[...document.querySelectorAll('main a[href$=".png"],main a[href$=".jpg"],main a[href$=".jpeg"],main a[href$=".svg"]')];
 const gallery=new Map();
 for(const a of links){
  const src=a.getAttribute('href');
  if(!gallery.has(src)) gallery.set(src,a.querySelector('img')?.alt||a.textContent);
 }
 const sources=[...gallery.keys()];
 const frame=viewer.querySelector('img'), label=viewer.querySelector('span');
 let index=0;
 function openPicture(at){
  index=(at+sources.length)%sources.length;
  const src=sources[index];
  frame.src=src;
  frame.alt=gallery.get(src);
  label.textContent=(index+1)+' / '+sources.length+'　'+frame.alt;
  viewer.querySelector('a').href=src;
  if(!viewer.open) viewer.showModal();
 }
 for(const a of links) a.addEventListener('click',e=>{
  if(e.button||e.metaKey||e.ctrlKey||e.shiftKey||e.altKey) return;
  e.preventDefault();
  openPicture(sources.indexOf(a.getAttribute('href')));
 });
 viewer.querySelector('[data-prev]').onclick=()=>openPicture(index-1);
 viewer.querySelector('[data-next]').onclick=()=>openPicture(index+1);
 viewer.querySelector('[data-close]').onclick=()=>viewer.close();
 viewer.addEventListener('keydown',e=>{
  if(e.key==='ArrowLeft'||e.key==='ArrowRight'){
   e.preventDefault();
   openPicture(index+(e.key==='ArrowLeft'?-1:1));
  }
 });
 viewer.addEventListener('click',e=>{if(e.target===viewer) viewer.close()});
}
"""

def build():
    chart()
    menu=''.join(f'<a href="#{id}"><b>{i:02}</b>{title}</a>' for i,(id,title,_) in enumerate(chapters,1))
    main='\n'.join(article(*chapter) for chapter in chapters)
    shots=json.loads((docs/'evidence/screenshots.json').read_text())['images']
    linked=set(re.findall(r'href="screenshots/([^"]+\.png)"',main))
    assert linked==set(shots),f'Screenshot links differ from manifest: {sorted(linked ^ set(shots))}'
    result=f"""<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>云胶唱片 · CloudVinyl {release_version} 使用手册</title>
<link rel="icon" href="{icon}"><style>{CSS}</style></head>
<body><aside id="contents"><div class="brand"><img src="{icon}" alt="">云胶唱片<span>CLOUDVINYL　{release_version}</span></div>
<nav aria-label="文档目录">{menu}</nav>
<small><strong>Minecraft Java 26.2</strong><br>Fabric Loader 0.19.3+<br>Java 25+</small></aside>
<main>{main}</main>
<dialog aria-label="查看实机截图与图表"><img alt="">
<footer><span aria-live="polite"></span><a target="_blank" rel="noopener">打开原图</a>
<button type="button" data-prev>上一张</button><button type="button" data-next>下一张</button>
<button type="button" autofocus data-close>关闭</button></footer></dialog>
<script>{JS}</script></body></html>
"""
    (docs/'index.html').write_text(result)
    print('Offline guide:',len(main),'characters in',len(chapters),'chapters')

if __name__=='__main__': build()
