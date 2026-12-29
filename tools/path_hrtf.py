"""Game HRTF plus obstruction, ceiling reflection, seven wet voices and mixer starvation."""
import json,shutil,time
from pathlib import Path
from artifacts import JAR,SERVER_JAR
from mix_levels import measure
from listener_paths import localization
from multiplayer import options,profile
from path_tracing import sample
from qa import WORK,Instance,digest,fresh
from renditions import details,until,http

def run(o):
    root=o.prefix+'hrtfpaths'
    d=fresh(root)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,d/'eula.txt')
    ops=[profile('VinylTest',2)]
    if o.owner:ops.append(profile(o.owner,4))
    (d/'ops.json').write_text(json.dumps(ops)+'\n')
    wave=fresh(root+'ear')/'mix.wav'
    data=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),instance=root,
        method='OpenAL Soft HRTF, synthetic pink noise, seven collector voices, three songs, 1750 ms render stalls',
        readings={},levels={},withoutShelf={},stalls={},checks=[])
    def passed(label):
        print('PASS',label,flush=True)
        data['checks'].append(label)
    common=['--fixture','--stage','duo']
    with Instance(root,'server',*common,port=o.port).ready() as s, \
            Instance(root+'ear','client',*common,'--menu','20.0.5','--capture-noise','--directional','--connect',port=o.port).ready(True) as c:
        c.do('focus','clear','mouse 5 5')
        s.console('gamerule random_tick_speed 0')
        s.console('tp VinylTest 0.5 -60 -4.5 0 0')
        s.console('fill -8 -60 -9 8 -52 7 oak_planks outline')
        s.console('fill -7 -60 -8 7 -60 6 air')
        s.do('bank 3:1:c')
        c.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=20)
        def listeners(count):
            c.do('audio')
            report=c.read().split('CV_TEST DO audio')[-1]
            assert report.count('relative=0 directional=true hrtf=true hrtfStatus=1')==count,report[-1200:]
            assert report.count('openal playing=true distance=64.0')==count,report[-1200:]
        def settled(key,route,condition=lambda v:True,*,raw=False):
            def ready(v):
                a=v['voices']['0']
                return a['dsp'] and a.get('route')==route and not v['building'] and condition(a)
            until(c,ready)
            # Drain the previous queued voice before comparing the two sides.
            time.sleep(1.35)
            start=wave.stat().st_size
            time.sleep(3.2 if route=='EDGE' else 1.28)
            measure=sample(wave,start)
            row=details(c)['voices']['0']
            if route=='EDGE':
                measure.update(localization(wave,start))
                sign=-1 if key=='east' else 1
                assert (measure['panDb']*sign>0 and measure['midPanDb']*sign>1 and
                        measure['treblePanDb']*sign>3 and measure['rightDelayFrames']*sign<=-3),measure
            if raw:
                assert row['cursor']==data['readings'][key]['cursor']
                data['withoutShelf'][key]=measure
            else:
                data['levels'][key]=measure
                data['readings'][key]=row
            print(key,'raw' if raw else 'default',measure,flush=True)
            assert row['route']==route and abs(row['physical']-row['radius'])<.001
            assert measure['minRms']>5
            return measure
        listeners(1)
        settled('open','DIRECT')
        first=http(c)
        # The low barrier reaches above the direct path, but the ceiling
        # remains visible from both sides. A full partition removes this path.
        s.console('fill -7 -60 0 7 -58 0 stone')
        settled('over','REFLECTED',lambda a:a['y']>-53)
        assert data['readings']['over']['extraMs']>10
        full='fill -7 -60 0 7 -53 0 stone'
        s.console(full)
        settled('closed','TRANSMITTED')
        passed('HRTF enabled, ceiling reflection becomes transmission with a full partition')
        def toggle_shelf():
            c.do('menu','wait .4','tap bassCompensation','wait .4','tap done')
        for raw in (False,True):
            if raw:toggle_shelf()
            for x,key in [(3,'east'),(-3,'west')]:
                s.console(full)
                s.console(f'fill {x} -60 0 {x} -59 0 air')
                settled(key,'EDGE',lambda a:(a['x']-.5)*x>1,raw=raw)
        toggle_shelf()
        # The original broadband requirement applies to uncorrected HRTF.
        # Restoring common low frequencies changes the broadband denominator.
        east,west=(data['withoutShelf'][k]['panDb'] for k in ('east','west'))
        assert east< -1 and west>1 and west-east>2
        for key in ('east','west'):
            a,b=(data[group][key] for group in ('levels','withoutShelf'))
            assert abs(a['treblePanDb']-b['treblePanDb'])<.6
            assert abs(a['rightDelayFrames']-b['rightDelayFrames'])<=1
        assert len({r['cursor'] for r in data['readings'].values()})==1 and http(c)==first
        passed('HRTF pan follows the open side, one positioned channel and no requests on geometry changes')
        s.do('bank 0:1:c 1:2:c 2:3:c 4:2:c 5:3:c 6:1:c')
        c.check('mix','tracked=7 ready=7 channels=7 feeds=3 windows=',timeout=20)
        def ready(v):
            return len(v['voices'])==7 and all(r.get('dsp') and r.get('route') and r['collector'] for r in v['voices'].values())
        start=until(c,ready)
        base=data['requests']=http(c)
        assert base['/api/song/enhance/player/url']==3 and sum(n for k,n in base.items() if k.startswith('/signal/'))==3
        def cursors(v):return {k:r['cursor'] for k,r in v['voices'].items()}
        original=data['cursors']=cursors(start)
        listeners(7)
        c.do('menu','wait .4','mouse 6 6')
        for label,cmd,expected in [('tracing',None,True),('switchToLight','pathTracing',False),
                ('resumePaths','pathTracing',True),('bypass','collectorReverb',False),('restore','collectorReverb',True)]:
            if cmd:c.do('tap '+cmd)
            begin=wave.stat().st_size
            c.do('longframe','wait 1.4')
            audio=measure(wave,(begin,wave.stat().st_size))
            end=details(c)
            assert cursors(end)==original and http(c)==base
            assert all(bool(r.get('route'))==expected and r['dsp']==(label!='bypass') for r in end['voices'].values())
            assert audio['minSectionRms']>5
            listeners(7)
            print(label,audio,flush=True)
            data['stalls'][label]=dict(output=audio,cursors=cursors(end),requests=http(c),
                paths=sum(bool(r.get('route')) for r in end['voices'].values()),
                dsp=sum(r['dsp'] for r in end['voices'].values()))
        passed('All seven collectors retain cursors and requests across five stalls, including effect transitions')
        c.do('tap done')
        s.do('bank 0:0 1:0 2:0 3:0 4:0 5:0 6:0')
        c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0')
        assert 'CV_TEST HTTP' not in s.read()
    data['result']='pass'
    (WORK/(root+'.json')).write_text(json.dumps(data,indent=2,ensure_ascii=False)+'\n')
    wave.unlink()

if __name__=='__main__':run(options())
