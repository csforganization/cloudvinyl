"""A matched set of recordings for the offline player. Only RoomLab's synthetic tap is used."""
import json
import shutil
import subprocess
import time
import wave
from pathlib import Path

import numpy as np

from multiplayer import options, profile
from path_tracing import RATE, pcm
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from renditions import details, http, until

SCENES={'open':'DIRECT','closed':'TRANSMITTED','solid':'TRANSMITTED','over':'REFLECTED',
        'east':'EDGE','west':'EDGE','corner':'EDGE','blockedCorner':'TRANSMITTED'}

def triggered(samples,trigger):
    """Capture both ears together. Keep the original levels and the interaural delay."""
    indices=np.flatnonzero(np.max(np.abs(samples),axis=1)>trigger)
    if not len(indices):return
    peaks=indices[np.r_[True,np.diff(indices)>RATE]]
    for peak in peaks:
        start=peak-RATE//8
        if start>=0 and start+3*RATE<=len(samples):
            return samples[start:start+3*RATE]

def save(file,signal,trigger):
    peak=int(np.max(np.abs(signal)))
    rms=np.sqrt((signal**2).mean(axis=0))
    assert trigger<peak<32767
    if trigger<900:
        assert rms.max()>1 and np.max(np.abs(signal[:RATE//10]))<5 and np.max(np.abs(signal[-RATE//5:]))<5
    else:assert rms.min()>10
    # The entire burst is shorter than 120 ms and begins around 125 ms.
    # Exclude any spurious additional event or a truncated tail.
    assert np.max(np.abs(signal[:RATE//10]))<150 and np.max(np.abs(signal[-RATE//5:]))<150
    with wave.open(str(file),'wb') as w:
        w.setparams((2,2,RATE,len(signal),'NONE','not compressed'))
        w.writeframes(signal.astype('<i2').tobytes())
    return dict(sha256=digest(file),stereo=rms.round(4).tolist(),peak=peak,
                panDb=round(float(20*np.log10(rms[1]/rms[0])),3))

def run(o):
    root=o.prefix+'examples'
    directory=fresh(root)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,directory/'eula.txt')
    ops=[profile('VinylTest',2)]
    if o.owner:ops.append(profile(o.owner,4))
    (directory/'ops.json').write_text(json.dumps(ops)+'\n')
    raw=WORK/(o.prefix+'taps')/'personalOff.wav'
    lab=json.loads((WORK/(o.prefix+'lab.json')).read_text())
    assert lab['sha256']==digest(JAR) and lab['samples']['personalOff']['sha256']==digest(raw)
    with wave.open(str(raw),'rb') as dry:
        assert dry.getparams()[:4]==(1,2,RATE,3*RATE)
        source=dry.readframes(3*RATE)
    folders=[fresh(root+suffix) for suffix in ('plain','hrtf')]
    clips=fresh(root+'taps')
    signal='pulse.flac'
    subprocess.run(['ffmpeg','-nostdin','-loglevel','error','-f','s16le','-ar',str(RATE),'-ac','1',
                    '-i','pipe:0','-threads','1',str(folders[0]/signal)],input=source*55,check=True)
    shutil.copyfile(folders[0]/signal,folders[1]/signal)
    data=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),instance=root,
              sourceSha256=digest(raw),strength=.65,sampleRate=RATE,clips={},requests={},checks=[],
              geometry=dict(floor=-60,ceiling=-52,wallTop=-57,source=[.5,-59.5,2.5]),
              method='Two co-located players, one vanilla stereo and one vanilla HRTF. Same dry tap, '
                     'unmodified stereo samples from OpenAL Soft. Same scenes with and without tracing.')
    flags=['--fixture','--stage','duo']
    def client(index):
        switches=['--directional'] if index else []
        return Instance(folders[index].name,'client',*flags,'--capture-noise','--menu','20.0.5',
                        '--user',('VinylTest','GuestTest')[index],*switches,'--connect',port=o.port)
    with Instance(root,'server',*flags,port=o.port).ready() as s, client(0) as a, client(1) as b:
        clients={'plain':a,'hrtf':b}
        for c in clients.values():
            c.ready(True)
            c.do('focus','clear','mouse 4 4')
        # Reuse the eight-block ceiling from the HRTF test. In a six-block
        # room the reflected segment would intersect the top of the barrier
        # near the jukebox before ever reaching the listener.
        for cmd in ('gamerule random_tick_speed 0','time set noon','weather clear',
                    'team add audience','team modify audience collisionRule never','team join audience @a',
                    'fill -8 -60 -9 8 -52 7 oak_planks outline','fill -7 -60 -8 7 -60 6 air',
                    'tp @a 0.5 -60 -4.5 0 0'):
            s.console(cmd)
        wall='fill -7 -60 0 7 -53 0 stone'
        s.console(wall)
        s.do('acousticDoor true','bank 3:33:c')
        cursor={}
        for key,c in clients.items():
            c.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=20)
            base=data['requests'][key]=http(c)
            assert base['/signal/900033/pulse.flac']==base['/api/song/enhance/player/url']==1
            assert all(n==1 for n in base.values())
        data['checks'].append('One collector, one loopback FLAC transfer per listener')
        waves={k:c.d/'mix.wav' for k,c in clients.items()}
        def record(place,tracing):
            # Wait for the block updates, new geometry and the acoustic transition.
            time.sleep(.94)
            expected=SCENES[place] if tracing else None
            ear=-4.5 if place in ('corner','blockedCorner') else .5
            def settled(v):
                r=v['voices'].get('0',{})
                if not (v['pathTracing']==tracing and v['strength']==.65 and not v['building']
                        and r.get('dsp') and r.get('collector') and r.get('route')==expected):return False
                if abs(r['listener'][0]-ear)>.001 or abs(r['listener'][2]+4.5)>.001:return False
                if expected=='EDGE' and place in ('east','west'):return (r['x']-.5)*(1 if place=='east' else -1)>2
                if expected=='TRANSMITTED' and place=='solid':return r['loss']>.65
                return True
            for k,c in clients.items():
                v=until(c,settled)
                voice=v['voices']['0']
                assert cursor.setdefault(k,voice['cursor'])==voice['cursor']
                c.do('audio')
                status='true hrtf=true hrtfStatus=1' if k=='hrtf' else 'false hrtf=false hrtfStatus=0'
                info=c.read().split('CV_TEST DO audio')[-1]
                assert 'relative=0 directional='+status in info and 'openal playing=true distance=64.0' in info
            time.sleep(.96)
            begin={k:w.stat().st_size for k,w in waves.items()}
            found={}
            trigger=16 if tracing and place=='blockedCorner' else 900
            deadline=time.monotonic()+8
            while len(found)<len(clients):
                time.sleep(.20)
                for k,w in waves.items():
                    if k in found or w.stat().st_size-begin[k]<3*RATE*4:continue
                    take=triggered(pcm(w,begin[k]),trigger)
                    if take is not None:found[k]=take
                assert time.monotonic()<deadline,(place,tracing,found.keys())
            for k,c in clients.items():
                v=details(c)
                r=v['voices']['0']
                assert r.get('route')==expected and r['cursor']==cursor[k] and http(c)==data['requests'][k]
                assert abs(r['physical']-r['radius'])<.001
                name=place+('' if tracing else 'Light')+('Hrtf' if k=='hrtf' else '')
                row=data['clips'][name]=save(clips/(name+'.wav'),found[k],trigger)
                row.update(scene=place,route=expected,tracing=tracing,hrtf=k=='hrtf',
                           turn=[r['x'],r['y'],r['z']] if expected in ('EDGE','REFLECTED') else None,
                           **{p:r.get(p) for p in ('listener','located','cursor','physical','radius','extraMs','backend')})
                if trigger<900:
                    assert r['wallMetres']>4 and r['room']['wet']==0 and r['returnGain']==0
                    assert row['peak']<data['clips'][name.replace('blockedCorner','corner')]['peak']*.1
                if place in ('east','west'):
                    pan=row['panDb']*(1 if place=='west' else -1)
                    assert (pan>1 if tracing else abs(pan)<.6),row
                if expected=='REFLECTED':assert r['extraMs']>10 and abs(r['y']+52)<.01
                print('Tap',name,expected,row['panDb'],row['peak'],flush=True)
        for tracing in (True,False):
            if not tracing:
                s.console('fill -7 -60 -8 7 -53 0 air')
                s.console('tp @a 0.5 -60 -4.5 0 0')
                s.console(wall)
                s.do('acousticDoor true')
                for c in clients.values():
                    c.do('focus','menu','wait .35','tap pathTracing','wait .35','tap done')
            record('open',tracing)
            s.do('acousticDoor false')
            record('closed',tracing)
            s.console(wall)
            record('solid',tracing)
            s.console('fill -7 -57 0 7 -53 0 air')
            record('over',tracing)
            for name,x in [('east',3),('west',-3)]:
                s.console(wall)
                s.console(f'fill {x} -60 0 {x} -59 0 air')
                record(name,tracing)
            s.console('fill -7 -60 0 7 -53 0 air')
            s.console('fill -3 -60 -8 7 -53 0 stone')
            s.console('tp @a -4.5 -60 -4.5 0 0')
            record('corner',tracing)
            s.console('fill -7 -60 -1 7 -53 -1 stone')
            record('blockedCorner',tracing)
            data['checks'].append(('Tracked' if tracing else 'Light')+' stereo and HRTF for eight geometries')
        assert len(data['clips'])==32
        s.do('bank 3:0')
        for k,c in clients.items():
            c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0')
            assert http(c)==data['requests'][k]
        assert 'CV_TEST HTTP' not in s.read()
        data['checks'].append('One cursor per player across door, ceiling, openings, L-bend and setting changes')
    data['result']='pass'
    (WORK/(root+'.json')).write_text(json.dumps(data,indent=2)+'\n')
    for folder in folders:
        (folder/'mix.wav').unlink()
        (folder/signal).unlink()
    print('PASS',data['checks'])

if __name__=='__main__':run(options())
