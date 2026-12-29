"""Exercise the same spot against dry, transparent and opaque backgrounds in a real level."""
import json, os, re, shutil
from pathlib import Path
import numpy as np
from PIL import Image
from multiplayer import options, profile
from qa import Instance,JAR,SERVER_JAR,WORK,digest,fresh
from artifacts import PROBE
from stage_optics import backend_used,setup_iris,setup_vitrail
from renditions import http

def verify(result):
    for mode in ('analytic','layered'):
        frames={key:row[mode] for key,row in result['views'].items()}
        def ratio(key,sample='red'):
            return frames[key][sample]/frames['dry'][sample]
        assert frames['dry']['red']>25,(mode,'No dry beam',frames['dry'])
        for key in ('pond','window','stained','restored'):
            assert .89<ratio(key)<1.11,(mode,key,ratio(key))
        assert abs(ratio('wall'))<.06,(mode,'Solid leak',ratio('wall'))
        for key in ('front','waterfront','both'):
            assert .1<ratio(key)<.88,(mode,key,ratio(key))
        assert abs(ratio('front')-ratio('both'))<.09,(mode,'Nested transparency')
        assert .24<ratio('edge','upper')<.85 and .87<ratio('edge','lower')<1.13,(mode,frames['edge'])
        result['checks'].append(f'{mode}: far water, plain and stained glass, close glass and water, half pane, multiple layers, wall and recovery')
        print('PASS',mode,'background stable, front transmission and solid occlusion verified',flush=True)

def run(o):
    name=o.prefix+'pool'
    d=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,d/'eula.txt')
    (d/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    args=['--fixture','--stage','duo']
    client=fresh(name+'a')
    if os.getenv('CV_IRIS_PACK'): setup_iris(client)
    if os.getenv('CV_VITRAIL_PACK'): setup_vitrail(client)
    result=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),checks=[],views={})
    shots=client/'screenshots'
    with Instance(name,'server',*args,port=o.port).ready() as s, Instance(name+'a','client',*args,
            '--user','VinylTest','--connect','--kick','--height','800',port=o.port).ready(True) as a:
        result['backend']=backend_used(a)
        if os.getenv('CV_SHADER_ZIP'):
            pack=Path(os.environ['CV_SHADER_ZIP'])
            a.wait('Drawing '+re.escape(pack.stem)+' from .* for minecraft:overworld' if os.getenv('CV_VITRAIL_PACK')
                else 'Using shaderpack: '+re.escape(pack.name),timeout=45)
            result['pack']=dict(name=pack.name,sha256=digest(pack))
        result['mods']=dict(re.findall(r'- (vitrail|sodium|iris) (\S+)',a.read()))
        print('BACKEND',result['backend'],result['mods'],flush=True)
        a.do('focus','clear','mouse 4 4','slot 8','hud')
        enhanced=os.getenv('CV_IMPROVED_TRANSPARENCY')=='1'
        if enhanced:
            a.do('stageTransparency true','wait 1')
            a.check('stageTransparency','improved=true active=true')
        result['improvedTransparency']=enhanced
        s.console('time set midnight\nweather clear\ngamerule advance_time false\ngamerule send_command_feedback false\ngamerule spawn_mobs false')
        s.do('display silent')
        s.console('gamemode spectator VinylTest\ntp VinylTest .5 -48 -9.5 0 32')
        s.console('fill -12 -62 -12 12 -42 24 polished_deepslate hollow\nfill -11 -61 -11 11 -61 23 smooth_stone\nfill -11 -60 -11 11 -43 23 air')
        s.do('lights 0:-49:1:DOWN:77')
        s.console('data merge block 0 -49 1 {motion:2}')
        s.do('array 0:-60:-10:1:c:77:162000:masterloop')
        s.check('lamp 0 -49 1','mode=FIXED light=5')
        a.check('mix',r'tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=20)
        a.do('freezeLights .72','lightsView true false true','wait 1')
        first=a.check('lightsView',r'visible=1 .*faces=25 depth=11\.',timeout=18)
        assert '体积散射' in first and '射灯已启用单次绘制' in a.read()
        fps=max(1,int(re.search(r'fps=(\d+)',first)[1]))
        def session():
            state=s.check('lamp 0 -49 1',r'run=[1-9]\d* mode=FIXED light=5')
            return int(re.search(r'run=(\d+)',state)[1])
        def fixed_shot(label):
            # A software shader pack may take longer than a full 162 s loop.
            # The test clock pins a run, and each loop creates a new one.
            # Only redo a frame when the server changed sessions mid-capture.
            for attempt in range(2):
                run=session()
                a.do('freezeLights .72')
                name=label if not attempt else label+'-new-run'
                a.shot(name,max(.5,6/fps))
                if session()==run:
                    if attempt: (shots/(name+'.png')).replace(shots/(label+'.png'))
                    return
                a.do('wait 1')
            raise AssertionError('Lamp run changed twice while capturing '+label)
        def pair(key,cmd):
            if cmd: s.console(cmd)
            a.do('lightsView false false true')
            a.check('lightsView','visible=0')
            a.shot(key+'-off',max(.9,8/fps))
            row={}
            for mode in ['analytic','layered']:
                a.do('lightsView true false '+('true' if mode=='analytic' else 'false'))
                a.check('lightsView',r'visible=1 .*faces=25 depth=11\..*'+('体积散射' if mode=='analytic' else '分层雾光'),timeout=12)
                fixed_shot(key+'-'+mode)
                def patch(label):
                    with Image.open(shots/(key+'-'+label+'.png')) as im:
                        assert im.size==(1280,800)
                        return np.array(im.crop((631,0,649,800)).convert('RGB'),np.float32)
                off=patch('off')
                gain=patch(mode)-off
                # The edge of the half pane lies between the two samples.
                def red(lo,hi):return round(float(gain[lo:hi,:,0].mean()),2)
                row[mode]=dict(red=red(365,440),upper=red(290,336),lower=red(472,522),
                               background=np.round(off[365:440].mean(axis=(0,1),dtype=float),2).tolist())
            result['views'][key]=row
            print('MEASURE',key,*[f'{mode} {r["red"]} red' for mode,r in row.items()],flush=True)
        pair('dry','')
        pair('pond','fill -11 -61 5 11 -61 23 water')
        pair('window','fill -11 -61 5 11 -61 23 smooth_stone\nfill -10 -60 8 10 -43 8 glass')
        pair('stained','fill -10 -60 8 10 -43 8 cyan_stained_glass')
        pair('front','fill -10 -60 8 10 -43 8 air\nfill -6 -60 -5 6 -43 -5 cyan_stained_glass')
        pair('both','fill -11 -61 5 11 -61 23 water')
        pair('edge','fill -6 -60 -5 6 -50 -5 air')
        pair('waterfront','fill -6 -60 -6 6 -43 -4 barrier hollow\nfill -5 -59 -5 5 -44 -5 water')
        pair('wall','fill -6 -60 -6 6 -43 -4 air\nfill -6 -60 -5 6 -43 -5 stone\nfill -11 -61 5 11 -61 23 smooth_stone')
        pair('restored','fill -6 -60 -5 6 -43 -5 air')
        a.do('freezeLights -1')
        result['requests']=http(a)
        assert result['requests'].get('/signal/900001')==1
        assert not re.search('射灯与光影合成失败|射灯透光着色器不可用|无法保留舞台深度|Validation Error|VUID-',a.read())
    verify(result)
    (WORK/(name+'.json')).write_text(json.dumps(result,indent=2)+'\n')
if __name__=='__main__':run(options())
