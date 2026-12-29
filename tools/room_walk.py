"""Test a moving listener crossing an open hall entrance and returning.

Use --directional for vanilla HRTF, CV_ROOM_WALK_JAVA=1 for the Java fallback,
or CV_ROOM_WALK_BASELINE=1 to verify that an old build reproduces the fault.
Set CV_ROOM_WALK_KEEP=1 to retain the synthetic stereo PCM clip for inspection.
"""
import json, os, shutil, subprocess, time, contextlib, io
from pathlib import Path
import numpy as np
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from multiplayer import options, profile
from artifacts import PROBE
from renditions import until, http
from ceiling import heads
from path_tracing import pcm, RATE, stats
from stage_optics import backend_used

def walk_pack(world):
    # One schedule per server tick avoids wall-clock bursts of /tp commands.
    pack=world/'world/datapacks/room_walk'
    functions=pack/'data/room_walk/function'
    functions.mkdir(parents=True)
    (pack/'pack.mcmeta').write_text(json.dumps({'pack':{'description':'Walk fixture',
        'min_format':[107,1],'max_format':[107,1]}}))
    (functions/'start.mcfunction').write_text('scoreboard objectives add walk dummy\nscoreboard players set #t walk 0\nschedule function room_walk:step 1t replace\n')
    commands=['scoreboard players add #t walk 1']
    def move(ticks,z):
        commands.append('execute if score #t walk matches '+ticks+' as VinylTest at @s run tp @s 0.5 -60 '+z+' 0 0')
    # Start inside at z=22.5, rock across the doorway every three ticks,
    # then walk outside to z=-15.5, dwell for two seconds and retrace.
    move('24..135','~-0.2')
    for i in range(10): move(str(136+i*3),'-0.1' if i%2==0 else '0.1')
    move('166..243','~-0.2')
    move('285..474','~0.2')
    commands.extend(['execute if score #t walk matches ..514 run schedule function room_walk:step 1t replace',
                     'execute if score #t walk matches 515 run say QA_WALK_END'])
    (functions/'step.mcfunction').write_text('\n'.join(commands)+'\n')

def record(c,s,wave):
    # Request existing 'details' once per client tick. Avoid the ordinary
    # post-command UI sleep so short profile transitions are still observable.
    command=c.d/'cv.request'
    tmp=command.with_suffix('.tmp')
    rows=[]
    start=wave.stat().st_size
    begin=time.monotonic()
    with c.log.open(errors='replace') as log:
        log.seek(0,2)
        s.console('function room_walk:start')
        while time.monotonic()-begin<45:
            tmp.write_text('details')
            tmp.replace(command)
            part=''
            while 'CV_TEST DONE details' not in part:
                part+=log.read()
                if 'CV_FAIL' in part or time.monotonic()-begin>46: raise AssertionError(part[-500:])
                if 'CV_TEST DONE details' not in part: time.sleep(.004)
            state=json.loads(part.split('CV_TEST details=',1)[1].splitlines()[0])
            v=state['voices']['0']
            p=v['room']
            # The wave writer flushes blocks, so these are approximate times,
            # not sample-accurate timestamps for parameter changes.
            rows.append(dict(ms=round((wave.stat().st_size-start)*250/RATE,1),z=round(v['listener'][2],3),
                ear=state['ear']['space'],space=p['space'],processed=v.get('processedSpace'),route=v.get('route'),
                wet=p['wet'],tail=p['pattern']['tail'],toneHz=p['toneHz'],returnHF=v.get('returnHF'),
                returnGain=v.get('returnGain'),directGain=p['directGain'],wall=v.get('wallMetres'),cursor=v['cursor'],
                distance=round(v['physical'],3),position=v['position'],bytes=v['bytes'],dsp=v.get('dsp'),rays=state['rays'],
                fields=state['completed'],building=state['building'],scans=state['scans']))
            if len(rows)%100==0: print("Walk",len(rows),rows[-1]["z"],p["space"],flush=True)
            if len(rows)==65 and abs(rows[-1]['z']-22.5)<.01: raise AssertionError(s.read()[-1400:])
            if 'QA_WALK_END' in s.read(): break
        else: raise AssertionError('Dedicated server did not complete the walk')
    return rows,pcm(wave,start)


