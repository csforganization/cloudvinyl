"""Exercise live acoustic controls, real mixer tails and the per-tick budget on loopback."""
import json, math, os, platform, re, shutil, statistics, subprocess, time, wave
from pathlib import Path
import numpy as np
from artifacts import PROBE, ROOT
from multiplayer import options, profile
from path_tracing import RATE, pcm, stats
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from renditions import details, http, until


def environment(client):
    """Record only the fixture's CPU model, JVM limits and graphics backend."""
    cpuinfo=Path('/proc/cpuinfo').read_text()
    model=re.search(r'^model name\s*:\s*(.+)$',cpuinfo,re.M)
    proc=Path('/proc')/str(client.proc.pid)
    assert (proc/'cwd').resolve()==client.d.resolve()
    args=(proc/'cmdline').read_bytes().split(b'\0')
    limits=[arg.decode() for arg in args if re.fullmatch(rb'-Xmx\d+[MG]|-XX:ActiveProcessorCount=\d+',arg)]
    log=client.read()
    graphics=re.search(r'Using graphics backend (\w+)',log)
    return dict(system=platform.system()+' '+platform.machine(),
                cpu=model[1].strip() if model else platform.machine(),jvm=limits,
                graphics=(graphics[1] if graphics else '')+(' llvmpipe' if 'Using graphics device: llvmpipe' in log else ''))


