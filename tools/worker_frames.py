"""Pause the render thread and occupy the test JVM's common workers without burning CPU."""
import argparse, json, os, re, shutil, time
from pathlib import Path
import numpy as np
from artifacts import PROBE
from multiplayer import profile
from qa import JAR, SERVER_JAR, WORK, Instance, fresh, digest
from path_tracing import pcm
from renditions import http, until, details

def run(o):
    name=o.prefix+'workers'
    d=fresh(name)
    wave=fresh(name+'ear')/'mix.wav'
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,d/'eula.txt')
    ops=[profile('VinylTest',2)]
    if o.owner:ops.append(profile(o.owner,4))
    (d/'ops.json').write_text(json.dumps(ops)+'\n')
    info=dict(instance=name,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
        method='Two parked common workers and sleeping render thread. Source state read on Sound engine before '
               'the next render tick. 20 ms non-overlapping stereo windows from the vanilla HRTF mixer.',
        runs=[],checks=[])
    flags=['--fixture','--stage','duo']
    os.environ['_JAVA_OPTIONS']=os.environ.get('_JAVA_OPTIONS','')+' -Djava.util.concurrent.ForkJoinPool.common.parallelism=2'
    with Instance(name,'server',*flags,port=o.port).ready() as s, \
            Instance(name+'ear','client',*flags,'--directional','--capture-noise','--connect',port=o.port).ready(True) as c:
        c.do('focus','clear')
        s.console('gamerule random_tick_speed 0')
        s.do('stand')
        s.console('fill -8 -60 -9 8 -52 7 oak_planks outline')
        s.console('fill -7 -60 -8 7 -60 6 air')
        c.check('refillcount','refillThreads=0')
        def busy(millis,count,wet):
            c.check('mix',f'tracked={count} ready={count} channels={count} feeds=',timeout=15)
            def ready(v):
                rows=v['voices'].values()
                return len(rows)==count and all(r.get('bytes',0)>0 for r in rows) and sum(
                    bool(r.get('dsp') and r.get('route')) for r in rows)==wet
            until(c,ready)
            time.sleep(2.3)
            c.do('audio')
            assert c.read().split('CV_TEST DO audio')[-1].count('relative=0 directional=true hrtf=true hrtfStatus=1')==count
            requests=http(c)
            start=wave.stat().st_size
            output=c.do('workerframe '+str(millis))
            stamp=re.search(r'workerHoldMs=(\d+) workers=(\d+) waiting=(\d+) delayed=(\d+) refillThreads=(\d+)',output)
            duration,workers,blocked,delayed,threads=map(int,stamp.groups())
            assert millis<=duration<millis+1200 and workers==2 and blocked==1
            before,after=[json.loads(row)['voices'] for row in re.findall(r'pulse=([^\n]+)',output)]
            assert len(before)==count and set(before)==set(after)
            states=re.findall(r'clock id=(\d+) .+? state=(\w+) sample=',output)
            assert len(states)==count
            time.sleep(1.35)
            final=until(c,ready)['voices']
            stream=pcm(wave,start)
            rms=np.sqrt((stream[:len(stream)//960*960].reshape(-1,1920)**2).mean(axis=1))
            requestsAfter=http(c)
            row=dict(targetMs=millis,heldMs=duration,workers=workers,waiting=blocked,delayed=delayed,threads=threads,
                     collectors=wet,voices=count,states=states,requests=requests,
                     bytesAdded={k:r['bytes']-before[k]['bytes'] for k,r in after.items()},
                     replaced=sum(v['cursor']!=before[k]['cursor'] for k,v in final.items()),
                     windows=len(rms),silentWindows=int((rms<1).sum()),minRms=round(float(rms.min()),3))
            print('Worker frame',row,flush=True)
            assert len(rms)>millis//20 and requestsAfter==requests
            if not o.baseline:
                assert threads==1 and all(state=='playing' for _,state in states)
                assert row['replaced']==row['silentWindows']==0 and row['minRms']>5
                assert all(b>0 for b in row['bytesAdded'].values())
            info['runs'].append(row)
        # Near the ceiling on a four-page queue. The standard voice has much more reserve.
        s.do('bank 3:1:s 6:2:c')
        busy(540,2,1)
        info['checks'].append('Short frame with a standard voice and a tracked collector voice')
        s.do('bank 0:1:c 1:2:c 2:3:c 3:3:c 4:2:c 5:1:c')
        for millis in (1750,2600):busy(millis,7,7)
        info['checks'].append('Seven collector voices across two longer stalls')
        s.do('bank 0:0 1:0 2:0 3:0 4:0 5:0 6:0')
        c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0')
        c.check('refillcount','refillThreads=0',timeout=12)
        info['checks'].append('No remaining active refill thread after ejection')
        if o.baseline:
            assert any(any(state!='playing' for _,state in row['states']) for row in info['runs'])
        assert 'CV_TEST HTTP' not in s.read()
    info['result']='baseline' if o.baseline else 'pass'
    (WORK/(name+'.json')).write_text(json.dumps(info,indent=2)+'\n')
    wave.unlink()
    print(info['result'],name)

if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('--prefix',required=True)
    p.add_argument('--port',default=25862,type=int)
    p.add_argument('--owner')
    p.add_argument('--eula-file',required=True)
    p.add_argument('--baseline',action='store_true',help='run with an older client and the new test-only probe')
    run(p.parse_args())
