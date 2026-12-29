"""World-relative OpenAL Soft HRTF vs stereo. Fixed position & exactly periodic test tones."""
import time, json, subprocess, shutil
from pathlib import Path
import numpy as np
from artifacts import JAR, SERVER_JAR
from multiplayer import options, profile
from qa import WORK, Instance, fresh, digest
from path_tracing import pcm
from renditions import http
RATE=48000
TONES=[30,40,55,70,90,110,140,180,225,280,350,450,550,700,900,1150,1450,1900,2500,3500,5000,7000,10000,13500]
def signal(path):
    t=np.arange(RATE)/RATE
    rng=np.random.RandomState(1024)
    chunk=sum(490*np.sin(2*np.pi*(t*f+rng.uniform())) for f in TONES).round().astype('<i2')
    subprocess.run(['ffmpeg','-nostdin','-loglevel','error','-f','s16le','-ar','48000','-ac','1','-i','pipe:0',str(path)],input=chunk.tobytes()*150,check=True)
def sample(path):
    begin=path.stat().st_size
    time.sleep(1.35)
    raw=pcm(path,begin)
    assert len(raw)>=RATE
    start=(len(raw)-RATE)//2
    y=raw[start:start+RATE]
    amp=np.abs(np.fft.rfft(y*np.hanning(RATE)[:,None],axis=0)[TONES])*4/RATE
    db=10*np.log10(np.maximum(1,np.mean(amp*amp,axis=1))/490**2)
    return db.round(3)
def run(o):
    name=o.prefix+'bass'
    d=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,d/'eula.txt')
    (d/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    local=fresh(name+'ear')
    signal(local/'lossless.flac')
    config=local/'config/cloudvinyl/client.json'
    config.parent.mkdir(parents=True)
    config.write_text('{"collectorReverb":false,"bassCompensation":false}')
    wave=local/'mix.wav'
    data=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),tonesHz=TONES,levelDb={},diffDb={},checks=[])
    angles=[0,45,90,135,180,225,270,315]
    flags=['--fixture','--stage','duo']
    with Instance(name,'server',*flags,port=o.port).ready() as s,Instance(name+'ear','client',*flags,'--connect','--capture-noise','--menu','20.0.5',port=o.port).ready(True) as c:
        c.do('focus','clear','mouse 6 6')
        s.console('gamerule random_tick_speed 0')
        s.console('tp VinylTest 0.5 -60 -4.5 0 0')
        s.do('bank 3:31:c')
        c.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=18)
        first=http(c)
        def measure(mode,hrtf):
            c.check('screen',r'active=1 mixed=[1-9]',timeout=15)
            time.sleep(1.15)
            for attempt in range(10):
                c.do('audio','wait .12')
                log=c.read().split('CV_TEST DO audio')[-1]
                if ('hrtf='+str(hrtf).lower()+' hrtfStatus='+str(int(hrtf))) in log:break
            else:raise AssertionError(log[-800:])
            for angle in angles:
                s.console(f'tp VinylTest 0.5 -60 -4.5 {angle} 0')
                time.sleep(.56)
                row=sample(wave)
                data['levelDb'].setdefault(mode,{})[angle]=row.tolist()
                print(mode,angle,row,flush=True)
                if mode!='stereo':
                    delta=row-np.asarray(data['levelDb']['stereo'][angle])
                    data['diffDb'].setdefault(mode,{})[angle]=delta.round(3).tolist()
                    print('  bass, low mid, mid, high dB',*[round(float(np.mean(a)),2) for a in (delta[:8],delta[8:12],delta[12:17],delta[17:])],flush=True)
        measure('stereo',False)
        c.do('directional true')
        measure('hrtf',True)
        assert 'bassCompensation' in c.do('menu','wait .45','buttons')
        c.do('tap bassCompensation','tap done')
        measure('corrected',True)
        c.do('directional false')
        measure('bypassed',False)
        def delta(mode):
            return np.asarray(list(data['diffDb'][mode].values()))[:,:8]
        change={mode:float(delta(mode).mean().round(3)) for mode in ('hrtf','corrected','bypassed')}
        data['meanBassDb']=change
        assert change['hrtf']< -4 and abs(change['corrected'])<2,change
        assert np.max(np.abs(delta('bypassed')))<.4,change
        assert np.max(np.abs(delta('corrected').mean(axis=1)))<4
        assert http(c)==first, http(c)
        data['requests']=first
        s.do('bank 3:0')
        c.check('mix','tracked=0 ready=0',timeout=10)
        c.do('directional true','wait 1')
        samples={}
        def play(label,category,kind,relative=False):
            import re
            c.do('staticSound '+category+' '+kind+' '+str(relative).lower(),'wait .4')
            # Sample the buffer actually bound to the playing OpenAL source.
            for attempt in range(10):
                c.do('staticLevel','wait .1')
                row=c.read().split('CV_TEST DO staticLevel')[-1]
                found=re.search(r'static playing=true event=(\S+) active=(\w+) relative=(\d) gain=([.0-9]+) buffer=([1-9]\d*) channels=1',row)
                if found:break
            else:raise AssertionError(row[-500:])
            path,active,rel,gain,buffer=found.groups()
            assert bool(int(rel))==relative and float(gain)>.1
            samples[label]=dict(path=path,active=active,relative=relative,gain=gain,buffer=int(buffer))
            print(label,samples[label])
            c.do('staticSound STOP unused false')
            return int(buffer)
        bee=play('bee','NEUTRAL','bee')
        rock=play('stone','BLOCKS','stone')
        ui=play('sameFileUI','UI','stone',True)
        assert rock==play('worldAgain','BLOCKS','stone')!=ui
        c.do('menu','wait .25','tap bassCompensation','tap done')
        assert play('beeOff','NEUTRAL','bee')!=bee
        assert play('stoneOff','BLOCKS','stone')==ui==play('interfaceOff','UI','stone',True)
        assert samples['bee']['active']=='true' and samples['stoneOff']['active']=='false'
        assert samples['stone']['path']==samples['stoneOff']['path']==samples['sameFileUI']['path']
        c.do('menu','wait .25','tap bassCompensation','tap done')
        assert play('secondBee','NEUTRAL','bee')==bee
        assert play('musicBypass','MUSIC','stone')==ui
        c.do('directional false','wait .8')
        assert play('stereo','BLOCKS','stone')==play('stereoUI','UI','stone',True)
        assert samples['stereo']['active']=='false'
        data['static']=samples
        data['checks'].append('Vanilla stone and bee, separate buffered world audio, UI and MUSIC categories bypass, same-resource reuse and reload')
    data['checks'].append('8 directions, 24 equal-amplitude tones, two-ear mean power, live HRTF change, no extra requests')
    data['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(data,indent=2)+'\n')
    wave.unlink()
    (local/'lossless.flac').unlink()
if __name__=='__main__':run(options())
