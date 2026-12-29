"""Measure levels from the real vanilla stereo mixer using only local generated noise."""
from collections import Counter
import json, math, os, re, shutil, struct, time
from pathlib import Path
import numpy as np
from multiplayer import options,profile
from qa import SERVER_JAR, WORK,JAR,Instance,digest,fresh

def measure(path,span):
    begin,end=span
    with path.open('rb') as f:
        header=f.read(128)
        assert header[:4]==b'RIFF' and header[8:12]==b'WAVE'
        fmt=header.index(b'fmt ')+8
        assert struct.unpack_from('<HI',header,fmt+2)==(2,48000)
        assert struct.unpack_from('<H',header,fmt+14)[0]==16
        first=header.index(b'data')+8
        samples=(end-begin)//4
        assert samples>=96000
        f.seek(begin-(begin-first)%4)
        data=np.frombuffer(f.read(samples*4),dtype='<i2').astype(np.float64).reshape(-1,2)
    pieces=np.array_split(data,12)
    return dict(frames=len(data),rms=round(float(np.sqrt(np.mean(data**2))),4),
                stereo=np.sqrt(np.mean(data**2,axis=0)).round(4).tolist(),
                minSectionRms=round(min(float(np.sqrt(np.mean(s**2))) for s in pieces),4),
                peak=int(np.abs(data).max()))

def run(opt):
    name=opt.prefix+'levels'
    server_dir=fresh(name)
    client_dir=fresh(name+'listener')
    wave=client_dir/'mix.wav'
    if opt.eula_file:
        assert 'eula=true' in Path(opt.eula_file).read_text().splitlines()
        shutil.copyfile(opt.eula_file,server_dir/'eula.txt')
    else: assert os.getenv('CV_ACCEPT_EULA')=='true'
    ops=[profile('VinylTest',2)]
    if opt.owner: ops.append(profile(opt.owner,4))
    (server_dir/'ops.json').write_text(json.dumps(ops,indent=2)+'\n')
    common=['--fixture','--stage','duo']
    flags=['--directional'] if opt.directional else []
    readings={}
    with Instance(name,'server',*common,port=opt.port) as s:
        s.ready()
        assert all(op in json.loads((server_dir/'ops.json').read_text()) for op in ops)
        with Instance(name+'listener','client',*common,'--capture-noise','--connect',*flags,port=opt.port) as c:
            c.ready(True)
            assert 'Wave File Writer' in c.read() and wave.is_file()
            c.do('focus','clear','localcatalog')
            s.console('tp VinylTest 0.5 -60 -1.5 0 0')
            def bank(slots):
                s.do('bank '+' '.join(f'{index}:{song}' for index,song in slots.items()))
            def expect(channels,songs):
                return c.check('mix',f'tracked={channels} ready={channels} channels={channels} feeds={songs} windows={songs} pool={songs} failed=0',timeout=15)
            def sample(key,channels,songs):
                state=expect(channels,songs)
                if channels:
                    c.do('audio')
                    time.sleep(.3)
                    probe=c.read().split('CV_TEST DO audio')[-1]
                    flag=str(opt.directional).lower()
                    assert probe.count('openal playing=true distance=64.0 rolloff=1.0 gain=1.0')==channels,probe
                    assert probe.count(' gain=4.0')==channels,probe
                    assert probe.count('relative=0 directional='+flag+' hrtf='+flag+' hrtfStatus='+str(int(opt.directional)))==channels
                time.sleep(1)
                a=wave.stat().st_size
                time.sleep(3)
                b=wave.stat().st_size
                row=measure(wave,(a,b))
                row.update(channels=channels,feeds=songs,
                           openALGain=[float(x) for x in re.findall(r'rolloff=1.0 gain=([0-9.]+)',probe)] if channels else [],
                           copies=dict(re.findall(r'(9000\d\d)=(\d+)',state)),
                           requests=dict(Counter(re.findall(r'CV_TEST HTTP /signal/(\d+) 200',c.read()))))
                assert sum(map(int,row['copies'].values()))==channels
                readings[key]=row
                print(key,row,flush=True)
            bank({3:1})
            sample('single',1,1)
            bank({3:0})
            expect(0,0)
            bank({i:1 for i in (1,2,3,4)})
            sample('four',4,1)
            bank({i:0 for i in (1,2,3,4)})
            expect(0,0)
            bank({i:1 for i in range(7)})
            sample('seven',7,1)
            # Two more song IDs start at different times. This avoids playing the
            # very same portion of our deterministic noise as three separate songs.
            bank({0:0,6:0})
            expect(5,1)
            bank({0:2})
            expect(6,2)
            time.sleep(3.5)
            bank({6:3})
            sample('mixed',7,3)
            bank({i:0 for i in range(7)})
            sample('ejected',0,0)
            assert 'CV_TEST HTTP' not in s.read()
    base=readings['single']['rms']
    assert base>4 and readings['ejected']['peak']<=1
    for name_key,extra in (('single',1),('four',2),('seven',3),('mixed',5)):
        value=readings[name_key]
        value['relativeRms']=round(value['rms']/base,4)
        value['changeDb']=round(20*math.log10(value['rms']/base),2)
        assert value['minSectionRms']>1
        assert sum(value['requests'].values())==extra
    result=dict(instance=name,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),result='pass',directionalAudio=opt.directional,
        fixture='loopback synthetic pink noise, 3-second windows, staggered starts for distinct IDs',
        sampleRate=48000,units='stereo PCM 16-bit, combined channel RMS',samples=readings)
    (WORK/(name+'.json')).write_text(json.dumps(result,indent=2)+'\n')
    wave.unlink()
    print('PASS',name)

if __name__=='__main__':run(options())
