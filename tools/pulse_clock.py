"""Deliver real five-second jukebox heartbeats during deliberately delayed client frames."""
import argparse
import json
import re
import shutil
import time
from pathlib import Path
import numpy as np
from multiplayer import profile
from path_tracing import pcm
from qa import JAR, SERVER_JAR, WORK, Instance, digest, fresh
from renditions import http, until

def run(o):
    name=o.prefix+'pulse'
    d=fresh(name)
    wave=fresh(name+'ear')/'mix.wav'
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,d/'eula.txt')
    ops=[profile('VinylTest',2)]
    if o.owner:ops.append(profile(o.owner,4))
    (d/'ops.json').write_text(json.dumps(ops)+'\n')
    result=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),instance=name,
        description='Seven collector voices, three pink-noise requests, vanilla HRTF. A 2600 ms render stall spans a real server pulse.',
        checks=[],runs=[],windowMs=20,stallMs=2600)
    common=['--fixture','--stage','duo']
    with Instance(name,'server',*common,port=o.port).ready() as s, \
            Instance(name+'ear','client',*common,'--directional','--capture-noise','--connect',port=o.port).ready(True) as c:
        c.do('focus','clear')
        s.console('tp VinylTest 0.5 -60 -4.5 0 0')
        s.console('fill -8 -60 -9 8 -52 7 oak_planks outline')
        s.console('fill -7 -60 -8 7 -60 6 air')
        s.do('bank 0:1:c 1:2:c 2:3:c 3:1:c 4:2:c 5:3:c 6:1:c')
        c.check('mix','tracked=7 ready=7 channels=7 feeds=3 windows=',timeout=18)
        until(c,lambda v:len(v['voices'])==7 and all(t.get('route') and t['dsp'] for t in v['voices'].values()))
        c.do('audio')
        assert c.read().split('CV_TEST DO audio')[-1].count('relative=0 directional=true hrtf=true hrtfStatus=1')==7
        first=http(c)
        assert first['/api/song/enhance/player/url']==3 and sum(n for k,n in first.items() if k.startswith('/signal/'))==3
        result['checks'].append('seven positioned HRTF voices, three signals')
        def info():
            return json.loads(c.do('pulseinfo').split('pulse=',1)[1].splitlines()[0])
        # Synchronize against the dedicated server's own tick count. This does
        # not inject any synthetic timing packet or change the game tick rate.
        time.sleep(1)
        for _ in range(1 if o.baseline else 3):
            ticks=int(re.search(r'ticksToPulse=(\d+)',s.do('pulsetick'))[1])
            if ticks<28:ticks+=100
            time.sleep(ticks*.05-1.05)
            previous=info()
            time.sleep(.25)
            start=wave.stat().st_size
            stall=c.do('pulseframe')
            a,b=[int(re.search(key+r'=(\d+)',stall)[1]) for key in ('stallBegin','stallEnd')]
            time.sleep(1.1)
            current=info()
            read=pcm(wave,start)
            rms=np.sqrt((read[:len(read)//960*960].reshape(-1,1920)**2).mean(axis=1))
            before,after=previous['voices'],current['voices']
            assert before.keys()==after.keys() and len(after)==7
            assert all(t['offset']>before[k]['offset'] for k,t in after.items())
            sync={v['sync'] for v in after.values()}
            assert len(sync)==1
            receipt=sync.pop()
            span=current['time']-previous['time']
            errors={k:t['pos']-before[k]['pos']-span for k,t in after.items()}
            row=dict(stallMs=b-a,receiptAfterStartMs=receipt-a,queuedMs=None if o.baseline else b-receipt,
                     positionErrorsMs=errors,intervalMs=span,windows=len(rms),
                     replaced=sum(t['cursor']!=before[k]['cursor'] for k,t in after.items()),
                     silentWindows=int((rms<1).sum()),minRms=round(float(rms.min()),3),
                     progress=all(t['bytes']>before[k]['bytes'] for k,t in after.items()),
                     requests=http(c))
            print('Clock delivery',row,flush=True)
            assert row['requests']==first and len(rms)>160 and b-a>=2590
            if o.baseline:
                # With staggered OpenAL queues the seven re-created voices can
                # overlap in the mix. Check their individual clocks directly.
                assert row['replaced']==7 and max(errors.values())< -1500
            else:
                assert a<receipt and row['queuedMs']>1500
                assert row['replaced']==row['silentWindows']==0 and row['minRms']>5 and row['progress']
                assert max(map(abs,errors.values()))<60
            result['runs'].append(row)
        result['checks'].append('real server pulses aligned to a render stall')
        result['checks'].append('previous client rewound' if o.baseline else 'stable cursors, clocks, signal and request counts')
        result['requests']=first
        s.do('bank 0:0 1:0 2:0 3:0 4:0 5:0 6:0')
        c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0')
    result['result']='baseline' if o.baseline else 'pass'
    (WORK/(name+'.json')).write_text(json.dumps(result,indent=2)+'\n')
    wave.unlink()
    print(result['result'],result['checks'])

if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('--prefix',required=True)
    p.add_argument('--eula-file',required=True)
    p.add_argument('--port',default=25862,type=int)
    p.add_argument('--owner')
    p.add_argument('--baseline',action='store_true',help='only for an old build known to rewind')
    run(p.parse_args())
