"""Compare four modes on the same seven in-game streams. Linux isolated fixture only."""
import json, math, shutil, statistics, time
from pathlib import Path
from mix_levels import measure
from multiplayer import options, profile
from path_tracing import stats
from qa import Instance, WORK, JAR, SERVER_JAR, digest, fresh
from renditions import http, until, details

MODES={
    'dry':    (False,False,True),
    'light':  (True, False,True),
    'java':   (True, True, False),
    'native': (True, True, True),
}
CONTROLS=('collectorReverb','pathTracing','nativeAcceleration')
# Each mode occupies each ordinal position once and follows each other mode once within a round.
ORDER=[['native','light','dry','java'],['light','java','native','dry'],
       ['java','dry','light','native'],['dry','native','java','light']]

def sound_clock(client):
    # Only the JVM launched by this fixture, not other processes or the mixer thread of OpenAL.
    root=Path('/proc')/str(client.proc.pid)
    assert (root/'cwd').resolve()==client.d.resolve()
    match=[]
    for item in (root/'task').iterdir():
        try:
            if (item/'comm').read_text().strip()=='Sound engine':match.append(item/'schedstat')
        except FileNotFoundError:
            continue
    assert len(match)==1,'expected the Minecraft Sound engine thread'
    def clock():
        cpu=int(match[0].read_text().split()[0])
        return cpu,time.monotonic_ns()
    return clock

def run(o):
    name=o.prefix+'soundcost'
    server=fresh(name)
    wave=fresh(name+'ear')/'mix.wav'
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,server/'eula.txt')
    ops=[profile('VinylTest',2)]
    if o.owner:ops.append(profile(o.owner,4))
    (server/'ops.json').write_text(json.dumps(ops)+'\n')
    common=['--fixture','--stage','duo']
    data=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),instance=name,
              method='Linux schedstat CPU time of the Minecraft Sound engine thread divided by elapsed time. '
                     'Four balanced rounds, same seven collector streams in a moving scene, three local pink-noise '
                     'IDs, HRTF, 30 FPS cap. Excludes OpenAL mixer, decoding, GPU and other JVM threads. '
                     'Geometry timers are separate wall times on the client tick.',
              order=ORDER,samples=[],checks=[])
    with Instance(name,'server',*common,port=o.port).ready() as s, \
            Instance(name+'ear','client',*common,'--menu','20.0.5','--capture-noise','--directional',
                     '--connect',port=o.port).ready(True) as c:
        c.do('focus','clear','mouse 6 6')
        s.console('gamerule random_tick_speed 0')
        s.console('tp VinylTest 0.5 -60 -4.5 0 0')
        s.console('fill -8 -60 -9 8 -52 7 oak_planks outline')
        s.console('fill -7 -60 -8 7 -60 6 air')
        s.console('fill -7 -60 0 7 -53 0 stone')
        s.console('fill 2 -60 0 2 -59 0 air')
        s.do('bank 0:1:c 1:2:c 2:3:c 3:1:c 4:2:c 5:3:c 6:1:c')
        c.check('mix','tracked=7 ready=7 channels=7 feeds=3 windows=3 pool=3 failed=0',timeout=25)
        state=MODES['native']
        def check(v):
            wet,tracing,native=state
            expected=({'Java'} if not native else {'SSE2','AVX2','NEON'}) if wet else {''}
            return (v['enabled']==wet and v['pathTracing']==tracing and v['nativeAcceleration']==native
                    and len(v['voices'])==7 and all(
                        r.get('collector') and r.get('dsp')==wet and bool(r.get('route'))==tracing
                        and r.get('backend') in expected for r in v['voices'].values()))
        def cursors(v):return {k:r['cursor'] for k,r in v['voices'].items()}
        def verify_output():
            c.do('audio')
            report=c.read().split('CV_TEST DO audio')[-1]
            assert report.count('relative=0 directional=true hrtf=true hrtfStatus=1')==7
            assert report.count('openal playing=true distance=64.0')==7
        initial=until(c,check,timeout=12)
        data['backend']=initial['voices']['0']['backend']
        verify_output()
        baseline=data['cursors']=cursors(initial)
        requests=data['requests']=http(c)
        assert requests['/api/song/enhance/player/url']==3 and sum(n for k,n in requests.items() if k.startswith('/signal/'))==3
        data['checks'].append('Seven stable world-relative HRTF channels, three simultaneous signals')
        clock=sound_clock(c)
        route=[f'tp VinylTest {3.5*math.sin(i*math.pi/9)+.5:.3f} -60 -4.5 0 0' for i in range(1,19)]
        # Exercise all implementations and switches before measuring.
        def choose(mode):
            nonlocal state
            target=MODES[mode]
            if target!=state:
                c.do('menu','wait .3','mouse 6 6')
                for control,old,new in zip(CONTROLS,state,target,strict=True):
                    if old!=new:c.do('tap '+control)
                c.do('tap done')
                state=target
            until(c,check)
        for mode in ('dry','light','java','native'):
            choose(mode)
            for command in route[::4]:s.console(command)
        data['checks'].append('Warm up both backends and all four modes before timed runs')
        for group in ORDER:
            for mode in group:
                choose(mode)
                time.sleep(1.05)
                c.do('traceBegin')
                begin=wave.stat().st_size
                c0,w0=clock()
                for command in route:s.console(command)
                c1,w1=clock()
                end=wave.stat().st_size
                metrics=stats(c)
                reading=details(c)
                assert check(reading) and cursors(reading)==baseline and http(c)==requests
                verify_output()
                out=measure(wave,(begin,end))
                assert out['minSectionRms']>5 and c1>c0 and w1-w0>=3.6e9
                assert (metrics['sources']>0)==state[1]
                assert (metrics['sumReads']>0)==state[0]
                sample=dict(mode=mode,elapsedNs=w1-w0,soundCpuNs=c1-c0,oneCorePercent=round((c1-c0)*100/(w1-w0),5),
                            geometry=metrics,output=out,backend=reading['voices']['0']['backend'],
                            routes=sum(bool(r.get('route')) for r in reading['voices'].values()))
                data['samples'].append(sample)
                print('Sample',mode,sample['oneCorePercent'],sample['geometry']['p95Us'],flush=True)
        data['summary']={}
        for mode in MODES:
            rows=[r for r in data['samples'] if r['mode']==mode]
            data['summary'][mode]=dict(
                oneCorePercent=round(statistics.median(r['oneCorePercent'] for r in rows),4),
                sampleUs=round(statistics.median(r['geometry']['meanUs'] for r in rows),3),
                maxReads=max(r['geometry']['maxReads'] for r in rows))
        data['checks'].append('Sixteen measurements, each mode in each position, identical movements and active playback')
        data['checks'].append('Stable decoder cursors and unchanged HTTP after all transitions')
        s.do('bank 0:0 1:0 2:0 3:0 4:0 5:0 6:0')
        c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0')
        assert 'CV_TEST HTTP' not in s.read()
    data['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(data,indent=2)+'\n')
    wave.unlink()
    print('PASS',data['summary'])

if __name__=='__main__':run(options())
