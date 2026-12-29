"""Measure a fixed foreground beam with a clear sky, cloud cover and a cloud
edge behind it. CV_CLOUD_BASELINE=1 expects the pre-fix attenuation instead.
Only a locally generated cloud mask is changed. Vanilla draws the actual clouds.
"""
import json, os, re, shutil
from pathlib import Path

import numpy as np
from PIL import Image
from multiplayer import options, profile
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from artifacts import PROBE
from stage_optics import backend_used
from renditions import http

SCENES={'sky':0,'cloud':256,'split':128}
MODES={'analytic':'体积散射','layered':'分层雾光'}

def measure(shots):
    # Keep the body, away from the lens and ground. Compare the same pixels
    # in different captures: the layered beam is not perfectly mirror symmetric.
    def band(key,mode):
        with Image.open(shots/f'{key}-{mode}.png') as im:
            assert im.size==(1280,800),im.size
            return np.asarray(im.crop((0,365,1280,440)).convert('RGB'),np.float32)
    frames={m:{k:band(k,m) for k in SCENES} for m in ('off',*MODES)}
    bg=frames['off']
    # Locate the actual edge in the unlit reference, independently on each
    # row. Smoothing over three pixels suppresses stars and dither.
    sky,cloud,split=(bg[k][:,620:660,0] for k in SCENES)
    mask=split>(sky+cloud)*.5
    edge=621+np.argmax(np.median(np.stack([mask[:,i:i+38] for i in range(3)]),axis=0)>.5,axis=1)
    edge_x=np.percentile(edge,[5,50,95]).tolist()
    assert 631<=edge_x[0]<=edge_x[2]<=639,('Missing cloud edge',edge_x)
    assert np.median(cloud-sky)>4 and mask[:,:11].mean()<.05 and mask[:,20:].mean()>.95
    print('Cloud edge x (5/50/95%)',edge_x,flush=True)
    result={'edgeX':edge_x,'bodyY':[365,440],'modes':{}}
    # Check clouds on both sides away from the shaft even when lights are on.
    # Disabling clouds, or a broken reload, must not yield a spurious pass.
    for mode,frameset in frames.items():
        for x,key in [(500,'sky'),(740,'cloud')]:
            clear,over,half=(frameset[k][:,x:x+40,0] for k in SCENES)
            assert np.median(over-clear)>4 and np.median(np.abs(half-frameset[key][:,x:x+40,0]))<2,(mode,x)
        if mode=='off': continue
        def comparison(start,end,key):
            sl=np.s_[:,start:end,:]
            a,b,c,d=(im[sl] for im in (frameset['sky'],bg['sky'],frameset[key],bg[key]))
            # Drop clipped values in both images and choose a strong channel.
            usable=np.maximum.reduce([a,b,c,d])<245
            strength=np.where(usable,a-b,0).mean(axis=(0,1))
            channel=int(np.argmax(np.where(usable.mean(axis=(0,1))>.85,strength,-1)))
            valid=usable[:,:,channel]
            assert valid.mean()>.85 and strength[channel]>7,(mode,key,start,strength)
            reference=float((a-b)[:,:,channel][valid].mean())
            gain=float((c-d)[:,:,channel][valid].mean())
            return dict(x=[start,end],channel='RGB'[channel],samples=int(valid.sum()),
                        clearGain=round(reference,3),gain=round(gain,3),ratio=round(gain/reference,4))
        row=dict(body=comparison(631,649,'cloud'),clearSide=comparison(622,631,'split'),
                 cloudSide=comparison(640,649,'split'))
        result['modes'][mode]=row
        print(mode,*[f'{key}={r["ratio"]:.3f}' for key,r in row.items()],flush=True)
    return result

def validate(result):
    for mode,row in result['modes'].items():
        assert .90<=row['clearSide']['ratio']<=1.10,('Unstable clear reference',mode,row)
        for sample in ('body','cloudSide'):
            ratio=row[sample]['ratio']
            if result['expectAttenuation']:
                assert 0<ratio<.75,('Old attenuation not reproduced',mode,sample,ratio)
            else:
                assert .90<=ratio<=1.10,('Background cloud changed foreground beam',mode,sample,ratio)

def run(o):
    name=o.prefix+'clouds'
    d=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,d/'eula.txt')
    (d/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    args=['--fixture','--stage','duo']
    client=fresh(name+'a')
    result=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
                expectAttenuation=os.getenv('CV_CLOUD_BASELINE')=='1')
    # Reuse Probe's existing isolated test pack slot. It contains no shaders.
    pack=client/'resourcepacks'/'StageError'
    tex=pack/'assets/minecraft/textures/environment/clouds.png'
    tex.parent.mkdir(parents=True)
    (pack/'pack.mcmeta').write_text(json.dumps({'pack':{'description':'Fixed cloud edge',
                'min_format':[88,0],'max_format':[88,0]}}))
    with Instance(name,'server',*args,port=o.port).ready() as s, Instance(name+'a','client',*args,
            '--user','VinylTest','--connect','--kick','--height','800',port=o.port).ready(True) as a:
        result['backend']=backend_used(a)
        print('BACKEND',result['backend'],flush=True)
        a.do('focus','clear','mouse 4 4','slot 8','hud')
        s.console('time set midnight\nweather clear\ngamerule advance_time false\ngamerule send_command_feedback false\ngamerule spawn_mobs false')
        s.do('display silent')
        s.console('gamemode spectator VinylTest\ntp VinylTest -10.5 -60 1.5 -90 -30')
        s.console('fill -17 -60 -17 17 -44 17 air\nfill -10 -61 -10 10 -61 12 smooth_stone')
        s.do('lights 0:-49:1:DOWN:77')
        s.console('data merge block 0 -49 1 {motion:2}')
        s.do('array 0:-60:-10:1:c:77:162000:masterloop')
        s.check('lamp 0 -49 1','mode=FIXED light=5')
        a.check('mix',r'tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=20)
        a.do('freezeLights .72','lightsView true false true','wait 1')
        first=a.check('lightsView',r'visible=1 .*faces=25 depth=11\.',timeout=18)
        fps=max(1,int(re.search(r'fps=(\d+)',first)[1]))
        for index,(key,coverage) in enumerate(SCENES.items()):
            # Drift is along X. Identical columns pin the edge at a constant
            # world Z without changing the game clock or cloud shader.
            mask=Image.new('RGBA',(256,256))
            if coverage: mask.paste((255,255,255,255),(0,0,256,coverage))
            mask.save(tex)
            a.do('stagePack bad')
            a.wait('(?s)stageReload=true ok=true'+'.*?stageReload=true ok=true'*index,timeout=50)
            a.check('overlay','overlay=null',timeout=20)
            a.do('freezeLights .72','lightsView false false true')
            a.check('lightsView','visible=0')
            a.shot(key+'-off',max(.9,8/fps))
            for mode,status in MODES.items():
                a.do('lightsView true false '+('true' if mode=='analytic' else 'false'))
                a.check('lightsView',r'visible=1 .*faces=25 depth=11\..*'+status,timeout=12)
                a.shot(key+'-'+mode,max(.5,6/fps))
        a.do('freezeLights -1')
        result['requests']=http(a)
    result.update(measure(client/'screenshots'))
    (WORK/(name+'.json')).write_text(json.dumps(result,indent=2)+'\n')
    assert result['requests'].get('/signal/900001')==1
    validate(result)
    print('PASS', 'old cloud attenuation reproduced' if result['expectAttenuation'] else
          'nearby beam unaffected by background cloud cover in both modes')

if __name__=='__main__': run(options())
