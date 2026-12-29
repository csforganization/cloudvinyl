"""Two perspectives on one jukebox, one default desktop and one simulated Android launcher."""
import json
import os
import shutil
import time
from pathlib import Path
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from multiplayer import options, profile
import numpy as np
from path_tracing import sample, pcm, RATE
from renditions import until, http, details

def localization(path,start):
    # Bass is nearly centered in the OpenAL Soft HRTF. Reinstating it can
    # shrink wideband ILD without changing either the treble ILD or delay.
    # Measure both cues, plus a matched pair without the low shelf.
    x=pcm(path,start)
    n=4096
    frames=x[:len(x)//n*n].reshape(-1,n,2)
    fft=np.fft.rfft(frames*np.hanning(n)[None,:,None],axis=1)
    f=np.fft.rfftfreq(n,1/RATE)
    def pan(lo,hi):
        power=(np.abs(fft[:,(f>=lo)&(f<hi)])**2).mean(axis=(0,1))
        return round(float(10*np.log10(power[1]/power[0])),2)
    corr=np.fft.irfft((fft[:,:,1]*fft[:,:,0].conj()).mean(axis=0))
    delay=int(np.argmax(np.roll(corr,40)[:81]))-40
    return dict(lowPanDb=pan(30,180),midPanDb=pan(250,1200),
                treblePanDb=pan(1200,6000),rightDelayFrames=delay)

def run(o):
    name=o.prefix+'listeners'
    root=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,root/'eula.txt')
    ops=[profile('VinylTest',2)]
    if o.owner:ops.append(profile(o.owner,4))
    (root/'ops.json').write_text(json.dumps(ops)+'\n')
    data=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),instance=name,checks=[],scenes={},
        method='Two isolated Linux clients, second with simulated POJAV_NATIVEDIR. Separate OpenAL recordings. Both face one source from 7 blocks away.')
    flags=['--fixture','--stage','duo']
    def client(suffix,user,phone):
        folder=fresh(name+suffix)
        prior=os.environ.pop('POJAV_NATIVEDIR',None)
        try:
            if phone:os.environ['POJAV_NATIVEDIR']=str(folder/'launcher-placeholder')
            extra=['--loader','0.19.3','--api','0.154.0'] if phone else ['--directional']
            return Instance(name+suffix,'client',*flags,'--user',user,'--connect','--capture-noise',
                            '--menu','20.0.5',*extra,port=o.port)
        finally:
            if prior is not None:os.environ['POJAV_NATIVEDIR']=prior
            else:os.environ.pop('POJAV_NATIVEDIR',None)
    with Instance(name,'server',*flags,port=o.port).ready() as s, \
            client('a','VinylTest',False) as a, client('b','GuestTest',True) as b:
        clients={'desktop':a,'pojav':b}
        for c in clients.values():
            c.ready(True)
            c.do('focus','clear','mouse 4 4')
        s.console('gamerule random_tick_speed 0')
        s.console('tp VinylTest 0.5 -60 -4.5 0 0')
        s.console('tp GuestTest 0.5 -60 9.5 180 0')
        s.console('fill -8 -60 -9 8 -54 13 oak_planks outline')
        s.console('fill -7 -60 -8 7 -60 12 air')
        def wall(z,x):
            s.console(f'fill -7 -60 {z} 7 -55 {z} stone')
            if x is not None:s.console(f'fill {x} -60 {z} {x} -59 {z} air')
        wall(0,3)
        wall(5,3)
        s.do('bank 3:1:c')
        initial={}
        for key,c in clients.items():
            c.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=25)
            c.do('audio')
            hrtf='true' if c==a else 'false'
            assert ('relative=0 directional='+hrtf+' hrtf='+hrtf) in c.read().split('CV_TEST DO audio')[-1]
            initial[key]=http(c)
            assert initial[key]['/signal/900001']==1 and initial[key]['/api/song/enhance/player/url']==1
        data['requests']=initial
        origin={}
        def record(label,routes):
            entries=data['scenes'][label]={}
            for (key,c),route in zip(clients.items(),routes,strict=True):
                def stable(v):
                    voice=v['voices'].get('0',{})
                    return (v['pathTracing']==(route is not None) and not v['building'] and
                            voice.get('route')==route and voice.get('dsp') and voice.get('collector'))
                voice=until(c,stable,timeout=10)['voices']['0']
                assert abs(voice['physical']-7.089)<.01
                assert voice['cursor']==origin.setdefault(key,voice['cursor'])
                assert http(c)==initial[key]
            time.sleep(1.2)
            for (key,c),route in zip(clients.items(),routes,strict=True):
                voice=details(c)['voices']['0']
                assert voice.get('route')==route and voice['cursor']==origin[key]
                assert abs(voice['radius']-voice['physical'])<.001
                entries[key]={k:voice.get(k) for k in ('cursor','route','backend','loss','physical','radius',
                                                        'listener','located','position')}
            spans={k:(c.d/'mix.wav').stat().st_size for k,c in clients.items()}
            time.sleep(1.4)
            for key,c in clients.items():
                out=entries[key]['audio']=sample(c.d/'mix.wav',spans[key])
                if key=='desktop':
                    out.update(localization(c.d/'mix.wav',spans[key]))
                    sign={'defaults':-1,'phoneOff':-1,'both':-1,'swapped':1,'rawEast':-1,'rawWest':1}.get(label,0)
                    if sign:
                        assert (out['panDb']*sign>0 and out['treblePanDb']*sign>3 and
                                out['midPanDb']*sign>1 and out['rightDelayFrames']*sign<=-3),out
                    else:
                        assert abs(out['treblePanDb'])<.6 and abs(out['rightDelayFrames'])<=1,out
                assert out['minRms']>4
                assert http(c)==initial[key]
            print(label,entries,flush=True)
            return [r['audio']['panDb'] for r in entries.values()]
        left,first_right=record('defaults',['EDGE','EDGE'])
        assert left<0 and first_right>2
        data['checks'].append('Both defaults follow their own doorway, including the simulated Android launcher')
        for key,c in clients.items():
            c.do('focus','menu','wait .4','mouse 6 6')
            c.shot('listener-'+key)
            c.do('tap done')
        def toggle_phone():
            b.do('focus','menu','wait .4','tap pathTracing','wait .4','tap done')
        toggle_phone()
        other,center=record('phoneOff',['EDGE',None])
        assert abs(other-left)<1 and abs(center)<.6
        data['checks'].append('Mobile listener can opt out without changing the desktop route')
        toggle_phone()
        other,right=record('both',['EDGE','EDGE'])
        assert abs(other-left)<1 and right>2 and abs(right-first_right)<1
        data['checks'].append('Same source and facing centerline, opposite arrival angles with both paths enabled')
        wall(0,None)
        closed,unchanged=record('oneClosed',['TRANSMITTED','EDGE'])
        assert abs(closed)<.6 and abs(unchanged-right)<1
        data['checks'].append('Blocking only the first listener leaves the other path unchanged')
        wall(0,-3)
        wall(5,-3)
        right,left=record('swapped',['EDGE','EDGE'])
        assert right>0 and left< -2
        data['checks'].append('Moving both openings reverses the two outputs without new requests or cursors')
        def shelf():
            a.do('focus','menu','wait .4','tap bassCompensation','wait .4','tap done')
        shelf()
        raw,peer=record('rawWest',['EDGE','EDGE'])
        assert raw>1 and abs(peer-left)<1
        wall(0,3)
        raw_left,other=record('rawEast',['EDGE','EDGE'])
        assert raw_left< -1 and abs(other-left)<1
        for ref,active in [('rawWest','swapped'),('rawEast','both')]:
            r,t=(data['scenes'][k]['desktop']['audio'] for k in (ref,active))
            assert abs(r['treblePanDb']-t['treblePanDb'])<.6
            assert abs(r['rightDelayFrames']-t['rightDelayFrames'])<=1
        data['checks'].append('Matched bass on/off: both >3 dB treble separation, consistent interaural delays, raw broadband >1 dB')
        shelf()
        a.do('focus','menu','wait .4','tap pathTracing','wait .4','tap done')
        centered,again=record('localOnly',[None,'EDGE'])
        assert abs(centered)<.6 and abs(again-left)<1
        data['checks'].append('Changing the desktop preference cannot disable a peer’s signal processing')
        s.do('bank 3:0')
        for c in clients.values():
            c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0')
        assert 'CV_TEST HTTP' not in s.read()
    for c in clients.values():(c.d/'mix.wav').unlink()
    data['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(data,indent=2)+'\n')
    print('PASS',data['checks'])

if __name__=='__main__':run(options())
