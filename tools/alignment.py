"""Paired two-client reentry test. Only the local seeded noise fixture is used."""
from pathlib import Path
import json
import re
import shutil
import statistics
import time

import numpy as np

from multiplayer import options, profile
from path_tracing import RATE, pcm
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from renditions import details, http


def alignment(x, y):
    """Signed left-channel correlation lag in frames, positive if x lags y."""
    n=min(len(x),len(y))
    x=x[:n]-np.mean(x[:n])
    y=y[:n]-np.mean(y[:n])
    size=1 << (2*n-1).bit_length()
    c=np.fft.irfft(np.fft.rfft(x,size)*np.fft.rfft(y,size).conj(),size)
    k=int(np.argmax(c))
    scale=float(np.sqrt((x@x)*(y@y)))
    assert scale>0
    return (k-size if k>size//2 else k),round(float(c[k]/scale),5)


def capture(waves):
    # OpenAL's Wave Writer commits groups of frames. Both files are sampled
    # on the same host. The average relative growth estimates how far the
    # two arbitrary initial file boundaries were from simultaneous output.
    def point():
        return tuple(w.stat().st_size for w in waves)
    start=point()
    observations=[]
    end=time.monotonic()+2.15
    while time.monotonic()<end:
        time.sleep(.009)
        a,b=point()
        observations.append(((a-start[0])-(b-start[1]))/4)
    x,y=(pcm(w,pos)[:,0] for w,pos in zip(waves,start,strict=True))
    lag,coherence=alignment(x,y)
    minimum=min(len(x),len(y))
    assert minimum>1.85*RATE and len(observations)>=60,(minimum,len(observations))
    def ms(frames):
        return round(frames*1000/RATE,3)
    correction=statistics.mean(observations)
    return dict(frames=minimum,observations=len(observations),correlation=coherence,
                rawLagMs=ms(lag),writerOffsetMs=ms(correction),writerStdMs=ms(statistics.pstdev(observations)),
                differenceMs=ms(abs(lag-correction)))


def run(o):
    root=o.prefix+'alignment'
    directory=fresh(root)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,directory/'eula.txt')
    ops=[profile('VinylTest',2)]
    if o.owner:ops.append(profile(o.owner,4))
    (directory/'ops.json').write_text(json.dumps(ops)+'\n')
    flags=['--fixture','--stage','duo']
    names=['VinylTest','GuestTest']
    data=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),instance=root,order=[False,True,True,False],
              sampleRate=RATE,samples=[],method='One collector, identical listener positions, synthetic '
              'pink noise, two OpenAL Soft wave writers, one uninterrupted server-side play. Compare '
              'left-channel cross-correlation and local progress timestamps. Estimate wave writer phase '
              'from the mean difference in file growth, not a hardware latency measurement.')
    def client(i):
        sub=root+str(i)
        fresh(sub)
        return Instance(sub,'client',*flags,'--capture-noise','--user',names[i],'--connect',port=o.port)
    with Instance(root,'server',*flags,port=o.port).ready() as server, client(0) as a, client(1) as b:
        clients=(a,b)
        for c in clients:
            c.ready(True)
            c.do('focus','clear','mouse 10 10')
        waves=[c.d/'mix.wav' for c in clients]
        # Just beyond the sphere (sqrt(63² + 14²) > 64) while the source
        # remains less than four chunks away in each horizontal axis.
        away='tp @a 63.5 -60 16.5 0 0'
        for cmd in ('time set noon','weather clear','team add audience','team modify audience collisionRule never',
                    'team join audience @a',away,'tp VinylTest 0.5 -60 -1.5 0 0'):
            server.console(cmd)
        server.do('bank 3:1:c')
        def active(c):
            c.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=12)
        def inside(i):
            server.console('tp '+names[i]+' 0.5 -60 -1.5 0 0')
            active(clients[i])
        def outside(c):
            c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0',timeout=5)
        def measure(directional,late):
            time.sleep(.8)
            clocks=[]
            sessions=[]
            tag=str(directional).lower()
            for c in clients:
                v=details(c)
                voice=v['voices']['0']
                assert v['pathTracing'] and voice['dsp'] and voice['collector'] and voice['route']=='DIRECT'
                assert abs(voice['listener'][0]-.5)<.001 and abs(voice['listener'][2]+1.5)<.001
                sessions.append(voice['session'])
                c.do('audio','clocks')
                log=c.read().split('CV_TEST DO audio')[-1]
                assert 'relative=0 directional='+tag+' hrtf='+tag+' hrtfStatus='+str(int(directional)) in log
                m=re.search(r'clock id=900001 pos=(\d+) epoch=(\d+) .*state=playing',log)
                assert m,log[-520:]
                clocks.append(int(m[2])-int(m[1]))
            row=capture(waves)
            row.update(directional=directional,late=late,clockDifferenceMs=abs(clocks[0]-clocks[1]),
                       sessions=sessions)
            print('Alignment',row,flush=True)
            assert row['correlation']>.45 and row['differenceMs']<750 and row['clockDifferenceMs']<750
            return row
        active(a)
        outside(b)
        time.sleep(1.25)
        inside(1)
        data['first']=measure(False,1)
        initial=data['requests']=[http(c) for c in clients]
        for calls in initial:
            assert calls['/signal/900001']==calls['/api/song/enhance/player/url']==1
            assert all(n==1 for n in calls.values())
        current=False
        for group,enabled in enumerate(data['order']):
            for j in range(4):
                late=(j+group)%2
                server.console(away)
                for c in clients:outside(c)
                if current!=enabled:
                    for c in clients:c.do('directional '+str(enabled).lower())
                    current=enabled
                inside(1-late)
                time.sleep(.62)
                inside(late)
                row=measure(enabled,late)
                assert row['sessions']==data['first']['sessions'] and [http(c) for c in clients]==initial
                data['samples'].append(row)
        server.do('bank 3:0')
        for c in clients:outside(c)
        assert 'CV_TEST HTTP' not in server.read()
    for w in waves:w.unlink()
    data['summary']={}
    for mode in (False,True):
        rows=[x for x in data['samples'] if x['directional']==mode]
        assert len(rows)==8 and sum(x['late'] for x in rows)==4
        values=[x['differenceMs'] for x in rows]
        data['summary']['hrtf' if mode else 'plain']=dict(medianMs=statistics.median(values),minMs=min(values),
            maxMs=max(values),medianClockMs=statistics.median(x['clockDifferenceMs'] for x in rows),
            medianRawMs=statistics.median(abs(x['rawLagMs']) for x in rows))
    data['result']='pass'
    (WORK/(root+'.json')).write_text(json.dumps(data,indent=2)+'\n')
    print('PASS',data['summary'])


if __name__=='__main__':run(options())
