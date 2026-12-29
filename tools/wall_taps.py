"""Matched old/new wall auditions. Only a seeded, locally synthesized noise pulse is served."""
import argparse, hashlib, json, math, shutil, subprocess, time, wave
import numpy as np
from artifacts import PROBE
from multiplayer import profile
from path_tracing import pcm, RATE
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from renditions import http, until

CASES=('air','stone1','stone2','stone3','stone6','bore','side')
BASELINE='a688b28182247ef449dc3d2baeb418bdb83f8e3798d7f1ee966fdd9ef9d1fd49'
FRAMES=7*RATE//2
def stimulus():
    # Dry filtered noise, no samples from a media service. The broad spectrum
    # reveals both wall attenuation and the change in spectral balance.
    n=RATE*5//4
    rng=np.random.default_rng(900033)
    noise=rng.uniform(-1,1,n)
    low=mid=0.
    source=np.zeros(RATE*4,dtype='<i2')
    for i,x in enumerate(noise):
        low+=.025*(x-low)
        mid+=.2*(x-mid)
        t=i/RATE
        envelope=min(1,t/.014,(1.25-t)/.39)
        source[i+RATE//8]=round(11000*envelope*(.32*x+.38*mid+3.4*low))
    return source.tobytes()

def capture(samples):
    # Locate the leading edge by 10 ms windows. For a six-layer partition,
    # individual taps are almost silent. Never rescale the recording.
    side=RATE//100
    blocks=samples[:len(samples)//side*side].reshape(-1,side,2)
    rms=np.sqrt((blocks**2).mean(axis=(1,2)))
    on=np.flatnonzero(rms>4)
    if len(on)==0:return
    for f in on[np.r_[True,np.diff(on)>70]]:
        start=(f-14)*side
        if start<0 or start+FRAMES>len(samples):continue
        data=samples[start:start+FRAMES]
        if np.max(abs(data[:RATE//10]))>4 or np.max(abs(data[-RATE//10:]))>4:continue
        return data

def save(path,raw):
    peak=int(np.max(abs(raw)))
    body=raw[round(.20*RATE):round(.95*RATE)]
    rms=np.sqrt((body**2).reshape(-1,RATE//20,2).mean(axis=(1,2)))
    assert 10<peak<32767 and rms.min()>4 and rms.min()>.45*rms.max(),(peak,rms)
    with wave.open(str(path),'wb') as w:
        w.setparams((2,2,RATE,FRAMES,'NONE','not compressed'))
        w.writeframes(raw.astype('<i2').tobytes())
    return dict(sha256=digest(path),peak=peak,rms=round(float(np.sqrt(np.mean(body**2))),4),
                minRms=round(float(rms.min()),4),frames=len(raw))

def run(o):
    name=o.prefix+'walltaps'
    root=fresh(name)
    assert (digest(JAR)==BASELINE)==o.baseline
    assert 'eula=true' in open(o.eula_file).read().splitlines()
    shutil.copyfile(o.eula_file,root/'eula.txt')
    (root/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    dirs=[fresh(name+k) for k in ('plain','hrtf')]
    clips=fresh(name+'clips')
    source=stimulus()
    subprocess.run(['ffmpeg','-nostdin','-loglevel','error','-f','s16le','-ar',str(RATE),'-ac','1',
                    '-i','pipe:0','-threads','1',str(dirs[0]/'pulse.flac')],input=source*41,check=True)
    shutil.copyfile(dirs[0]/'pulse.flac',dirs[1]/'pulse.flac')
    data=dict(instance=name,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
              sourceSha256=hashlib.sha256(source).hexdigest(),signalSha256=digest(dirs[0]/'pulse.flac'),
              sampleRate=RATE,strength=.65,geometry=dict(ear=[.5,-58.38,-8.5],source=[.5,-59.5,2.5],floor=-60,ceiling=-52),
              clips={},requests={},checks=[])
    flags=['--fixture','--stage','duo']
    def client(idx):
        settings=['--directional'] if idx else []
        return Instance(dirs[idx].name,'client',*flags,'--capture-noise',*settings,
                        '--user',('VinylTest','GuestTest')[idx],'--connect',port=o.port)
    with Instance(name,'server',*flags,port=o.port).ready() as s,client(0) as a,client(1) as b:
        clients={'plain':a,'hrtf':b}
        for c in clients.values():
            c.ready(True)
            c.do('focus','clear','mouse 4 4')
        for cmd in ('gamerule random_tick_speed 0','gamerule send_command_feedback false','time set noon','weather clear',
                    'team add audience','team modify audience collisionRule never','team join audience @a',
                    'fill -9 -60 -12 9 -52 8 oak_planks hollow','fill -8 -60 -11 8 -60 7 air',
                    'fill -8 -52 -11 8 -52 7 sea_lantern','tp @a 0.5 -60 -8.5 0 0'):
            s.console(cmd)
        s.do('bank 3:33:c')
        for key,c in clients.items():
            c.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=25)
            data['requests'][key]=http(c)
            assert http(c)=={'/api/v3/song/detail':1,'/api/song/enhance/player/url':1,'/signal/900033/pulse.flac':1}
        data['checks'].append('One authorized local signal per player')
        cursor={}
        waves={k:c.d/'mix.wav' for k,c in clients.items()}
        for label in CASES:
            if label.startswith('stone'):
                s.console(f'fill -8 -60 {1-int(label[-1])} 8 -53 0 stone')
            elif label=='bore':s.console('fill 0 -60 -5 0 -58 0 air')
            elif label=='side':
                s.console('fill -8 -60 -5 8 -53 -1 air')
                s.console('fill -8 -60 0 8 -53 0 stone')
                s.console('fill 3 -60 0 3 -58 0 air')
            expected='EDGE' if label=='side' else 'TRANSMITTED' if label.startswith('stone') else 'DIRECT'
            def ready(test):
                v=test['voices'].get('0',{})
                if not (test['pathTracing'] and not test['building'] and test['strength']==.65
                        and v.get('route')==expected and v.get('dsp')):return False
                if not o.baseline and label.startswith('stone'):
                    return int(label[-1])<=v['wallMetres']<int(label[-1])+.05 and v['returnGain']==0
                return True
            time.sleep(1)
            for k,c in clients.items():
                v=until(c,ready)['voices']['0']
                assert cursor.setdefault(k,v['cursor'])==v['cursor']
                assert all(abs(x-y)<.001 for x,y in zip(v['listener'],data['geometry']['ear']))
                assert abs(v['physical']-v['radius'])<.002
                c.do('audio')
                status='true hrtf=true hrtfStatus=1' if k=='hrtf' else 'false hrtf=false hrtfStatus=0'
                info=c.read().split('CV_TEST DO audio')[-1]
                assert 'relative=0 directional='+status in info and 'openal playing=true distance=64.0' in info
            time.sleep(1.15)
            starts={k:path.stat().st_size for k,path in waves.items()}
            end=time.monotonic()+13
            found={}
            while len(found)<2:
                time.sleep(.16)
                for k,path in waves.items():
                    if k in found or path.stat().st_size-starts[k]<4*FRAMES:continue
                    part=capture(pcm(path,starts[k]))
                    if part is not None:found[k]=part
                assert time.monotonic()<end,(label,list(found))
            for k,c in clients.items():
                test=until(c,ready)
                v=test['voices']['0']
                assert ready(test) and v['cursor']==cursor[k] and http(c)==data['requests'][k]
                row=save(clips/(label+'-'+k+'.wav'),found[k])
                bank=data['clips'].setdefault(k,{})
                bank[label]=row
                row.update(route=expected,cursor=v['cursor'],deltaDb=round(20*math.log10(row['rms']/bank['air']['rms']),2))
                if not o.baseline:row.update(wall=v['wallMetres'],directHF=v['directHF'],directGain=v['directGain'])
                print(k,label,row['peak'],row['rms'],row['deltaDb'],flush=True)
        for bank in data['clips'].values():
            assert abs(bank['bore']['deltaDb'])<1
            if not o.baseline:
                db=[bank[key]['deltaDb'] for key in CASES[:5]]
                assert all(x-y>5 for x,y in zip(db,db[1:])) and db[4]<-42 and bank['side']['deltaDb']>db[1]+2,db
        data['checks'].append('Matched output without gain normalization at the same physical distance')
        s.do('bank 3:0')
        for k,c in clients.items():
            c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0')
            assert http(c)==data['requests'][k]
        assert 'CV_TEST HTTP' not in s.read()
        data['checks'].append('Same cursor for all seven layouts and no server requests')
    data['result']='baseline' if o.baseline else 'pass'
    (WORK/(name+'.json')).write_text(json.dumps(data,indent=2)+'\n')
    for folder in dirs:
        (folder/'mix.wav').unlink()
        (folder/'pulse.flac').unlink()

if __name__=='__main__':
    ap=argparse.ArgumentParser()
    ap.add_argument('--prefix',required=True)
    ap.add_argument('--port',type=int,required=True)
    ap.add_argument('--eula-file',required=True)
    ap.add_argument('--baseline',action='store_true')
    run(ap.parse_args())