def acoustics(rows):
    # Walls never interrupt the direct ray. Allow natural transitions between
    # rooms, but keep a separate score for the walk deep inside the hall.
    def values(key):
        return np.array([r[key] for r in rows])
    z=values('z')
    walking=abs(np.diff(z))>.05
    hall=walking & (z[1:]>=5) & (z[:-1]>=5)
    def step(key):
        return round(float(np.max(np.abs(np.diff(values(key)))[hall])),6)
    def transitions(a):
        return int(np.sum(a[1:]!=a[:-1]))
    jitter=slice(np.flatnonzero(z<=.11)[0],np.flatnonzero(z<-.11)[0])
    hf=values('returnHF')
    return dict(samples=len(rows),moving=int(walking.sum()),hallSteps=int(hall.sum()),
        hallResetHF=int(np.sum((hf[1:]>=.99999)&hall)),
        hallStepMax={k:step(k) for k in ('toneHz','returnHF','returnGain','wet','tail')},
        changes={k:transitions(values(k)) for k in ('ear','space','processed')},
        doorstep={k:transitions(values(k)[jitter]) for k in ('z','ear','space','processed')},
        dwell=[rows[0]['processed'],rows[int(np.flatnonzero(z<=-15.4)[-1])]['processed'],rows[-1]['processed']])

