"""Compare oblique GPU-projected spots with tessellation in one live client."""
import json, shutil
from pathlib import Path
import numpy as np
from PIL import Image
from multiplayer import options, profile
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from artifacts import PROBE
from stage_optics import backend_used
from renditions import http


def compare(folder,view):
    def image(label):
        path=folder/(label+'-'+view+'.png')
        with Image.open(path) as im:
            return np.array(im.convert('RGB').crop((420,180,860,620)),dtype=np.int16)
    gpu,cpu,reloaded=(image(label) for label in ('projected','fallback','recovered'))
    row={}
    # Measure coloured light against a grey stone control surface, so
    # matching empty screenshots cannot pass this test.
    for label,data in [('projected',gpu),('fallback',cpu),('recovered',reloaded)]:
        color=np.ptp(data,axis=2)
        row[label]=dict(chroma=float(np.percentile(color,95)),lit=int((color>20).sum()))
    for label,data in [('fallbackError',cpu),('recoveredError',reloaded)]:
        e=np.abs(gpu-data)
        row[label]=dict(mean=float(e.mean()),p95=float(np.percentile(e,95)),max=int(e.max()))
    return row


def run(o):
    name=o.prefix+'projection'
    world=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,world/'eula.txt')
    (world/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    args=['--fixture','--stage','duo']
    client=fresh(name+'a')
    result=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),views={},checks=[])
    with Instance(name,'server',*args,port=o.port).ready() as s,Instance(name+'a','client',*args,
            '--user','VinylTest','--connect','--kick','--height','800',port=o.port).ready(True) as a:
        result['backend']=backend_used(a)
        a.do('focus','clear','mouse 4 4','slot 8','hud')
        s.console('time set midnight\nweather clear\ngamerule advance_time false\ngamerule send_command_feedback false\ngamerule spawn_mobs false')
        s.do('display silent')
        s.console('gamemode spectator VinylTest\ntp VinylTest .5 -54 -6 0 90')
        s.console('fill -22 -61 -22 22 -48 22 polished_deepslate hollow\nfill -21 -61 -21 21 -61 21 smooth_stone\nfill -21 -60 -21 21 -49 21 air')
        s.do('lights 0:-49:1:DOWN:77')
        s.do('array 0:-60:-10:1:c:77:162000:masterloop')
        a.check('mix',r'tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=20)
        a.do('lightsView true false true')
        a.check('lightsView',r'visible=1 .*体积散射',timeout=15)
        assert '射灯已启用透视投影' in a.read()
        pack=client/'resourcepacks'/'StageError'
        root=pack/'assets/cloudvinyl/shaders/core'
        root.mkdir(parents=True)
        (pack/'pack.mcmeta').write_text(json.dumps({'pack':{'description':'Broken projection only',
            'min_format':[88,0],'max_format':[88,0]}}))
        (root/'projector.fsh').write_text('#version 330\nvoid main() { badSyntaxHere(); }\n')
        views=[('lean',4.25,-2.60,-3.88),('steep',.2,13.02,-2.54)]
        for label in ('projected','fallback','recovered'):
            if label!='projected':
                enabled=label=='fallback'
                a.do('stagePack '+('bad' if enabled else 'good'))
                a.wait('stageReload='+str(enabled).lower()+' ok=true',timeout=45)
                a.check('overlay','overlay=null',timeout=20)
                a.check('lightsView','体积散射',timeout=10)
                if enabled: a.wait('射灯投影着色器不可用',timeout=8)
                else: assert a.read().count('射灯已启用透视投影')>=2
            for key,t,x,z in views:
                a.do('freezeLights '+str(t))
                s.console(f'tp VinylTest {x} -54 {z} 0 90')
                a.do('wait .55')
                a.check('lightsView',r'visible=1 .*faces=25 .*tiles=0',timeout=10)
                a.shot(label+'-'+key,.5)
        a.do('freezeLights -1')
        result['requests']=http(a)
        assert result['requests'].get('/signal/900001')==1
    for key,*_ in views:
        row=result['views'][key]=compare(client/'screenshots',key)
        print('MEASURE',key,row,flush=True)
    for key,row in result['views'].items():
        assert min(row[mode]['lit'] for mode in ('projected','fallback','recovered'))>8000,row
        assert row['fallbackError']['p95']<=4 and row['recoveredError']['p95']<=4,row
        result['checks'].append(key+' projection, isolated fallback and recovery on '+result['backend']['api'])
        print('PASS',result['checks'][-1])
    (WORK/(name+'.json')).write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')
if __name__=='__main__':
    run(options())
