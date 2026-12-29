"""Measure wall transmission on the vanilla output, without logging or playing an external track."""
import json, math, shutil, subprocess, time
from pathlib import Path
import numpy as np
from artifacts import PROBE
from multiplayer import options, profile
from path_tracing import pcm, sample
from qa import WORK, JAR, SERVER_JAR, Instance, digest, fresh
from renditions import details, until, http


def spectrum(samples):
    # Both channels, calibrated identical excitation. Use absolute band levels
    # too: ratios become meaningless at the 16-bit mixer dither floor.
    windows=samples[:len(samples)//2400*2400].reshape(-1,2400,2)
    power=abs(np.fft.rfft(windows*np.hanning(2400)[None,:,None],axis=1))**2
    freq=np.fft.rfftfreq(2400,1/48000)
    def band(lo,hi):
        value=np.median(np.mean(power[:,(freq>=lo)&(freq<hi),:],axis=(1,2)))
        return round(float(10*np.log10(max(1e-12,value))),3)
    return dict(bass=band(80,360),middle=band(700,1800),treble=band(6500,11500))


def run(o,baseline=False,attack=False):
    name=o.prefix+('hrtfwall' if o.directional else 'wall')
    if attack:name+='start'
    server=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,server/'eula.txt')
    ops=[profile('VinylTest',2)]
    if o.owner:ops.append(profile(o.owner,4))
    (server/'ops.json').write_text(json.dumps(ops)+'\n')
    ear=fresh(name+'ear')
    signal=ear/'lossless.flac'
    wave=ear/'mix.wav'
    fixture='anoisesrc=d=100:sample_rate=48000:amplitude=0.21:seed=765864:color=white'
    subprocess.run(['ffmpeg','-loglevel','error','-nostdin','-f','lavfi','-i',fixture,str(signal)],check=True)
    checks=[]
    data=dict(instance=name,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
              directional=o.directional,fixture=fixture,signalSha256=digest(signal),
              scene='0.5 -60 -8.5 to 0.5 -59.5 2.5; z=0 through -5; sealed 17 x 8 x 19 wood chamber',
              readings={},levels={},checks=checks)
    flags=['--fixture','--stage','duo']
    extra=['--directional'] if o.directional else []
    with Instance(name,'server',*flags,port=o.port).ready() as s,Instance(name+'ear','client',*flags,*extra,
             '--menu','20.0.5','--height','960','--capture-noise','--connect',port=o.port).ready(True) as c:
        c.do('focus','clear','mouse 4 4')
        for cmd in ('gamerule random_tick_speed 0','gamerule advance_time false','gamerule send_command_feedback false',
                    'time set noon','weather clear','tp VinylTest 0.5 -60 -8.5 0 0',
                    'fill -9 -60 -12 9 -52 8 oak_planks hollow','fill -8 -60 -11 8 -60 7 air',
                    'fill -8 -52 -11 8 -52 7 sea_lantern'):
            s.console(cmd)
        if attack:
            # Capture BEFORE inserting the bank. A stable path snapshot alone
            # cannot tell us whether OpenAL already queued unfiltered pages.
            s.console('fill -8 -60 -5 8 -53 0 stone')
            time.sleep(.8)
            data['starts']=[]
            for repeat in range(3):
                begin=wave.stat().st_size
                s.do('bank '+' '.join(f'{i}:31:c' for i in range(7)))
                c.check('mix','tracked=7 ready=7 channels=7 feeds=1 windows=1 pool=1 failed=0',timeout=18)
                first=until(c,lambda p:len(p['voices'])==7 and all(r.get('dsp') for r in p['voices'].values()))
                firstHttp=http(c)
                c.do('audio')
                line=c.read().split('CV_TEST DO audio')[-1]
                assert line.count('openal playing=true distance=64.0')==7
                assert line.count('hrtf=true hrtfStatus=1' if o.directional else 'hrtf=false hrtfStatus=0')==7
                time.sleep(2.6)
                actual=details(c)
                raw=pcm(wave,begin)
                blocks=raw[:len(raw)//1200*1200].reshape(-1,1200,2)
                rms=np.sqrt((blocks*blocks).mean(axis=(1,2)))
                result=dict(peak=int(np.abs(raw).max()),maxRms=round(float(rms.max()),3),
                    steadyRms=round(float(np.median(rms[-26:])),3),windowMs=25,
                    over100=int(np.sum(rms>100)),windows=len(rms),requests=firstHttp)
                print('Burst',repeat,result,flush=True)
                data['starts'].append(result)
                assert len(rms)>90 and result['steadyRms']>1
                assert http(c)==firstHttp and 'CV_TEST HTTP' not in s.read()
                assert all(x['wallMetres']>=6 and x['route']=='TRANSMITTED' and x['directGain']<.007 and
                           x['returnGain']==0 and x['cursor']==first['voices'][k]['cursor'] and
                           x['bytes']>first['voices'][k]['bytes'] for k,x in actual['voices'].items())
                if not baseline:
                    assert result['maxRms']<result['steadyRms']*4 and result['over100']==0 and result['peak']<350,result
                s.do('bank 0:0 1:0 2:0 3:0 4:0 5:0 6:0')
                c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0')
                time.sleep(1)
            data['requests']=http(c)
            checks.append('Seven simultaneous sources, three insertions, 25 ms windows from before the first PCM page')
        else:
            s.do('bank 3:31:c')
            c.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=20)
            initial=http(c)
            def measure(key,route,layers=0,java=False):
                def ready(v):
                    row=v['voices']['0']
                    return (not v['building'] and row.get('route')==route and row['dsp'] and
                            (not layers or baseline or abs(row['wallMetres']-layers*math.hypot(1,1.12/11))<.03)
                            and (not java or row['backend']=='Java'))
                time.sleep(.6)
                until(c,ready,timeout=10)
                time.sleep(1.2)
                p=until(c,ready,timeout=10)
                v=p['voices']['0']
                assert ready(p) and abs(p['strength']-.65)<.001 and abs(v['physical']-v['radius'])<.002
                data['readings'][key]=v
                c.do('audio')
                line=c.read().split('CV_TEST DO audio')[-1]
                assert ('openal playing=true distance=64.0' in line and
                        ('hrtf=true hrtfStatus=1' if o.directional else 'hrtf=false hrtfStatus=0') in line),line[-500:]
                start=wave.stat().st_size
                time.sleep(1.45)
                out=sample(wave,start)
                out['spectrum']=spectrum(pcm(wave,start))
                ref=data['levels'].get('air',out)
                out['deltaDb']={k:round(f-ref['spectrum'][k],2) for k,f in out['spectrum'].items()}
                out['deltaDb']['rms']=round(20*math.log10(max(.01,out['rms'])/ref['rms']),2)
                data['levels'][key]=out
                print(key,route,round(v.get('loss',0),5),v['backend'],out['deltaDb'],flush=True)
            measure('air','DIRECT')
            for depth in (1,2,3,6):
                s.console(f'fill -8 -60 {1-depth} 8 -53 0 stone')
                measure(f'stone{depth}','TRANSMITTED',depth)
            s.console('fill 0 -60 -5 0 -58 0 air')
            measure('bore','DIRECT')
            s.console('fill -8 -60 -5 8 -53 -1 air')
            s.console('fill -8 -60 0 8 -53 0 stone')
            s.console('fill 3 -60 0 3 -58 0 air')
            measure('side','EDGE')
            s.console('fill -8 -60 -2 8 -53 0 stone')
            c.do('menu','wait .4','tap nativeAcceleration','tap done')
            measure('java3','TRANSMITTED',3,True)
            c.do('menu','wait .4','tap pathTracing','tap done')
            measure('off',None,java=True)
            c.do('menu','wait .4','tap pathTracing','tap nativeAcceleration','tap done')
            measure('restored3','TRANSMITTED',3)
            s.console('fill -8 -60 -2 8 -53 0 air')
            measure('clear','DIRECT')
            assert http(c)==initial and all(x==1 for x in initial.values()) and len(initial)==3
            assert 'CV_TEST HTTP ' not in s.read() and len({v['cursor'] for v in data['readings'].values()})==1
            data['requests']=initial
            checks.append('One playback cursor and one local stream across all changes')
            levels=data['levels']
            def diff(key,band='rms'):return levels[key]['deltaDb'][band]
            assert abs(diff('clear'))<1 and abs(diff('bore'))<1 and abs(diff('off'))<1
            checks.append('A clear line through six layers and the path switch restore normal sound')
            assert max(abs(diff(k)-diff('stone3')) for k in ('java3','restored3'))<1
            checks.append('Java fallback and native output agree through three blocks')
            if not baseline:
                assert -18<diff('stone1')<-6 and diff('stone1','treble')<diff('stone1','bass')-7
                assert diff('stone3','treble')<diff('stone1','treble')-13
                assert diff('side')>diff('stone1')+2
                assert diff('stone1')>diff('stone2')+4>diff('stone3')+8>diff('stone6')+17
                assert diff('stone6')<-40
                checks.append('Real thickness drives both source gain and high frequency loss')
    data['result']='baseline' if baseline else 'pass'
    (WORK/(name+'.json')).write_text(json.dumps(data,indent=2)+'\n')
    signal.unlink()
    wave.unlink()


if __name__=='__main__':run(options())