def output(data):
    # A fixed 100 Hz sine satisfies x[n-1] + x[n+1] = 2 cos(w) x[n].
    # Slowly changing room gain and panning barely affect this residual.
    # A hard step or page seam leaves a pair of large residuals. Count each
    # pair once, and check the phase against the actual 1/14 s stream pages.
    x=data.astype(np.float64,copy=False)
    diff=np.abs(x[2:]+x[:-2]-2*np.cos(2*np.pi*100/RATE)*x[1:-1]).max(axis=1)
    hits=np.flatnonzero(diff>12)
    events=hits[np.r_[True,np.diff(hits)>4]] if len(hits) else hits
    page=RATE//14
    counts=np.bincount(events%page,minlength=page)
    m=RATE//100
    cycles=x[:len(x)//m*m].reshape(-1,m,2)
    rms=np.sqrt(np.mean(cycles**2,axis=(1,2)))
    db=np.abs(np.diff(20*np.log10(np.maximum(1,rms))))
    return dict(frames=len(x),minRms=round(float(rms.min()),2),maxRms=round(float(rms.max()),2),
        rmsStep10msDb=round(float(db.max()),3),rmsStep10msP95Db=round(float(np.percentile(db,95)),3),
        p99LSB=round(float(np.percentile(diff,99)),3),peakLSB=round(float(diff.max()),3),
        peakMs=round(float(diff.argmax()+1)*1000/RATE,1),eventsAbove12LSB=len(events),
        pageFrames=page,atSamePageOffset=int((counts+np.roll(counts,1)).max()))

def run(o):
    name=o.prefix+'roomwalk'
    d=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,d/'eula.txt')
    (d/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    walk_pack(d)
    local=fresh(name+'ear')
    wave=local/'mix.wav'
    tone=local/'lossless.flac'
    subprocess.run(['ffmpeg','-loglevel','error','-nostdin','-f','lavfi','-i',
        'sine=frequency=100:sample_rate=48000:duration=165','-threads','1',str(tone)],check=True)
    args=['--fixture','--stage','duo']
    if os.getenv('CV_ROOM_WALK_JAVA')=='1':
        prefs=local/'config/cloudvinyl/client.json'
        prefs.parent.mkdir(parents=True)
        prefs.write_text(json.dumps(dict(nativeAcceleration=False))+'\n')
    flags=['--directional'] if o.directional else []
    result=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
        instance=name,fixture='Local 100 Hz sine, 48 kHz stereo OpenAL output, 0.2 blocks/tick',
        directional=o.directional)
    with Instance(name,'server',*args,port=o.port).ready() as s,Instance(name+'ear','client',*args,
            '--user','VinylTest','--connect','--capture-noise',*flags,port=o.port).ready(True) as c:
        result['backend']=backend_used(c)
        c.do('focus','clear','mouse 4 4')
        s.console('gamerule random_tick_speed 0\nweather clear\ngamerule send_command_feedback false\ngamerule spawn_mobs false')
        s.console('gamemode spectator VinylTest\ntp VinylTest 0.5 -60 22.5 0 0')
        s.console('fill -12 -61 0 12 -46 34 oak_planks hollow\nfill -2 -60 0 2 -57 0 air')
        s.do('array 0:-60:30:31:c:0:162000')
        c.check('mix',r'tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=20)
        time.sleep(2.4)
        v=until(c,lambda r:r['voices']['0'].get('processedSpace')=='HALL' and not r['building'])
        c.do('audio')
        flag=str(o.directional).lower()
        c.wait(f'relative=0 directional={flag} hrtf={flag} hrtfStatus={int(o.directional)}',timeout=3)
        if os.getenv('CV_ROOM_WALK_JAVA')=='1':
            assert not v['nativeAcceleration'] and v['voices']['0']['backend']=='Java'
        result['initial']=v
        result['start']=heads(c)
        result['requests']=http(c)
        c.do('traceBegin')
        rows,data=record(c,s,wave)
        result['rows']=rows
        result['finish']=heads(c)
        with contextlib.redirect_stdout(io.StringIO()): result['timing']=stats(c)
        result['after']=http(c)
        s.do('array 0:-60:30')
        c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0')
        print('TIMING',result['timing'],'HTTP',result['after'],flush=True)
    if os.getenv('CV_ROOM_WALK_KEEP')=='1': np.save(local/'segment.npy',data.astype(np.int16))
    wave.unlink()
    tone.unlink()
    result['acoustics']=acoustics(rows)
    result['output']=output(data)
    result['baseline']=os.getenv('CV_ROOM_WALK_BASELINE')=='1'
    (WORK/(name+'.json')).write_text(json.dumps(result,indent=2)+'\n')
    print('ACOUSTICS',result['acoustics'],'OUTPUT',result['output'],flush=True)
    validate(result)

def validate(r):
    a,b=r['start']['0'],r['finish']['0']
    hall,mix=r['acoustics'],r['output']
    assert r['initial']['pathTracing'] and r['initial']['voices']['0']['collector']
    assert a['cursor']==b['cursor'] and a['rate']==b['rate']==RATE and b['silence']==0
    assert all(row['cursor']==a['cursor'] and row['dsp'] and row['route']=='DIRECT'
               and row['directGain']==1 and row['wall']==0 for row in r['rows'])
    assert r['requests']==r['after'] and r['after']['/signal/900031/lossless.flac']==1
    assert hall['dwell']==['HALL','FIELD','HALL'] and hall['doorstep']['z']>=8
    assert hall['moving']>230 and hall['hallSteps']>100
    assert mix['frames']>RATE*24 and mix['minRms']>20
    if r['baseline']:
        # Prove the old fault was actually exercised on a pre-fix build.
        assert hall['hallResetHF']>hall['hallSteps']*.4 and hall['hallStepMax']['toneHz']>3000
        assert mix['atSamePageOffset']>=10
    else:
        assert hall['hallResetHF']==0 and hall['hallStepMax']['toneHz']<1000
        assert hall['doorstep']['processed']<=2
        assert mix['eventsAbove12LSB']==0
    print('PASS', 'pre-fix reproduction' if r['baseline'] else 'moving hall output and reverb',
          'with one uninterrupted decoder and one audio request')

if __name__=='__main__': run(options())
