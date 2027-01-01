"""Build the Chinese acceptance report directly from the results ready for release."""
import json
import re
from xml.etree import ElementTree as ET
from acoustic_profiles import FROZEN_105
from artifacts import ROOT, JAR, SERVER_JAR, VERSION
from qa import digest

DOCS=ROOT/'docs'
E=DOCS/'evidence'
ROOMS={'outside':'旷野','forest':'林地','cliff':'山壁','wool':'羊毛房','wood':'木屋',
       'stone':'石室','hall':'音乐厅','cave':'岩洞','tunnel':'隧道','dive':'水下'}
SCENES={'open':'门打开','closed':'关门','reopened':'重新开门','solid':'石墙','east':'左侧门洞',
        'west':'右侧门洞','light':'关闭追踪','corner':'L 形转角','blockedCorner':'转角封路'}
MODES={'DIRECT':'直达','EDGE':'绕行','REFLECTED':'反射','TRANSMITTED':'隔墙',None:'轻量'}
TIMES={'stationary':'七台，玩家静止','moving':'七台，玩家移动','doors':'七台，交替开关门',
       'light':'一台，关闭路径追踪','idle':'全部取碟'}
SUITES={
    'AacBitsTest':'AAC 位流边界、码表与短帧截断',
    'AudioFilesTest':'文件配额、分块校验、重复上传、直链回滚和刻录权限',
    'BeamViewTest':'六向射灯的视角摇晃、冲刺、手持物视野和无效投影',
    'BeatTrackTest':'合成鼓点、变速、停顿、单向旋转和玩家跟拍',
    'CustomMediaTest':'文件与直链解码、分片 M4A、断点续传、缓存和损坏文件',
    'DanceStageTest':'舞池半径、脚下支撑、射灯变更和位置缓存',
    'PlaybackLayoutTest':'播放设置中的滑杆、开关、网络状态和按钮避让',
    'AcousticSettingsTest':'自动选档、五档采样、自定义参数、旧配置与声学场景',
    'ShopLayoutTest':'曲库可见行数、筛选弹窗、播放条和窄屏边界',
    'ManagementLayoutTest':'管理、数值编辑、名单与配方的布局边界',
    'WorkshopLayoutTest':'设备、音乐录入和调谐窗口的控件布局',
    'ReceiverPlaneTest':'射程边缘、斜射光斑、地面凹坑和未加载区块',
    'StageOpticsTest':'射灯安装方向、光束遮挡、墙角接缝和采样预算',
    'TunedAudioTest':'同曲同轮校验、变长音频队列、断流与采样率转换',
    'SubtitleLayoutTest':'紧凑界面的物品名和字幕避让、宽屏原位、多行边界',
    'DirectionalBassTest':'定位声道格式、低频响应、旁路、峰值与缓冲隔离',
    'MaterialResponseTest':'厚度、粗糙度、液面、材质组合与穿透损耗',
    'AcousticPathsTest':'三维射线、薄面、未加载区块、天花板反射、开关门、转角、七路远端更新与平台默认值',
    'AudioPipeTest':'音频页、异步解码和缺失数据时的静音',
    'AudioSessionTest':'错峰进度、缓冲共享、定位和长音频',
    'NativeReverbTest':'平台选择、原生处理和 Java 对照',
    'NetEaseTest':'网易云曲目资料、授权与错误信息',
    'PageRightsTest':'页面授权提示',
    'PersonalLibraryTest':'本机收藏和历史',
    'PlaybackClockTest':'游戏暂停、长帧与校时包排队时间',
    'PlaybackQueueTest':'长帧和短队列切换',
    'PlaybackRetryTest':'故障分类、共享重试、退避、暂停与分段续传',
    'PreviewQueueTest':'试听队列',
    'QualityAudioTest':'多档格式、音质、编码前导和跨格式定位',
    'RequestCacheTest':'并发查询合并与缓存',
    'RoomReverbTest':'空间、悬挂与嵌顶声源、材质、衰减与音效',
    'SongFilterTest':'列表筛选',
    'TransportTest':'音源传输、超时、分段响应与异常',
    'CatalogTest':'六种基础配方、空白调谐、射灯半径和跟拍权限',
    'EngraverReadoutTest':'刻录显示与时间',
    'MixPacketTest':'多人播放协议与体积',
    'ZstdNetLinkTest':'可选连接状态与缺失处理',
}
def table(headers, rows):
    def row(cells):
        return '| '+' | '.join(str(v) for v in cells)+' |'
    return '\n'.join([row(headers),row(['---']*len(headers)),*(row(r) for r in rows)])

def link(report,label):
    return f'[{label}](evidence/{report}.json)'

def unit_results(client_sha=None):
    suites=SUITES.copy()
    if (client_sha or digest(JAR))!=FROZEN_105:
        suites['DiffractionTest']='连续楼板、八次转折与反射、偏移开口、绕行延迟与频响'
    units=[]
    names=set()
    for path in sorted((E/'junit').glob('TEST-*.xml')):
        suite=ET.parse(path).getroot()
        name=suite.get('name').rsplit('.',1)[-1]
        assert not any(int(suite.get(k)) for k in ('failures','errors','skipped')),path
        tested=int(suite.get('tests'))
        assert tested==len(suite.findall('testcase'))>0 and name not in names,path
        names.add(name)
        units.append((f'[{name}](evidence/junit/{path.name})',tested,suites[name]))
    assert names==suites.keys(),f'Missing test suites: {sorted(suites.keys()-names)}'
    return units

def matrix_results(results):
    servers={}
    cases=None
    refused=[]
    for row in results['servers']['runs']:
        if row['result']=='expected rejection':
            refused.append(row['loader'])
            continue
        assert row['result']=='pass',row
        xml=row['instance']+'.xml'
        entries=ET.parse(E/'gametest'/xml).findall('.//testcase')
        names={entry.get('name') for entry in entries}
        assert len(names)==len(entries)==row['total'] and all(not len(e) for e in entries),xml
        own={n for n in names if n.startswith('cloudvinyl_test:')}
        assert len(own)==row['cloudvinyl'] and names-own=={'minecraft:always_pass'},xml
        assert cases is None or cases==own,xml
        cases=own
        key=(row['loader'],row['api'])
        assert key not in servers,key
        servers[key]=f"[{row['total']}/{row['total']}](evidence/gametest/{xml})"
    assert refused==['0.19.2'] and len(servers)==8
    clients=results['clients-full']['runs']
    assert all(r['result']=='pass' for r in clients)
    matrix=[]
    menus={None,'20.0.0','20.0.4','20.0.5'}
    for loader in ('0.19.3','0.19.4','0.19.5','0.20.1'):
        row=[loader]
        for api in ('0.154.0','0.161.2'):
            row.append(servers[loader,api])
            found=[r['modmenu'] for r in clients if (r['loader'],r['api'])==(loader,api)]
            assert len(found)==len(menus) and set(found)==menus,(loader,api,found)
            row.append(f'{len(found)}/{len(menus)}')
        matrix.append(row)
    assert len(clients)==len(servers)*len(menus)
    return matrix,len(servers),len(clients),len(cases)