def capture(path,target):
    # A deterministic 3 s noise tap from RoomLab. Keep the original stereo
    # level, with 125 ms of quiet before the attack. No gain normalization.
    time.sleep(.8)
    start=path.stat().st_size
    end=time.monotonic()+7.5
    while time.monotonic()<end:
        time.sleep(.35)
        samples=pcm(path,start)
        hits=np.flatnonzero(np.max(np.abs(samples),axis=1)>1400)
        if not len(hits):continue
        for event in hits[np.r_[True,np.diff(hits)>RATE]]:
            begin=event-RATE//8
            if begin<0 or begin+RATE*3>len(samples):continue
            segment=samples[begin:begin+RATE*3]
            peak=int(np.abs(segment).max())
            assert peak<32767 and np.abs(segment[:RATE//10]).max()<10
            with wave.open(str(target),'wb') as out:
                out.setparams((2,2,RATE,3*RATE,'NONE','not compressed'))
                out.writeframes(segment.astype('<i2').tobytes())
            return dict(peak=peak,sha256=digest(target),
                        lateEnergy=int(np.sum(segment[RATE*3//8:RATE*7//8]**2)))
    raise AssertionError('No complete test transient in '+str(path))


def run(o):
    name=o.prefix+'acoustics'
    server=fresh(name)
    client=fresh(name+'ear')
    clips=fresh(name+'taps')
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,server/'eula.txt')
    (server/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    raw=client/'tap.raw'
    cp=os.pathsep.join((str(JAR),str(PROBE),(ROOT/'client/build/test-runtime.txt').read_text().strip()))
    subprocess.run(['java','-cp',cp,'dev.limao.cloudvinyl.client.RoomLab','--dry',raw],check=True)
    subprocess.run(['ffmpeg','-nostdin','-loglevel','error','-f','s16le','-ar',str(RATE),'-ac','1',
                    '-i','pipe:0','-threads','1',client/'pulse.flac'],input=raw.read_bytes()*55,check=True)
    result=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),samples={},timings={},
                method='Vanilla stereo OpenAL, 48 kHz. Same noise tap. Late energy from 250 to 750 ms after onset. '
                       'Three runs per sampling preset and source count with the same listener movement.')
    common=['--fixture','--stage','duo']
    mix=client/'mix.wav'
    config=client/'config/cloudvinyl/client.json'
    with Instance(name,'server',*common,port=o.port).ready() as s, \
            Instance(client.name,'client',*common,'--menu','20.0.5','--capture-noise','--connect','--width','1920','--height','1080',port=o.port).ready(True) as c:
        result['environment']=environment(c)
        c.do('focus','clear','scale 3','mouse 3 3')
        s.console('gamerule random_tick_speed 0\nweather clear\ntime set noon\ntp VinylTest 0.5 -60 -1.5 0 0')
        s.console('fill -31 -61 -31 31 -61 31 stone')
        s.do('bank 3:33:c')
        c.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=15)
        def voice(v):return v['voices']['0']
        def cursors(v):return {k:a['cursor'] for k,a in v['voices'].items()}
        def stable():
            return until(c,lambda v:not v['building'] and all(a.get('route') for a in v['voices'].values()))
        def edit(*actions):
            c.do('menu','wait .3','tap acousticSettings','wait .25',*actions,'tap return','tap done')
            return json.loads(config.read_text())['acoustics']
        def shape(label,height):
            s.console('fill -7 -60 -7 7 -41 7 air replace stone')
            if label=='shelter':
                s.console('fill -7 -55 -7 7 -55 7 stone')
            else:
                for side in (-7,7):
                    s.console(f'fill {side} -60 -7 {side} {height-61} 7 stone')
                    if label!='alley':s.console(f'fill -7 -60 {side} 7 {height-61} {side} stone')
            time.sleep(1.65)
        # Use the same sampling pattern on every host for the listening test.
        edit('tap quality.MEDIUM')
        original=cursors(stable())
        requests=http(c)
        for label,height in [('low',2),('high',12),('alley',9),('shelter',5)]:
            shape(label,height)
            for mode,action in [('fixed','scrub bar.adaptation 0'),('adaptive','tap adaptation.default')]:
                key=label+'-'+mode
                cfg=edit(action)
                assert cfg['preset']=='CUSTOM' and cfg['adaptation']==(0 if mode=='fixed' else 65)
                time.sleep(.5)
                data=stable()
                a=voice(data)
                assert a['route']=='DIRECT' and a['directGain']==1 and a['room']['space']=='CLIFF'
                assert cursors(data)==original and http(c)==requests
                audio=capture(mix,clips/(key+'.wav'))
                result['samples'][key]=dict(audio=audio,room=a['room'],settings=cfg)
                print('Sample',key,a['room']['decaySec'],audio,flush=True)
                if key=='high-adaptive':
                    c.do('menu','wait .35','tap acousticSettings','mouse 3 3')
                    c.shot('acoustic-settings')
                    c.do('tap return','tap done')
        rows=result['samples']
        assert abs(rows['low-fixed']['room']['decaySec']-rows['high-fixed']['room']['decaySec'])<.01
        assert rows['high-adaptive']['room']['decaySec']>2*rows['low-adaptive']['room']['decaySec']
        assert rows['high-adaptive']['audio']['lateEnergy']>rows['low-adaptive']['audio']['lateEnergy']
        assert rows['alley-adaptive']['room']['decaySec']>rows['shelter-adaptive']['room']['decaySec']
        print('PASS Same player, cursor and input across four semi-open structures and eight stereo taps')
        s.console('fill -7 -60 0 7 -56 0 stone')
        time.sleep(.65)
        wall=voice(until(c,lambda v:voice(v).get('route')=='TRANSMITTED'))
        edit('scrub bar.occlusion 1')
        harder=voice(until(c,lambda v:voice(v)['directGain']<wall['directGain']))
        assert harder['directHF']<wall['directHF'] and harder['room']['wet']==0
        s.console('setblock 2 -58 0 air')
        window=voice(until(c,lambda v:voice(v).get('route')=='EDGE'))
        assert window['x']==2.5 and window['y']==-57.5
        edit('scrub bar.diffraction 0','scrub bar.reflections 0')
        quiet=until(c,lambda v:voice(v).get('route')=='TRANSMITTED' and not v['building'])
        assert voice(quiet)['room']['wet']==0 and cursors(quiet)==original and http(c)==requests
        edit('tap acousticReset','wait .3','tap acousticReset')
        until(c,lambda v:voice(v).get('route')=='EDGE' and voice(v)['directGain']==wall['directGain'])
        print('PASS Live wall, elevated window, reflection and reset controls without seeking')
        s.do('bank 3:0')
        c.check('mix','tracked=0 ready=0 channels=0')
        s.console('fill -7 -60 0 7 -56 0 air')
        s.console('tp VinylTest 0.5 -60 -4.5 0 0')
        shape('high',12)
        profiles={'ECO':[12,1,24],'LOW':[12,2,36],'MEDIUM':[24,3,50],'HIGH':[36,3,56],'ULTRA':[48,4,64]}
        result['profiles']=profiles
        for n in (1,7):
            s.do('bank '+' '.join(f'{i}:1:c' for i in ([3] if n==1 else range(7))))
            c.check('mix',f'tracked={n} ready={n} channels={n} feeds=1 windows=1 pool=1 failed=0',timeout=20)
            baseline=cursors(stable())
            requests=http(c)
            levels=list(profiles)
            readings=result['timings'][n]={q:[] for q in levels}
            for run in range(3):
                for q in levels[run:]+levels[:run]:
                    cfg=edit('tap quality.'+q)
                    assert cfg['preset']==q
                    reading=c.do('acoustics')
                    assert 'auto=false quality='+q+' values='+str(profiles[q]+[65,100,100,100,100]) in reading,reading
                    time.sleep(.6)
                    c.do('traceBegin')
                    for i in range(1,13):
                        x=.5+3.5*math.sin(i*math.pi/6)
                        s.console(f'tp VinylTest {x:.3f} -60 -4.5 0 0')
                    sample=stats(c)
                    assert sample['fields']>0 and sample['sources']>=n
                    assert cursors(details(c))==baseline and http(c)==requests
                    readings[q].append(sample)
            for mode,samples in readings.items():
                print('Timing',n,mode,{key:statistics.median(r[key] for r in samples)
                                       for key in ['meanUs','p95Us','sumReads']},flush=True)
            s.do('bank '+' '.join(f'{i}:0' for i in range(7)))
            c.check('mix','tracked=0 ready=0 channels=0')
    result['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(result,indent=2)+'\n')
    mix.unlink()
    print('PASS Live quality switches for one and seven moving voices with bounded sampling')


if __name__=='__main__':run(options())