def build():
    results={p.stem:json.loads(p.read_text()) for p in E.glob('*.json')}
    main=digest(JAR)
    host=digest(SERVER_JAR)
    for name,data in results.items():
        assert data['sha256']==main and data.get('serverSha256',host)==host,name
        assert data.get('result','pass')=='pass',name
    units=unit_results(main)
    count=sum(r[1] for r in units)
    matrix,server_count,client_count,game_count=matrix_results(results)
    verify_servers=results['verify-servers']['runs']
    verify_clients=results['verify-clients']['runs']
    verified=sum(row['result']=='pass' for row in verify_servers)
    rejected_count=sum(row['result']=='expected rejection' for row in verify_servers)
    assert verified==server_count and rejected_count==1
    assert verify_clients and all(row['result']=='pass' for row in verify_clients)
    shots=len(results['screenshots']['images'])
    files=table(('安装位置','文件','字节','SHA-256'),
        ((where,f'`{jar.name}`',jar.stat().st_size,f'`{digest(jar)}`') for where,jar in
         [('客户端或单人',JAR),('独立专服',SERVER_JAR)]))
    paths=results['paths']
    geometry=results['geometry']
    lab=results['room-lab']
    acoustics=results['quality']
    stereo=paths['levels']
    def db(n):return f'{n:+.2f}'
    routes=[]
    for k,label in SCENES.items():
        take=stereo[k]
        voice=paths['readings'][k]['voices']['0']
        routes.append([label,MODES[voice.get('route')],db(take['highLowDb']),db(take['panDb']),f"{voice.get('extraMs',0):.2f}"])
    latency=paths['doorMs']
    closed=stereo['open']['highLowDb']-stereo['closed']['highLowDb']
    solid=stereo['open']['highLowDb']-stereo['solid']['highLowDb']
    hrtf=results['paths-hrtf']
    spatial_rows=[]
    for case,label in [('spatial','立体声'),('spatial-hrtf','原版定向音频')]:
        windows=results[case]['windows']
        for key,blocks in [('near',4),('middle',32),('far',56)]:
            reading=windows[key]
            spatial_rows.append([label,blocks,f"{reading['relativeRms']:.3f}",
                                 f"{reading['signalLagMs']:.1f}",f"{reading['correlation']:.4f}"])
    reentry=results['alignment']
    ceiling=results['ceiling']
    loops=results['hall-loops']
    loop_rows=[(label,row['hrtfVoices'],len(row['readings']),row['spreadMs'])
               for label,row in zip(('主控起播，六台跟随','移动听者并暂停渲染 1750 毫秒','第二次循环，取出主控前'),
                                    loops['rounds'],strict=True)]
    stop_tick=int(re.search(r'ticks=(\d+)',loops['beforeStop'])[1])
    earlier=json.loads((E/'baseline/ceiling-previous.json').read_text())
    current=ceiling['arrays']
    old_array=earlier['arrays']
    survey=ceiling['cost']
    gap=current['mixedRecovery']['readings'][-1]
    keys=results['path-keys-pack']
    array_rows=[]
    for key,label in [('late','第二台晚加入，相距 24 格'),('seven','七台同曲同档'),('six','旧频道取走首张后剩六台'),
                      ('reinsert','首台重新插入'),('headphones','开启定向音频'),('recovery','重建一个丢失的声源'),
                      ('light','切到轻量混响'),('tracing','恢复追踪'),('plain','关闭定向音频'),
                      ('return','离开一台的范围后折返'),('mixedFlac','AAC 与 FLAC'),('mixedMp3','AAC 与 MP3'),
                      ('mixedRecovery','MP3 断流后重新跟随 AAC')]:
        now=current[key]
        array_rows.append([label,old_array.get(key,{}).get('spreadMs','—'),now['spreadMs'],
                           now.get('stereoLagMs','—'),now.get('correlation','—')])
    reentry_rows=[]
    for mode,label in [('plain','立体声'),('hrtf','原版定向音频')]:
        row=reentry['summary'][mode]
        reentry_rows.append([label,f"{row['medianClockMs']:.1f}",f"{row['medianRawMs']:.1f}",
                             f"{row['medianMs']:.1f}",f"{row['minMs']:.1f}–{row['maxMs']:.1f}"])
    examples=results['path-examples']['clips']
    modes=['Light','LightHrtf','','Hrtf']
    matched=[[title,MODES[examples[k]['route']],*(db(examples[k+suffix]['panDb']) for suffix in modes)]
             for k,title in (('open','开门'),('east','左侧门洞'),('west','右侧门洞'),('over','矮墙'),
                             ('corner','L 形转角'),('blockedCorner','转角封路'))]
    perspectives=results['listeners']['scenes']
    listener_rows=[]
    for key,label in [('defaults','两端默认开启追踪'),('phoneOff','乙关闭追踪'),('both','乙重新开启追踪'),('oneClosed','只封甲侧开口'),
                      ('swapped','两侧门洞换边'),('rawWest','甲关闭补偿'),('rawEast','只把甲侧门洞换回'),
                      ('localOnly','甲恢复补偿并关闭追踪')]:
        a,b=(perspectives[key][p] for p in ('desktop','pojav'))
        out=a['audio']
        listener_rows.append([label,MODES[a['route']],db(out['panDb']),db(out['treblePanDb']),out['rightDelayFrames'],
                              MODES[b['route']],db(b['audio']['panDb'])])
    trial_info=results['trial']
    rejected=trial_info['pairs']['client']['missing']
    migration=results['tuning-upgrade']['observations']
    new_registry=migration['missing']
    assert len(rejected)==12 and len(new_registry)==7
    pair=trial_info['pairs']['server']
    deltas=[pair['end'][k]['pos']-pair['start'][k]['pos'] for k in ('-1','0')]
    trial_rows=[['旧通用客户端与新专服','注册同步被拒绝','—','—','—'],
                ['新客户端与旧通用专服','进服、播放与取碟通过',*deltas,
                 sum(n for url,n in pair['requests'].items() if url.startswith('/signal/'))]]
    station=results['stations']['readings']
    receivers=results['receiver-hall']
    receiver_spread=max(row['maxSpreadMs'] for row in receivers['listeners'].values())
    receiver_pack=results['receiver-pack']
    traffic=receiver_pack['network']
    requests=[n for url,n in traffic['stopped']['requests'].items() if url.startswith('/signal/')]
    assert requests==[1,1] and not traffic['waiting']['requests'] and not traffic['stopped']['active']
    assert traffic['first']['active']==traffic['second']['active']==receiver_pack['receivers']+1
    jobs=results['station-restart']['decks']
    durations=[int(re.search(r'total=(\d+)',station[k])[1])//20 for k in ('binding','grouping')]
    restore_rows=[['先插入跟随盘，等待主控','0','未插入']]
    restore_rows.extend([label,*re.findall(r'ticks=(\d+)',jobs[k])] for k,label in
                  [('initial','停服前'),('expired','重启并快进 600 刻，主控已过期'),
                   ('afterRestart','重新插入主控'),('active','继续播放'),('finished','自然结束')])
    remote=results['master-transport']
    bank=results['master-bank']
    bank_rows=[]
    for key,label in [('near','主控旁'),('far','主控水平距离 74 格')]:
        listener=bank['listeners'][key]
        state=listener['mix']
        bank_rows.append([label,*(int(re.search(word+r'=(\d+)',state)[1]) for word in ('tracked','channels','feeds')),
                          len(listener['heads']),listener['spreadMs']])
    transport_rows=[[label,*remote['observations'][key]] for key,label in
                    [('joined','下界主控开始播放'),('reloaded','主控区块恢复模拟'),('restart','专服重启后')]]
    def baseline(key):
        return json.loads((E/'baseline'/(key+'-previous.json')).read_text())
    waves=['wall','wall-hrtf']
    recordings=[data['levels'] for name in waves for data in (baseline(name),results[name])]
    wall_rows=[]
    for key,label in [('air','无遮挡'),('stone1','一层'),('stone2','两层'),('stone3','三层'),('stone6','六层'),
                      ('bore','六层正面打通'),('side','单层侧门'),('java3','三层，Java 回退'),('off','三层，关闭追踪')]:
        wall_rows.append([label,*(db(levels[key]['deltaDb']['rms']) for levels in recordings),
                          *(db(recordings[1][key]['deltaDb'][band]) for band in ('bass','treble'))])
    taps=results['wall-taps']['clips']
    old_taps=baseline('wall-taps')['clips']
    attack_rows=[]
    for key,label in [('wall-start','立体声'),('wall-start-hrtf','原版定向')]:
        for suffix,doc in [('改动前',baseline(key)),('新版',results[key])]:
            starts=doc['starts']
            attack_rows.append([label+' · '+suffix,*(r['peak'] for r in starts),
                                sum(r['over100'] for r in starts),sum(r['windows'] for r in starts)])
    materials=results['materials']
    material_rows=[]
    for k,label in [('air','空气'),('glass','玻璃'),('oak_planks','橡木木板'),('stone','石头'),('white_wool','白色羊毛'),
                    ('iron_block','铁块'),('bookshelf','书架'),('honey_block','蜂蜜块'),('sand','沙子'),
                    ('packed_ice','浮冰'),('glassWool','玻璃与羊毛'),('woolGlass','羊毛与玻璃'),('glassAir','玻璃夹空气'),
                    ('water','玻璃夹水'),('lava','玻璃夹熔岩')]:
        x=materials['readings'][k]
        material_rows.append([label,x['layers'],f"{x['liquidMetres']:.2f}",f"{x['loss']:.3f}",
                              db(materials['levels'][k]['highLowDb'])])
    bass=results['bass']
    bass_rows=[]
    for label,key in [('原版 HRTF','hrtf'),('开启低频补偿','corrected'),('旁路复核','bypassed')]:
        bass_rows.append([label,*[db(sum(v[i] for v in bass['diffDb'][key].values())/8) for i in range(8)],
                          db(bass['meanBassDb'][key])])
    timings=paths['timings']
    moving=timings['moving']
    timing_rows=[[title,rec['ticks'],rec['idle'],rec['meanUs'],rec['p95Us'],rec['maxUs'],rec['maxReads'],rec['deferred']]
        for key,title in TIMES.items() for rec in (timings[key],)]
    hw=geometry['hardware']
    jvm={r['rays']:r['medianUs'] for r in geometry['java']['firstHits']}
    device_rows=[[r['rays'],jvm[r['rays']],*(r[k]['median'] for k in ('cpu','resident','updated'))] for r in hw['tests']]
    small=next(r for r in device_rows if r[0]==24)
    step=next(r for r in device_rows if r[0]==4)
    native=results['native-benchmark']
    bench=[]
    for run in native['runs']:
        speed=run['avx2']['speedup']
        bench.append([run['hz'],run['voices'],'变化' if run['moving'] else '固定',
            *(f"{run[k]['oneCorePercent']:.3f}%" for k in ('java','scalar','sse2','avx2')),f'{speed:.2f} 倍'])
    checked=sum(row['checked'] for row in native['runs'])
    short=results['path-benchmark']
    actual=[]
    for trial in short['runs']:
        actual.append([trial['voices'],'切换' if trial['moving'] else '固定',round(trial['frames']*1000/short['hz'],2),
            *(f"{trial[key]['oneCorePercent']:.3f}%" for key in ['java','native']),
            f"{trial['speedup']:.2f} 倍",trial['native']['p99Us'],trial['native']['heapBytesPerBatch']])
    short_count=sum(r['checked'] for r in short['runs'])
    footprint=results['room-footprint']
    sizes=[[r['rate'],f"{r['seconds']:.1f}",*(f"{r[k]['total']/1048576:.3f}" for k in
             ('nativeOpen','nativeWet','javaOpen','javaWet','nativeSwitch'))] for r in footprint['runs']]
    state_samples=sum(r['checked'] for r in footprint['runs'])
    live=results['sound-cost']
    saving=100*(1-live['summary']['native']['oneCorePercent']/live['summary']['java']['oneCorePercent'])
    change=f'降低 {saving:.1f}%' if saving>0 else f'增加 {-saving:.1f}%' if saving<0 else '保持不变'
    live_rows=[]
    for mode,label in [('dry','关闭混响'),('light','轻量混响'),('java','路径追踪与 Java 混响'),
                       ('native','路径追踪与原生混响')]:
        item=live['summary'][mode]
        values=[r['oneCorePercent'] for r in live['samples'] if r['mode']==mode]
        live_rows.append([label,{'java':'Java','dry':'—'}.get(mode,live['backend']),
                          f"{item['oneCorePercent']:.3f}%",f'{min(values):.3f}–{max(values):.3f}%',
                          item['sampleUs'],item['maxReads']])
    pulse=results['pulse']
    old_pulse=json.loads((E/'baseline/pulse-previous.json').read_text())['runs'][0]
    ranges=[-v for v in old_pulse['positionErrorsMs'].values()]
    pulse_rows=[[i,r['stallMs'],r['queuedMs'],max(map(abs,r['positionErrorsMs'].values())),r['replaced'],
                  r['windows'],r['silentWindows']] for i,r in enumerate(pulse['runs'],1)]
    workers=results['workers']
    original=json.loads((E/'baseline/workers-previous.json').read_text())
    blocked_rows=[]
    for before,after in zip(original['runs'],workers['runs'],strict=True):
        playing=lambda r:sum(state=='playing' for _,state in r['states'])
        blocked_rows.append([after['targetMs'],after['voices'],playing(before),playing(after),
                             before['silentWindows'],after['silentWindows'],after['replaced']])
    game=acoustics['output']
    factor=lab['comparison']['inGame65']
    def show(x):return '—' if x is None else x
    rooms=[[title,show(r['firstReturnMs']),show(r['lowSeconds']),show(r['midSeconds']),show(r['highSeconds']),
        r['deltaDb'],lab['samples'][k+'Old']['deltaDb']] for k,title in ROOMS.items() for r in (lab['samples'][k],)]
    old=lab['comparison']['previousJar']
    history=lab['history']
    replay=history['replay']
    assert set(replay)=={key+'Old' for key in ROOMS}|{'hallOldFull'}
    replay_delta=max(r['maxDeltaLsb'] for r in replay.values())
    replay_ppm=max(abs(r['energyDeltaPpm']) for r in replay.values())
    archive='用 1.0.3 正式客户端重算' if history['referenceClientSha256'] else '从离线试听页还原'
    cross=results['native-cross']
    matching=sum(r['matchingSamples'] for r in cross['checks'].values())
    assert cross.get('totalMatchingSamples',matching)==matching and cross.get('mismatchingSamples',0)==0
    for device in ('desktop','pojav'):
        settings=results['platforms']['runs'][device]
        assert all(settings[step]['pathTracing'] for step in ('fresh','migrate','reset')),device
        assert not settings['saved']['pathTracing'] and not settings['reopen']['pathTracing'],device
        assert settings['reset']['beamShader']==(device=='desktop'),device
    mp=results['http-multiplayer']
    add=results['zstdnet']
    jade=results['jade']
    meta=results['metadata']
    grant=results['grant']
    pack=results['pack']
    code=(E/'junit/TEST-dev.limao.cloudvinyl.MixPacketTest.xml').read_text()
    before,start,clock=map(int,re.search(r'previous JSON=(\d+), start=(\d+), timing=(\d+)',code).groups())
    frames=results['frame-stalls']
    loss=results['recovery']
    retry=results['retry']
    assert set(results['workbench']['finalInventory'])=={
        'cloudvinyl:'+name for name in ('blank_record','engraver','binder','channel_station','spotlight','unsealer')}
    prior=json.loads((E/'baseline/items-1.0.0.json').read_text())
    versions=[results[k]['jei'] for k in ('items-older','items')]
    def checkset(title,keys):
        return [title,' · '.join(link(name,f'{item}（{len(results[name]["checks"])}）') for name,item in keys)]
    features=[
        checkset('操作与本机资料',[('interactions','交互与报错'),('library','收藏与历史'),('song-filter','过滤'),('preview-focus','试听独占')]),
        checkset('物品和配方',[('admin','OP 编辑'),('workbench','工作台'),('engraver','刻录机'),('cabinet','典藏外观'),('cabinet-pack','整合包材质')]),
        checkset('接收盘与频道换歌',[('tuner-panel','调谐面板'),('receiver-hall','双人换歌'),('receiver-locks','绑定与掉落'),('receiver-restart','跨维度重启'),('receiver-pack','整合包接收盘'),('tuning-upgrade','1.0.3 频道升级'),('pack-retry','整合包重试')]),
        checkset('设备与声音',[('stations','铭刻与调谐'),('station-policy','标准版权限'),('station-restart','频道恢复'),('master-bank','32 张满组'),('master-transport','跨维度主控'),('ceiling','吊装与旧频道实测'),('hall-loops','七台混合音质循环'),('materials','材质与调试线'),('path-keys-pack','整合包按键'),('bass','原版低频补偿')]),
        checkset('隔墙与起播',[('wall','普通立体声'),('wall-hrtf','定向音频'),('wall-start','七台同时起播'),('wall-start-hrtf','七台定向起播'),('wall-taps','试听录音')]),
        checkset('物品索引',[('items-older','较早的 JEI'),('items','当前实例的 JEI'),('items-pack','整合包 JEI')]),
        checkset('多人状态',[('http-multiplayer','回环传输'),('local-multiplayer','本地输入'),('restart','重启补领'),('upgrade','旧存档升级'),('trial','旧包兼容边界')]),
        checkset('播放',[('direction','设备切换'),('subtitles','原版字幕'),('many-boxes','多台混播'),('recovery','断声恢复'),('retry','调谐组自动重试'),('pulse','长帧校时'),('workers','后台任务占满')]),
        checkset('暂停和焦点',[('pause','暂停'),('focus-plain','基础环境'),('focus','Dynamic FPS'),('focus-pack','整合包')]),
        checkset('声音传播',[('quality','格式与空间'),('paths','门、墙与转角'),('paths-hrtf','定向音频与长帧'),('listeners','两名听众'),('sound-cost','游戏声音线程'),('path-examples','同位置录音')]),
        checkset('可选联动',[('jade','精简 Jade'),('jade-pack','整合包 Jade'),('zstdnet','ZstdNet')])]
    text=f'''# CloudVinyl {VERSION} 验收报告

本次在 Linux x86-64、Java 25 和 Minecraft Java 版 26.2 的隔离环境中测试。单人游戏和局域网房主使用客户端包，独立服务器使用专服包。每个实例只装一份。下表列出本次核对的两个文件。

{files}

**{count} 项单元测试通过**，共 {len(units)} 个测试类。{server_count} 组专服组合每组通过 {game_count} 项云胶唱片 GameTest 和 1 项原版自检。{client_count} 组客户端组合通过。Loader 0.19.2 按预期拒绝启动。可在[截图清单](evidence/screenshots.json)核对 {shots} 张[游戏截图](实机截图.md)的来源和摘要。

客户端兼容性与界面测试使用独立显示环境。测试环境的帧率上限和渲染设备会影响截图中的帧率。Vulkan 和 OpenGL 实测见[发布验证](发布验证.md)，旧版对照见[演出验收](演出验收.md)。[调谐验收](调谐验收.md)保留了预览版的操作画面，当前包的调谐数据见下文。

## 曲库与声学追踪

**升级**　1.0.5 客户端加入本版专服、本版客户端加入 1.0.5 专服均通过。两组都能同步播放标准版和典藏版，跨过一次进度校时，逐张取盘后没有残留声道。[双向联机记录](evidence/rolling.json)

**界面**　[曲库](evidence/library-layout.json)覆盖七种缩放后尺寸。3× 缩放下，1366 × 768、1920 × 1080 和 2560 × 1440 分别可见 5、7、8 首歌。检查右键菜单、搜索光标、浏览位置、键盘进度和音量控制。另有[个人设置](evidence/release/settings.json)进服前后十二组布局，检查三个标签页的鼠标点击、键盘切换、撤销、重做、预设与自定义恢复。

**声音**　用[八段立体声敲击](声学对比试听.html)对照不同高度的庭院、街巷和雨棚。录音取自游戏混音器，使用同一段合成输入。实机测量覆盖一台与七台唱片机、五档设置、每档三轮移动。[原始测量](evidence/acoustics.json) · [隔离算法基准](evidence/preset-benchmark.json) · [Java 与原生处理对比](evidence/pcm-sweep.json)

## 自定义音乐、射灯和解印台

- **上传文件和直链**　[服务端测试](evidence/junit/TEST-dev.limao.cloudvinyl.AudioFilesTest.xml)检查两类刻录权限、上传配额、分块次序、摘要校验、同文件复用和替换失败时恢复旧地址。[客户端测试](evidence/junit/TEST-dev.limao.cloudvinyl.client.CustomMediaTest.xml)用合成样本检查 MP3、M4A、Ogg、WAV、FLAC、分片 AAC、损坏文件、续传和重复读取。回环服务只能验证已设置的响应条件，外站链接的有效期与可达性仍取决于提供方。
- **同曲跟随盘**　GameTest 让旧标准版跟随盘在播放中加入典藏主控。上传文件用例的旧时长为 5.2 秒，直链用例为 0.5 秒，主控均为 1.5 秒。两台按主控的时长同步停播。发给新听众的曲目信息保留原音源和版本，盘上的原始数据不变。
- **射灯与动作**　GameTest 检查调谐、拆装后保留频道、主控换曲、默认亮度 5 和取出主控后熄灯。[鼓点测试](evidence/junit/TEST-dev.limao.cloudvinyl.client.BeatTrackTest.xml)用合成信号检查变速、停顿、摆动与单向旋转。实际歌曲的节拍识别和不同设备的音画延迟仍需分别试听。
- **解印台**　GameTest 检查他人不能抹掉绑定、工作中保存和恢复、完成后保留歌曲与自定义名称。成叠的接收盘每次处理一张，得到一张空白唱片。

## 铭刻台与调谐台

**接收盘和取盘权限**　[调谐面板](evidence/tuner-panel.json)测试覆盖背包变更、权限重载和解除确认。[两人联机](evidence/receiver-hall.json)时，插入新曲目的主控立即接管，取走旧主控不会打断播放。两位听众共记录 {len(receivers['listeners'])} 组读数，单个客户端内同时出声的位置之间最大进度差为 {receiver_spread} 毫秒。换掉播放失败的主控后，两端都停止对旧曲目的重试。[跨维度重启](evidence/receiver-restart.json)后旧主控没有抢播。

[生存挖掘和爆炸](evidence/receiver-locks.json)实测中，绑定期间只有绑定者或 OP 可以取盘。直接拆除时，绑定主控盘和随主控绑定的接收盘都不会掉出。生存模式用斧头拆机仍会掉出机身。停播解锁后再拆接收盘所在的唱片机，机身和接收盘各掉一件。

[整合包测试](evidence/receiver-pack.json)布置 {receiver_pack['receivers']} 个接收位置。等待主控时没有音频请求。起播后服务端记录 {traffic['first']['active']} 台活跃唱片机，客户端跟踪 32 台，同时播放 7 个声源。切换两首曲目时每首只请求一次合成音频。[整合包故障恢复](evidence/pack-retry.json)中，同一曲目的 32 个位置共享一次重试。

**同曲编组**　新建同曲频道时，第一张有曲唱片成为主控，其余同曲唱片为跟随盘。测试先插入跟随盘，检查没有声音请求、播放红石信号或播放进度。插入主控后全组起播，中途加入的唱片跟随当前进度。主控停止时跟随盘归零，留在唱片机内。另测了同歌异组、异歌、重复主控、换位置、破坏机器和存档编解码。旧频道没有调谐顺序，保留旧行为，重新调谐即可指定主控。

[主控背包金冠](screenshots/station-master-item.png) · [跟随唱片](screenshots/station-follower-item.png) · [Jade 等待提示](screenshots/station-waiting.png) · [唱片机标记](screenshots/station-locked.png)

**标准版设备权限**　标准版铭刻、调谐和解印各有独立开关，默认关闭。空白唱片调谐默认开启。铭刻台与调谐台另测了两项权限的四种组合、旧配置迁移和重载。普通玩家无法改动开关。关闭权限后可以退回未开工的混合批次，已开工的批次仍能完成。设备使用权限与工作台合成开关独立。[默认设置](screenshots/station-policy-default.png) · [权限测试](evidence/station-policy.json) · [拒绝与退回记录](evidence/station-policy.txt)

本次操作中，铭刻耗时 **{durations[0]} 秒**，两张同曲唱片编组耗时 **{durations[1]} 秒**。两项均在 15–30 秒内。第二张唱片接入时，服务端读到同一进度 {station['joinedTicks']} 刻。两轮跨越循环边界时各自保持同步，两位玩家各请求一次授权和一份合成音频。测试还覆盖纯有曲盘首次编组时拒绝混曲、取消退回、禁止非所有者及漏斗取碟。绑定唱片机可以拆除，直接拆除会销毁绑定唱片。

在独立临时世界中进行两次保存、关服和重启。先放未绑定的标准版，再放带个人循环标记的同曲典藏版，实际卸载过设备所在区块。恢复后标准版仍是主控。重启后让无人在线的服务器快进 600 刻，再登入时两台都停止，未请求音频。重新插入主控后两台同时播完。跟随盘上的个人循环标记不会延长主控播放时间。

{table(('观测点','典藏跟随盘（刻）','标准主控盘（刻）'),restore_rows)}

[设备与权限](evidence/stations.json) · [Jade 与播放记录](evidence/stations.txt) · [重启数据](evidence/station-restart.json) · [区块和服务器日志](evidence/station-restart.txt) · [Jade 方块设置](screenshots/station-options.png)

### 32 张满组与收听范围

连续潜行右键装入 32 张同曲唱片。第 33 张被拒绝并保留在首个背包格。空手启动，{bank['durationTicks']//20} 秒后完成。先只留 31 个空格，整组仍在台内。腾出空间后一次取回 1 张主控和 31 张跟随，最先放入调谐台的唱片带金冠，原先多出的一张没有频道标记。

让 31 张跟随盘先进入原版唱片机。两名玩家均未请求音频。右键插入主控，32 台在服务端的进度一致。第二名玩家位于主控收听范围外，仍听见身边五台跟随唱片机。两台客户端均开启原版定向音频，每人只取一份本地合成信号。表中进度差分别在单台客户端内测量。

{table(('听者','跟踪位置','出声位置','音频流','采样次数','最大进度差 ms'),bank_rows)}

玩家右键取出主控后，31 张跟随盘全部留在机器中且进度归零。两名玩家的云胶音频通道、解码窗口和缓冲池全部清空。[实测数据](evidence/master-bank.json) · [逐机进度、声道与请求](evidence/master-bank.txt)

### 跨维度主控

下界一张循环主控，主世界两张同频道跟随盘，另加一张同歌不同频道的跟随盘。每次先读两台主世界唱片机，再用原版指令读下界主控，最后再次读主世界。两张同频道唱片每次都同刻，主控读数落在前后两次读数之间。另一频道全程为零。

{table(('观测点','跟随盘第一次（刻）','下界主控（刻）','跟随盘第二次（刻）'),transport_rows)}

单独卸载主控区块，两台跟随唱片机停止且保留唱片，客户端的声音和解码缓冲清空。重新加载后两台自动跟上，共用一个解码窗口。首次播放请求一份测试流，重载额外请求 {remote['requests']['reloaded']['/signal/900001']-1} 份。重启服务器并换用新客户端后请求一份。服务端全程没有媒体请求。测试用原版指令控制下界区块加载，模组不强制加载区块。[跨维度读数](evidence/master-transport.json) · [双进程日志](evidence/master-transport.txt)

### 天花板唱片机与同频道出声时间

在净空 **43 × 31 × 14 格**的木质大厅里，把唱片机吊在顶板下，玩家站在它正前方。旧试玩包把净高估成 {earlier['scenes']['face']['ear']['height']:.0f} 格，显示「室内」。本次在机器前、地面和贴顶位置听到的处理结果都是「音乐厅」，净高均为 {ceiling['scenes']['face']['ear']['height']:.0f} 格。把唱片机嵌入顶板后，在它前方和正下方也得到同一结果。拆墙留下四柱敞棚、移走屋顶、另建小屋，依次识别为山壁、旷野和室内。

以下使用**没有主控标记的历史频道**，用于复核升级兼容性。首张取走后其余唱片继续播放。固定种子的白噪声在同一客户端播放，每项从原版声音引擎连续读三次，取同频道内最早和最晚位置之差的最大值。两台分别在左右两侧时，另用双声道混音录音的互相关峰核对实际出声时间。两台相距 24 格，后放入一张时，录音时间差绝对值从 **{abs(old_array['late']['stereoLagMs']):g} 毫秒**降到 **{abs(current['late']['stereoLagMs']):g} 毫秒**。

{table(('操作','旧包游标差 ms','本版游标差 ms','录音差 ms','相关系数'),array_rows)}

横线表示该项未测。混合音质时只比较 5.5 kHz 以下的共同频段。两份编码使用同一段原始信号，MP3 有有效的前导标记。零值表示本次采样未测出差异。不同母带、缺失延迟信息的文件、其他耳机和不同玩家设备仍可能存在偏差。另一个频道及未调谐的同曲唱片均保持独立进度。

七台同曲同档、取出重插、丢失声源、切换输出和重进范围，合计一次资料查询、一次授权和一次音频传输。混编增加另一档的授权和音频传输各一次。模拟 MP3 输入停传 3530 毫秒时，该路累计补入 {gap['19']['silence']} 毫秒静音，正常 AAC 声源补入 {gap['-5']['silence']} 毫秒。两路恢复后仍沿用各自的原始响应。全部取出后另行启动嵌顶测试，单独计数。

七台同频道的 {survey['ticks']} 个采样刻里，空间测量平均 {survey['meanUs']} 微秒，P95 为 {survey['p95Us']} 微秒。{survey['idle']} 刻没有读取方块，单刻最多读取 {survey['maxReads']} 次。这里仅统计客户端空间采样和计算。

[旧包实测](evidence/baseline/ceiling-previous.json) · [本版实测](evidence/ceiling.json) · [声源游标和网络请求](evidence/ceiling.txt)

### 大厅内连续循环和取碟

在同一座带舞台的大厅里，五台唱片机吊在天花板下，两台放在地面。先插入带循环标记的典藏版，再让另外六台中途加入。五张典藏版使用 48 kHz FLAC，两张标准版使用 44.1 kHz AAC。五台典藏版显示声路，逐台读取 OpenAL 确认所有正在播放的声源都使用原版定向音频。

{table(('每轮操作','HRTF 声源数','采样次数','最大进度差 ms'),loop_rows)}

每轮 {loops['periodMs']//1000} 秒，三轮合计一次资料查询、两次授权和两份音频。第三轮采样结束时，主控和对侧跟随盘同为第 {stop_tick} 刻。所有者在本轮中途右键取回主控，六台跟随唱片机一起停止，客户端在播通道和音频缓冲归零。外部测试工具从发出交互到读完背包、方块和混音状态共耗时 {loops['stopCheckMs']} 毫秒，包含多次指令往返。表中测量各台的进度差，未测量停播延迟或循环交界处的停顿时长。

[实机画面](screenshots/tuned-hall.png) · [三轮采样](evidence/hall-loops.json) · [HRTF、取碟与请求记录](evidence/hall-loops.txt)

## 声音路径与听感

### 石墙厚度与门洞

[离线听七种布局](隔墙试听.html) · [立体声实测](evidence/wall.json) · [定向音频实测](evidence/wall-hrtf.json) · [旧立体声](evidence/baseline/wall-previous.json) · [旧定向音频](evidence/baseline/wall-hrtf-previous.json)

固定 17 × 19 格木室、净高 8 格，听者与典藏唱片机水平相距 11 格，耳朵比声源高 1.12 格。使用相同服务器及固定种子的 48 kHz 白噪声。每次只改变墙体或表中标出的客户端设置。混响强度 65%，原版负责距离衰减。下表为每种输出相对自身无遮挡时的电平变化，单位为 dB。数值越低，衰减越多。最后两列只取新版普通立体声，频带分别为 80–360 Hz 和 6.5–11.5 kHz。

{table(('布局','原立体声','新立体声','原定向','新定向','新低频','新高频'),wall_rows)}

六层实心墙后，立体声的 16 位输出均方根已降至 {recordings[1]['stone6']['rms']}，接近量化底噪。此时高频读数只能说明剩余能量很低。正面打通一格宽、三格高的通道后，直接声恢复。侧门位于中心线左侧三格，开启追踪后声音从开口方向传来。各客户端在十一种状态之间始终使用同一个播放游标、一次授权和一份本地信号。关闭追踪后回到轻量混响。

试听页使用偏低频的合成噪声脉冲，保留原始响度。六层墙的立体声变化由 {db(old_taps['plain']['stone6']['deltaDb'])} 降至 {db(taps['plain']['stone6']['deltaDb'])} dB，定向音频由 {db(old_taps['hrtf']['stone6']['deltaDb'])} 降至 {db(taps['hrtf']['stone6']['deltaDb'])} dB。输入频谱与上表不同，因此不应直接比较绝对数值。[两名听者](evidence/wall-taps.json) · [旧版对照](evidence/baseline/wall-taps-previous.json) · [设备与请求日志](evidence/wall-taps.txt)

### 七台同时起播

六层密封石墙后同时插入七张同曲典藏唱片。每种模式重新插入三次，从插碟前开始录音，每 25 毫秒统计一次双声道均方根。下表前三列是各轮的绝对采样峰值，16 位满刻度为 32767。后两列合并三轮统计。起播对照使用已修正持续隔墙衰减、尚未处理第一批音频的中间构建，和上表的旧客户端分开记录。

{table(('构建与设备','第一次','第二次','第三次','均方根超过 100 的窗口','全部窗口'),attack_rows)}

旧实现有时来不及在首批音频进入播放队列前处理遮挡。新版在获取授权期间先测声路，第一批音频入队前再核对直达路径。正式版六次起播均满足峰值小于 350、无均方根超过 100 的窗口，且最大窗口均方根低于稳定段中位数的四倍。一次起播只取一份音频。[立体声](evidence/wall-start.json) · [定向](evidence/wall-start-hrtf.json) · [旧立体声](evidence/baseline/wall-start-previous.json) · [旧定向](evidence/baseline/wall-start-hrtf-previous.json) · [播放记录](evidence/wall.txt)

### 材质和液体

客户端使用 USS-Shenzhou/Channel 提交 257ba0c2 的 121 组方块声音类型参数与默认值。路径和播放处理参考其 RayTraceCalculator 与 SpeakerAudio。直达声按实际穿过的实体厚度累计衰减，反射按路径长度平方倒数加权，密封且没有连通反射路径时不再向混响发送信号。岩洞的长路径额外计入后段扩散。水和熔岩按实际液面分开计算。客户端本地处理，保留每台的原版定位、音量和频道时钟。[实现、数据来源与许可](开发与测试.md)

同一位置使用相同宽带合成信号，表中高低频比来自实际游戏输出。数值越低，高频相对越弱。损耗列是声路计算的内部无量纲数值，液体长度以格为单位。材质系数用于游戏模拟，未经现实建筑声学标定。

{table(('声路介质','层数','液体长度','损耗','高低频比 dB'),material_rows)}

按 F3 + 8 时记录到 `{materials['views']['on']}`，只出现一份声路标签。关闭后回到零线、零标签，快捷栏位置不变。切换材质与绘制共用同一测试流。[实机绘制](screenshots/acoustic-water.png) · [材质数据](evidence/materials.json) · [操作记录](evidence/materials.txt)

另在包含 {keys['packMods']} 个其他模组文件的洌泉副本里，通过 XTest 将键盘事件送入游戏窗口。按住 F3 和上排 8 超过一秒只切换一次，松开后再次组合按键会关闭声路。两次操作均未改变快捷栏或打开调试信息，单按 8 正常选择第八格。绘制开关没有触发新的媒体请求。[洌泉画面](screenshots/acoustic-pack.png) · [按键读数](evidence/path-keys-pack.json) · [游戏日志](evidence/path-keys-pack.txt)

### 原版定向音频的低频响应

以普通立体声为参考，在同一设备上每隔 45° 放置一次单声道合成声源。每个角度测量 24 个频率的双耳平均功率，表中是各方向分贝差的算术平均值。最后一列为所列八个频点的平均值。关闭游戏定向音频后另做旁路检查。

{table(('处理方式',*map(str,bass['tonesHz'][:8]),'平均 dB'),bass_rows)}

本机低频平均偏差从 {bass['meanBassDb']['hrtf']:.3f} dB 变为 {bass['meanBassDb']['corrected']:.3f} dB。额外验证原版石头和蜜蜂音效、同文件的界面与音乐旁路、缓存隔离和重载。此结果只适用于本次 OpenAL Soft 输出和设置。[频率与角度](evidence/bass.json) · [通道与请求](evidence/bass.txt)

### 门和转角

[戴耳机打开声音路径试听](环境试听.html#paths) · [查看开关](screenshots/path-enabled.png) · [实机测量](evidence/paths.json) · [定向音频测量](evidence/paths-hrtf.json)

测试在同一个专服世界中改变门、墙和转角。唱片机在玩家正前方，关上橡木门使高低频能量比下降 {closed:.2f} dB，封为石墙下降 {solid:.2f} dB。改变墙上唯一门洞的位置后，主声道左右对换。恢复轻量混响，声音重新指向原位置。下表使用原版双声道输出，未打开 HRTF。

{table(('场景','主要声路','高低频比 dB','右相对左 dB','估计额外路程折算 ms'),routes)}

高低频比取 6.5–11.5 kHz 与 240–1200 Hz 的平均谱能量比，使用 32 毫秒窗口取中位数。右相对左为两声道 RMS 比的分贝值，负值表示左侧更强。额外路程按每秒 343 格换算，用于塑造反射和声音方向。隔墙显示 0 代表未选到可连接的间接路径。

本轮从发出关门命令到音色持续变化约 **{latency} 毫秒**，包含命令传送、回环同步、方块更新、游戏声道中已排队的数据及窗口检测。结果取自一次连续测量。每台机器使用一个原版声源，声路转向时维持原始半径。复杂掩体可能遗漏路径，不对每个反弹点分别做 HRTF。

另开原版定向音频，实测低墙上方能通过天花板反射，封到顶后切换为隔墙。把门洞移到听者左右，右相对左分别为 {hrtf['levels']['east']['panDb']:.2f} 和 {hrtf['levels']['west']['panDb']:.2f} dB。七台典藏机混播三首合成测试信号，追踪开启、切到轻量、重新追踪、关闭混响、恢复混响时各制造一次 1.75 秒长帧，七个播放游标保持不变，三首各使用一次音频请求。

### 同一台唱片机，两名听众

甲乙站在同一台典藏唱片机的两侧，都正对唱片机，水平距离均为 7 格。两侧各有一堵墙，门洞起初都在世界坐标的东侧。甲用原版定向音频，乙用普通立体声并模拟 Android 启动器标记。两个客户端分别记录原版声音输出，下面的数值表示右声道相对左声道的分贝差。

{table(('操作','甲声路','甲全频 dB','甲高频 dB','甲右耳延迟（采样）','乙声路','乙全频 dB'),listener_rows)}

甲的高频列取 1.2–6 kHz。右耳延迟来自 48 kHz 双声道互相关，正值表示左耳先到。恢复近似居中的低频会缩小全频声级差。早期测量在右侧门洞录得 0.77 dB，低于旧的全频 1 dB 判据。为区分低频能量和方向变化，复测追加同一开口关闭补偿的对照，保留未补偿时双侧全频差大于 1 dB 的要求。开启补偿时另核对全频方向、两个频段和双耳时差。两侧门洞的高频差与各自关闭补偿时相差均小于 0.6 dB，时差变化不超过一个采样。

两人朝向相反，首次进入时都已开启路径追踪，同侧门洞把声音分别引向两人的左耳和右耳。乙关闭追踪时，甲仍听到绕过门洞的声音。只封一边时，另一人仍能听到来自门洞的声音。每人全程各用一次授权和一次音频请求，改变个人设置、封墙和换边均保留播放游标与音量衰减距离。[双客户端录音读数](evidence/listeners.json) · [设备和请求记录](evidence/listeners.txt)

### 同一站位比较两项开关

让两名玩家重叠站在同一格，视角一致。两端均使用 65% 强度，一端开启 Minecraft 定向音频，另一端使用普通立体声。每个场景分别录下轻量混响和路径追踪两种状态。下表数字为三秒合成敲击的右声道相对左声道电平，单位是 dB。与上面的连续噪声测量相比，输入信号和分析窗口均有差异。

{table(('场景','开启后的声路','轻量立体声','轻量定向','追踪立体声','追踪定向'),matched)}

在[声音路径试听](环境试听.html#paths)选「左侧门洞」，点第一行「依次听」比较轻量混响和路径追踪。接着点第二行「依次听」比较定向音频关和开。矮墙和直达声的左右电平可能接近，听感差异更多体现在频谱和尾音。每段录音都保留原始左右声道，打包时还原文件并核对摘要和声道能量。[32 段实机读数](evidence/path-examples.json) · [声道与请求](evidence/path-examples.txt)

### 七台唱片机的耗时

{table(('场景','刻数','零读取刻数','平均 μs','P95 μs','最大 μs','最多读取方块','预算中止次数'),timing_rows)}

本机移动时平均 {moving['meanUs']/1000:.4f} 毫秒每刻，P95 即第 95 百分位为 {moving['p95Us']/1000:.4f} 毫秒。计时只覆盖游戏线程内的声学采样和几何求解，排除解码、混音、网络和渲染。表内零读取包括没有新采样任务的游戏刻。0.30 毫秒为目标，每 64 次读取检查一次，硬性限制为每刻最多 2048 次读取。该结果不能预测所有机器的帧率。

**1.0.3 历史记录**　当时并行启动多组游戏与兼容性测试，移动 P95 曾达到 676.207 微秒，超过 600 微秒的验收线。该次记录未计入上表。CPU 繁忙时仍可能超出目标。[历史计时](evidence/baseline/paths-load-103.txt)

七台同曲错开播放时，一次授权和一次数据传输支持两份解码窗口。重新对齐后七台共用一份解码窗口，各自在本机进行空间处理。门洞变化、关闭追踪和重新启用均未新增请求。最后取碟后不再读取方块。[查看回环请求和切换记录](evidence/paths.txt)

### 同一局游戏切换四种处理方式

在同一个 Linux 客户端打开原版定向音频，七台典藏唱片机同时播放三个本地合成信号。每轮让玩家沿同一路线移动，经过带偏侧门洞的隔墙。在所有模式预热后轮换测试顺序，每种模式分别排在第一至第四位各一次。每个测量窗口持续约 3.6 秒，避开了设置界面和效果切换。全部切换后七个游标和三条音频请求均未改变。

{table(('模式','混响后端','声音线程单核中位数','四次观测范围','游戏线程采样 μs/刻','每刻最多读取'),live_rows)}

启用路径追踪后，从 Java 混响切到原生混响，声音线程单核占用的中位数{change}。数据取自 Linux 对 Minecraft `Sound engine` 线程的 CPU 计时，包含该线程的其他游戏任务。游戏线程一栏为四次平均采样耗时的中位数，两者单位不同。音频解码、OpenAL 设备混音、渲染和整机功耗均不在声音线程计时内。不能用这些数据推算游戏帧率。[16 次原始观测](evidence/sound-cost.json) · [设备和开关记录](evidence/sound-cost.txt)

### CPU 和 GPU 对照

{native['cpu']}，{hw['device']}。合成 64 × 32 × 64 格场景，以下为各批次射线首次撞击的中位耗时，单位为微秒。

{table(('射线数','Java DDA','C 对照','GPU 网格常驻','GPU 更新网格'),device_rows)}

中档预设将听者周围的 24 条共享路径拆到多刻，每刻最多推进四条。四条射线的首次碰撞，Java 为 {step[1]} 微秒，显卡网格常驻为 {step[3]} 微秒。即使一口气处理 24 条，Java 也只用 {small[1]} 微秒，显卡往返需要 {small[3]} 微秒。大批量射线可以摊薄提交和读回的成本。游戏中的声学射线由客户端 CPU 计算，无需 OpenCL。射灯的体积散射和地面投影另用图形管线，开销见[演出验收](演出验收.md)。

C 与 GPU 以相同输入逐次核对命中格，测量 {hw['samples']} 次。GPU 网格常驻一栏包含射线传入和结果读回，更新组另含 128 KiB 网格传输，均不含从游戏区块整理网格的时间。Java 使用正式射线代码和双精度坐标。完整反射路径还会检查材质、薄面和连通性。该对照只能描述这台设备和本次工作量。[几何对照原始数据](evidence/geometry.json)

## 十种环境与原生加速

[55 段离线对照](环境试听.html) · [双客户端实测](evidence/quality.json) · [混响器单独测量](evidence/room-lab.json) · [授权和声音开关记录](evidence/quality.txt)

**旧版高负载记录**　1.0.2 在环境切换时曾记录到 644 毫秒的帧间隔。1.0.3 第三次试玩包在并发压测中也出现过 528 毫秒的间隔，随后重建了播放游标，沿用原授权和音频响应。两次均未通过全程保持同一游标的检查，未计入下表。本次正式包通过相同检查。极端负载下仍可能听到短暂断续。[1.0.2 日志](evidence/baseline/quality-overload.txt) · [第三次试玩包日志](evidence/baseline/quality-overload-103.txt)

大厅在默认 65% 强度下，原版混音器中 240–580 毫秒窗口的尾音能量是 1.0.1 通用试玩版的 **{factor['energyRatio']:.2f} 倍**，提高 {factor['db']:.2f} dB。切到 100% 后，这段能量再提高到默认值的 {game['hallFull']['lateEnergy']/game['hall']['lateEnergy']:.2f} 倍。两档直达声的峰值分别为 {game['hall']['peak']} 和 {game['hallFull']['peak']}。尾音能量不能直接换算成人感知的响度倍数。天窗、低梁和玻璃墙带开口仍能识别高厅，靠近侧墙后第一组早期反射提前。

{table(('环境','首个返回 ms','低频 s','中频 s','高频 s','新版差值 dB','试玩版差值 dB'),rooms)}

三频段按合成脉冲 110–325 Hz、430–1250 Hz、3–6.4 kHz 分析，从下降 5 到 25 dB 的斜率外推衰减 60 dB 所需时间。短声没有足够拟合区间时用横线表示。差值为处理后波形减去同一原声后的能量相对于原声能量的分贝值，水下包含低通带来的变化。这组单声道对照来自游戏内实测环境参数，未经过声卡和原版空间定位。

离线页面使用同一个合成敲击。23 段单声道样本包括十种环境的新旧对照、两份满强度大厅和原声，另有八种场景各四段实际游戏双声道输出。1.0.1 通用试玩版的对照基准为 `{old}`。本轮{archive} {len(replay)} 段历史 WAV，逐份核对原始 SHA-256。当前客户端另用相同的输入和历史参数重放，首个反射的位置一致，单点最大差异为 {replay_delta} 个 16 位采样最低有效位，单段总能量的最大相对偏差为 {replay_ppm:g} ppm。试听页保留原始历史样本，未嵌入歌曲或商业空间脉冲响应。

### SIMD 开销

先按游戏启用追踪后的实际缓冲长度测量。下表使用 48 kHz 单声道，计入每台的 PCM 复制、参数过渡、处理器选择和混响。每批包含表中所列全部声源。固定组使用高厅的参数，切换组每两页更换一组实测参数，覆盖直达、天花板反射、关门、石墙、左右门洞及转角。最后一行使用慢帧时临时加长的缓冲。

{table(('路数','声路参数','每页 ms','Java 单核','AVX2 单核','加速比','AVX2 每批 P99 μs','AVX2 每批堆分配 B'),actual)}

[短缓冲基准](evidence/path-benchmark.json)使用 {short['repeats']} 个独立 JVM，各组分别预热 {short['warmup']} 批，再测 {short['iterations']} 批，表内取各轮的中位数。逐一比对 {short_count:,} 个采样点，两个实现的输出字节完全一致。P99 表示第 99 百分位线程 CPU 时间。堆分配不包含已分配的直接缓冲、原生内存、输入准备或场景求解。整机帧率和耗电取决于其他工作负载。

再用固定六分之一秒的音频页，比较更多采样率和指令集。

{table(('采样率 Hz','路数','环境参数','Java','原生标量','SSE2','AVX2','AVX2 对 Java 加速比'),bench)}

各列为所需单核时间占比，含 PCM 复制和混响。独立 JVM 运行 {native['repeats']} 轮，取各轮中位数。比较了 {checked:,} 个参照采样点，三种原生实现相对 Java 的非一致采样数均为 0。基准使用六分之一秒音频页，游戏中的声路追踪会使用更短的自适应队列。几何、I/O、解码、OpenAL 和整机耗电没有计入。

- [原生基准](evidence/native-benchmark.json) · [Java 混响压力测量](evidence/reverb-benchmark.json)。在同一游戏场景内切换 Java 和原生处理，实测大厅尾音能量相差 {100*abs(game['hallJava']['lateEnergy']/game['hall']['lateEnergy']-1):.3f}%，音频会话、解码窗口和游标均保留。
- [加载与故障回退](evidence/native-health.json)。加速关闭、JNI 访问受限、临时路径不可写和文件损坏时均使用 Java，每种情况核对 96,000 个样本。
- [跨架构测试](evidence/native-cross.json)直接从客户端 JAR 取出原生库，用相同输入和 Java 对照。{len(cross["checks"])} 组执行路径共匹配 {matching:,} 个采样点。Linux x86 与 x86-64 在本机执行，另用 QEMU 模拟仅支持 SSE2 的处理器。Windows 两种 x86 架构通过 Wine，Linux 与 Android 的 ARM64 库通过 QEMU 和 Linux 加载器。macOS 两种库只检查构建、格式和导出。未在 Windows、macOS 或 Android 真机运行游戏。
- [平台偏好](evidence/platforms.json)使用两个 Linux 桌面环境，其中一个模拟 PojavLauncher 的 Android 标记。手机和桌面在新装、旧配置缺少该项或恢复默认时都开启声学路径追踪，已保存为关闭的设置在重启后仍为关闭。原生加速独立默认开启。射灯「内置着色器」在桌面默认开启，在 Android 默认关闭。

### 七路混响缓冲占用

回放十种实测环境，每个场景持续 14 页音频。七台同时进入室内、走到旷野、在水下收听。逐页核对原生版与 Java 的输出，共 {state_samples:,} 个采样点。每 14 页读取一次七个混响器仍持有的数组和直接缓冲容量。下表单位为 MiB，时长为每个声源处理的音频秒数。

{table(('采样率 Hz','每路秒数','原生旷野','原生长尾','Java 旷野','Java 长尾','切换时两套共存'),sizes)}

走到旷野后，反射声逐渐衰减，长尾缓冲随之释放。各次重回同类场景的容量相同。运行中切换 Java 和原生混响时，两套处理器在第一批音频中共同工作，第二批结束时只保留新处理器。统计只包含混响器当前引用的数组数据区和直接缓冲容量，不含等待回收的内存、对象头、动态库、音频流、解码、设备混音和游戏其他内存。该数字不能当作整个模组的内存增量。[逐项字节数和测量范围](evidence/room-footprint.json)

## 多人播放、暂停和网络

- 双客户端分别在唱片机附近与 32 格处收听。后加入者第一次读到 {mp['lateJoinMs']} 毫秒的播放位置，两端估计的起始时刻相差 {mp['clockSkewMs']} 毫秒。进出维度和卸载区块后，恢复时读到 {mp['chunkResumeMs']} 毫秒的位置。两端是分次读取，这些值受客户端渲染与校时影响，不代表端到端听觉延迟。[回环实测](evidence/http-multiplayer.json) · [本地输入对照](evidence/local-multiplayer.json) · [实际声音通道](evidence/playback.txt)
- 原版唱片距离 64 格。两台同时播放时，各自 OpenAL 增益为 1.0，将唱片分类调到一半后均为 0.5。声道总和沿用游戏混音。分别测试[左右声道](evidence/spatial.json)、[原版 HRTF](evidence/spatial-hrtf.json)、[切换设备](evidence/direction.json)、[普通混音](evidence/levels.json)和[定向混音](evidence/levels-hrtf.json)。缩放 4 倍时，[物品名与多行字幕](screenshots/captions-item.png)分别显示在独立高度。字幕开关、同曲多位置、转身、静音和退出清理见[字幕记录](evidence/subtitles.json)。

![原地转身时两条声道的变化](evidence/direction.svg)

![同一声源在不同距离的衰减](evidence/distance.svg)

### 两台客户端实际输出的时间差

甲固定在距唱片机水平四格处。乙从范围外走入，再向远处移动。两台客户端各自将原版混音器的输出写入测试录音，使用同一段合成噪声的左声道做互相关，取最匹配位置的时间差绝对值。相对电平为乙和甲的双声道平均 RMS 之比。

{table(('输出模式','乙距声源的水平距离（格）','相对电平','录音时间差（毫秒）','相关系数'),spatial_rows)}

两台客户端在同一台电脑上通过回环地址连接。测量包含加入时机、解码、游戏声音队列和分批写入录音的影响。玩家会接上同一段播放进度，设备间仍会有时间差。这里没有测量实际耳机的输出延迟、异地网络或音源服务的响应时间。

### 同一首歌反复进出播放范围

上表的两种模式分开启动，单轮数据无法区分启动时机和定向音频的影响。为此让两台客户端在同一个世界听同一张典藏唱片，持续开启声学路径追踪。两人先离开 64 格范围，随后一前一后回到同一格。按立体声、定向、定向、立体声的顺序轮换，每组四次，每人轮流晚到。首次播放单列，后续 16 次只使用各自最初的一次授权和一条音频流。

{table(('每种模式 8 次','进度差中位数','录音差中位数','校正后中位数','校正后范围'),reentry_rows)}

单位均为毫秒。首次播放的录音差绝对值为 {abs(reentry['first']['rawLagMs']):.1f}，校正后为 {reentry['first']['differenceMs']:.1f}。进度差按各客户端播放位置与读取时刻估算。录音差按两个文件的实际波形匹配。由于录音文件按块写入，起始位置可能落在不同批次，校正值用测量期间两边累计写入帧数之差的平均值估计这个偏差。校正只用于分析，不改变播放或游戏设置。[逐轮数据](evidence/alignment.json) · [声道状态与请求](evidence/alignment.txt)

### 同曲与混播

**1.0.3 历史记录**　旧版一次混播测试中，背景音乐、测试预留与试听占了三个流式声道，剩下五个供世界音源使用。另一次测试中，两次点击移出典藏的间隔约五秒，超过四秒确认时限，条目和配方均保留。[历史日志节选](evidence/baseline/ui-overlap-103.txt) · [本版混播记录](evidence/many-boxes.txt) · [本版双管理员操作](evidence/admin.json)

同曲同档四台共用一条流、一个解码窗口。七台三曲按文件共用三条流，错峰进度使用独立窗口。十四台同时取出前排七张，后排接上进度。四十台八曲时跟踪最多 32 台，优先播放七首，移动后只增加一首，折返复用数据。试听单独申请授权并临时静音本机外界声音。其他玩家仍能听到原有内容。[逐步查看请求变化](index.html#mix-help) · [原始数据](evidence/many-boxes.json) · [试听独占](evidence/preview-focus.json)

![播放声道数与请求流数](evidence/streams.svg)

模拟主线程卡住 {frames['stallMs']} 毫秒。六台三曲、打开定向音频并同时试听两轮的最低分段 RMS 分别为 {frames['scenarios'][0]['output']['minSectionRms']} 和 {frames['scenarios'][1]['output']['minSectionRms']}，播放游标和网络请求数未变化。[旧版故障](evidence/baseline/frame-stalls-previous.txt) · [本次测量](evidence/frame-stalls.json)

### 长帧中的服务器校时

特意让服务器的五秒校时包落在主线程卡顿期间。修复前，声音线程继续播放，主线程恢复后才处理校时包，七路游标全部重建。与实际经过时间相比，进度少走了 {min(ranges)}–{max(ranges)} 毫秒。现在解包时即记录本机单调时钟，处理时计入排队时间，排除单人暂停。时间戳不通过网络传输。

{table(('轮次','长帧 ms','包已排队至少 ms','最大进度误差 ms','重建游标数','检测窗口数','静音窗口数'),pulse_rows)}

每轮播放七台典藏唱片机、三首合成信号。原版定向音频开启。比较各声源的进度增量与本机时钟，另按每 {pulse['windowMs']} 毫秒一个窗口检查游戏双声道混音。全程三次授权和三条音频响应。进度差用于判断是否回退，不代表设备的输出延迟。[修复前](evidence/baseline/pulse-previous.json) · [修复后](evidence/pulse.json) · [校时记录](evidence/pulse.txt)

### 后台工作线程被占用

洌泉副本的一次初始加载中，暂停时有一条典藏声道已经停止。录音显示另一条声道仍在播放，进入暂停菜单后保持静音。为单独检验补充缓冲的调度，两个版本分别使用对应的专服与测试模组，保持相同场景与原版定向音频设置，令 JVM 公共线程池的两个工作线程同时等待，并让渲染线程休眠。先用标准版和典藏版各一台，再用七台典藏版。下表的播放数取自下一次渲染前对 OpenAL 的查询。

{table(('渲染停顿 ms','声道总数','修复前仍播放','修复后仍播放','修复前静音窗口','修复后静音窗口','新版重建游标数'),blocked_rows)}

每个窗口 20 毫秒。两路混音时仅有一条声道停止，整体未静音，因此还要逐一核对声道和已写入的字节。旧客户端 `{original['sha256']}` 依赖公共线程池的延时任务。新版共用一个独立计时线程，只向游戏原有的声音线程提交补缓冲操作。三组测试期间均只观察到一个计时线程。全部取碟或长时间暂停后为零，重新播放恢复为一个。此机制不能消除设备本身的阻塞、缺失的音频数据或系统级停顿。

[旧客户端](evidence/baseline/workers-previous.json) · [修复后](evidence/workers.json) · [逐声道记录](evidence/workers.txt) · [长暂停](evidence/pause.txt)

### 暂停、恢复与网络联动

单人游戏在暂停、切出窗口、切回、再切出、再切回期间维持静音，未出现读头倒退。实测包含普通环境、Dynamic FPS 及洌泉副本。多人游戏切出窗口继续按服务器时间走。单独停止声道或释放整个混音器后能重建丢失的声音。显式停止、取碟和破坏仍终止播放。试听通道丢失后点击重试，从 {loss['previewRetry']['stopped']} 毫秒附近的 {loss['previewRetry']['resumed']} 毫秒重新开始，没有新增媒体请求。[暂停记录](evidence/pause.json) · [窗口焦点](evidence/focus.json) · [断声恢复](evidence/recovery.json)

32 台调谐唱片机共用的音源首次返回 503，{retry['initialDelayMs']} 毫秒后只发出一次媒体重试。恢复时七路实际采样位置最大相差 {retry['snapshots']['full']['maxSpreadMs']} 毫秒。已知文件在第 114688 字节断流时，从相同位置继续传输，七个通道均保留。单人游戏暂停时重试倒计时冻结。[故障与恢复记录](evidence/retry.json) · [请求顺序](evidence/retry.txt) · [Jade 倒计时](screenshots/retry-jade.png)

![暂停后切换窗口的历史对照](evidence/pause-focus.svg)

**ZstdNet**　使用 `{add['addon']}`。在隔离回环网络分别测试未安装、安装后直连、代理压缩、普通玩家与压缩玩家同服、断线重进。该版本的压缩端口拒绝普通登录，未装者通过同一世界的原版入口进入。七台三曲每名玩家各请求三份音频响应，代理计数只反映游戏连接。云胶唱片不创建代理。网易云与直链由客户端访问，上传文件经游戏连接读取。[联动数据](evidence/zstdnet.json) · [日志](evidence/zstdnet.txt)

七台未调谐唱片机播放同一首歌时，逐台 JSON 样本合计 {before} 字节。`mix_v2` 合并后的起播消息为 {start} 字节，后续校时为 {clock} 字节。这些数字只统计编解码器的负载长度，不包含传输封装、音频或其他模组的数据。[数据包测试](evidence/junit/TEST-dev.limao.cloudvinyl.MixPacketTest.xml)

调谐起播使用 `mix_v3` 时，每个调谐条目额外携带 1–5 字节的本轮编号。含自定义音乐的起播消息使用 `mix_v4`，同一曲目的音源信息只在曲目表中写一次。后续校时和停止条目不重复发送歌曲资料或本轮编号。[自定义音源编解码](evidence/junit/TEST-dev.limao.cloudvinyl.AudioFilesTest.xml)

## 界面、物品与整合包

- 在精简客户端和洌泉副本测试 Jade {jade['jade']}。点击播放设置的 Jade 入口，切换「刻录机状态」和「唱片机播放信息」。检查空机、绑定、刻录进度、成品、标准版、典藏版、处理后端、取碟和正常播完。重启后仍能识别未取出的成品和结束的唱片。两种提示产生的额外授权与音频请求均为零。[设置](screenshots/jade-config.png) · [刻录中](screenshots/jade-working.png) · [唱片机](screenshots/jade-collector.png) · [洌泉副本](evidence/jade-pack.json)
- 潜行绑定不扣碟，手持空白唱片开始一次工作。5–15 秒的服务端计时内拒绝并发重复操作，完成后右键掉出一张标准版。覆盖中途拆机、重启、权限变化、网络超时和黑白名单。[四态对比](evidence/engraver-detail.png) · [刻录日志](evidence/engraver.txt)
- 六种基础配方默认关闭。两位 OP 在面板上测试了空白唱片、刻录机、铭刻台和调谐台的配方与开关。另在同一个生存工作台依次制作这四件物品、[射灯](screenshots/workbench-spotlight.png)和[解印台](screenshots/workbench-unsealer.png)，检查材料消耗与背包成品。JEI 另测了[射灯默认配方](screenshots/jei-spotlightRecipe.png)和[解印台默认配方](screenshots/jei-unsealerRecipe.png)的显示、修改与关闭。[工作台记录](evidence/workbench.json) · [工作台日志](evidence/workbench.txt) · [面板日志](evidence/recipes.txt)
- JEI {versions[0]}、{versions[1]} 及完整整合包检查在线加入与移出曲库、创造搜索、JEI 项目和有序配方。旧版 `{prior['sha256']}` 的缺失结果作为[历史基线](evidence/baseline/items-1.0.0.json)。典藏唱片机沿用原版模型、格栅四角小铆钉与槽口细边，测试同位置切换和重载。[JEI 记录](evidence/jei.txt) · [材质比较](evidence/cabinet-detail.png)
- FTB Quests 实机建立奖励、保存并重启，在选择器识别独立歌曲。误配的标准版不能领取，改为典藏版后原资格仍可领取。移出曲库、重进和从 1.0.0 测试世界升级后，已发物品保留资料和版本。以实际写出的物品片段核对[奖励示例](examples/ftb-collector.json5)。[FTB 日志](evidence/ftb.txt) · [重启](evidence/restart.json) · [升级](evidence/upgrade.json)
- 搜索、双击、按键、队列、试听失败提示、重试和最小界面尺寸均在真实画面操作。收藏与历史只写入客户端。过滤默认关闭，按本次页面和已有详情判断。切换筛选不逐首联网探测。[报错记录](evidence/interactions.json) · [本机曲库](evidence/library.json) · [筛选计数](evidence/song-filter.json)
- 洌泉副本统计到 {pack['mods']} 个额外 JAR，排除正式包和探针。测试复制模组文件并生成临时配置，不使用原账号或原存档。[环境版本](evidence/environment.txt) · [整合包](evidence/pack.json)

### 网易云验证边界

联网只读公开曲目资料、封面与授权应答。样本中热歌 {meta['hot']} 首、新歌 {meta['new']} 首、飙升 {meta['rising']} 首、歌单 {meta['lists']} 项。核对名称搜索、ID 和分享链接，使用真实元数据完成 OP 发碟、曲库持久化及实体刻录。公开授权样本解析到标准版 {grant['standard']['codec']} {grant['standard']['bitrate']//1000} kbps、典藏版 {grant['collector']['codec']} {grant['collector']['bitrate']//1000} kbps。该检查访问媒体文件 {grant['mediaRequests']} 次。授权、码率和可用曲目会随平台、地区和时间变化。[目录](evidence/metadata.json) · [发放与刻录](evidence/live-server.json) · [授权摘要](evidence/grant.json)

音频链路使用本机生成的宽带噪声、粉红噪声和脉冲。实测标准版选低档、典藏版选高档、双版本指向同一文件时合并、AAC 损坏和格式不兼容时跳档、全部不兼容时明确提示、24 位 FLAC、试听片段边界和超时恢复。没有取回受保护的歌曲，未把真实版权音频播放计为通过项。

## 兼容性与复建

每个客户端格按「未安装、20.0.0、20.0.4、20.0.5」四种 Mod Menu 组合运行。每组都检查默认未指定、绑定、解除绑定、进入设置、试听、拖动和暂停。管理权限另在多人专服检查。

{table(('Loader','API 0.154.0 专服','客户端','API 0.161.2 专服','客户端'),matrix)}

每份专服 XML 包含 {game_count} 个本模组用例和 1 项原版自检。另启仅装正式模组与 Fabric API 的专服，检查初次加载和配置重载。版本下限在 Loader 0.19.2 的真实启动日志中验证。[最低版本提示](evidence/minimum.txt) · [基础专服](evidence/minimal-server.json) · [完整客户端矩阵](evidence/clients-full.json) · [控件记录](evidence/controls-full.txt)

在独立工作目录重建源码，分别比对两次构建的客户端 JAR 和两次构建的专服 JAR，两组文件各自逐字节一致。独立重建复测 {verified} 组专服、{rejected_count} 组低版本拒绝启动和 {len(verify_clients)} 组客户端组合。集成用例另使用洌泉现有依赖。[测试模组清单](evidence/gametest/probes.json) · [复建专服](evidence/verify-servers.json) · [复建客户端](evidence/verify-clients.json) · [复现方法](开发与测试.md)

### 从 1.0.3 升级

[旧世界升级测试](evidence/tuning-upgrade.json)先在 1.0.3 正式版保存一张已绑定且循环的主控、一张同曲跟随盘和调谐台中尚未处理的唱片。升级专服后，1.0.3 客户端缺少 {len(new_registry)} 个注册项，包括接收盘组件、射灯及其频道组件、解印台相关条目，Fabric 在注册表同步时拒绝进服。

换用新版客户端后，原来的频道、角色、绑定、循环和托盘内容保留。新加入的接收盘与主控同步并沿用主控绑定，未额外请求音频。再次保存并重启后，绑定者取出主控，跟随盘停止，接收盘解除临时绑定。升级时请按[安装说明](安装与管理.md)备份数据并同步更新两端。

### 1.0.1 通用试玩包兼容边界

旧通用包的 SHA-256 为 `{trial_info['previous']}`。该客户端缺少 **{len(rejected)} 个注册项**。铭刻台、调谐台、解印台和射灯各有一个方块和一个物品，另有两种方块实体类型，以及接收盘和射灯频道两种数据组件。Fabric 在注册表同步时拒绝进服。反向组合能进入测试世界，下面记录两台唱片机跨过一次校时的播放进度增量。

{table(('组合','结果','标准版 ms','典藏版 ms','音频请求数'),trial_rows)}

新版客户端连接旧通用专服时，两台保留了校时前的播放游标，取出第一张后另一台仍在播放。新设备需两端一起升级。[新旧版本读数](evidence/trial.json) · [注册同步和声音通道](evidence/trial.txt)

### 集成测试记录

括号内是各脚本记录的检查组数。每组可包含多项断言，独立于单元测试和 GameTest 的数量。

{table(('功能','检查结果与原始读数'),features)}

### 单元测试

{table(('测试类与 XML','通过数','检查内容'),units)}
'''
    (DOCS/'测试报告.md').write_text(text,encoding='utf-8')
    print('Report',count,'unit tests,',server_count,'dedicated combinations,',client_count,'clients,',shots,'images')

if __name__=='__main__':build()
