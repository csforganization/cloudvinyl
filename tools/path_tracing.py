"""Measure voxel routing, real OpenAL output and per-tick sampling cost in an isolated world."""
import json, math, os, shutil, subprocess, time, wave as audio_wave
from pathlib import Path
import numpy as np
from multiplayer import options,profile
from qa import SERVER_JAR,JAR,WORK,Instance,digest,fresh
from renditions import details,until,http
from artifacts import PROBE,ROOT

RATE=48000
def pcm(wave,start):
    with wave.open('rb') as f:
        header=f.read(128)
        first=header.index(b'data')+8
        f.seek(start-(start-first)%4)
        data=f.read()
    return np.frombuffer(data[:len(data)//4*4],dtype='<i2').astype(float).reshape(-1,2)

def band(data):
    # Spectral balance in 32 ms frames. The ratio is insensitive to the
    # vanilla distance gain, left/right panning and the nominal test level.
    n=1536
    frames=data[:len(data)//n*n].reshape(-1,n,2)
    fft=np.abs(np.fft.rfft(frames*np.hanning(n)[None,:,None],axis=1))**2
    hz=np.fft.rfftfreq(n,1/RATE)
    def power(lo,hi):
        return fft[:,(hz>=lo)&(hz<hi)].mean(axis=(1,2))
    return 10*np.log10(np.maximum(1,power(6500,11500))/np.maximum(1,power(240,1200)))

def sample(wave,start):
    data=pcm(wave,start)
    assert len(data)>RATE*.85,len(data)
    ratio=band(data)
    stereo=np.sqrt((data**2).mean(axis=0))
    rms=np.sqrt(np.mean(data.reshape(-1)**2))
    # A fully panned side path can have an exactly silent channel. Its dB
    # ratio is undefined. Preserve the measured pair and write valid JSON.
    pan=round(float(20*np.log10(stereo[1]/stereo[0])),2) if min(stereo)>0 else None
    return dict(frames=len(data),rms=round(float(rms),2),stereo=stereo.round(2).tolist(),
        panDb=pan,
        highLowDb=round(float(np.median(ratio)),2),minRms=round(min(float(np.sqrt((a*a).mean())) for a in np.array_split(data,16)),2))

def stats(c):
    rows=json.loads(c.do('traceEnd').split('traceTicks=')[1].splitlines()[0])
    a=np.array(rows,dtype=float)
    assert 35<=len(a)<1000
    ns=a[:,0]
    report=dict(ticks=len(a),meanUs=round(float(ns.mean()/1000),3),
        p95Us=round(float(np.percentile(ns,95)/1000),3),p99Us=round(float(np.percentile(ns,99)/1000),3),
        maxUs=round(float(ns.max()/1000),3),idle=int(np.sum(a[:,1]==0)),maxReads=int(a[:,1].max()),
        sumReads=int(a[:,1].sum()),deferred=int(a[-1,2]-a[0,2]),sources=int(a[-1,3]-a[0,3]),
        fields=int(a[-1,4]-a[0,4]),maxTickGapMs=int(a[:,5].max()))
    assert report['maxReads']<=2048 and np.diff(a[:,3]).max()<=2
    print('Timing',report)
    return report

def run(o):
    root=o.prefix+'paths'
    d=fresh(root)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,d/'eula.txt')
    ops=[profile('VinylTest',2)]
    if o.owner:ops.append(profile(o.owner,4))
    (d/'ops.json').write_text(json.dumps(ops)+'\n')
    local=fresh(root+'ear')
    wave=local/'mix.wav'
    # Only deterministic nonmusical broadband noise is served in this test.
    signal=local/'lossless.flac'
    subprocess.run(['ffmpeg','-loglevel','error','-nostdin','-threads','1','-f','lavfi','-i',
        'anoisesrc=d=165:sample_rate=48000:amplitude=0.047:seed=1519:color=white','-threads','1',str(signal)],check=True)
    ref=local/'reference.raw'
    cp=os.pathsep.join((str(JAR),str(PROBE),(ROOT/'client/build/test-runtime.txt').read_text().strip()))
    subprocess.run(['java','-cp',cp,'dev.limao.cloudvinyl.client.RoomLab','--dry',str(ref)],check=True)
    pulse=local/'pulse.flac'
    subprocess.run(['ffmpeg','-nostdin','-loglevel','error','-f','s16le','-ar','48000','-ac','1',
        '-i','pipe:0','-threads','1',str(pulse)],input=ref.read_bytes()*55,check=True)
    ref.unlink()
    out=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),instance=root,
        fixture='48 kHz local white noise, vanilla OpenAL Soft stereo, 32 ms spectral windows',
        timings={},readings={},levels={},clips={},checks=[])
    def ok(t):
        print('PASS',t,flush=True);out['checks'].append(t)
    flags=['--fixture','--stage','duo']
    with Instance(root,'server',*flags,port=o.port).ready() as s, \
            Instance(root+'ear','client',*flags,'--menu','20.0.5','--capture-noise','--connect',port=o.port).ready(True) as c:
        c.do('focus','clear','mouse 5 5')
        s.console('gamerule random_tick_speed 0')
        s.console('time set noon');s.console('weather clear')
        s.console('tp VinylTest 0.5 -60 -4.5 0 0')
        s.console('fill -8 -60 -9 8 -54 7 minecraft:oak_planks outline')
        s.console('fill -7 -60 -8 7 -60 6 air')
        wall='fill -7 -60 0 7 -55 0 minecraft:stone'
        s.console(wall)
        s.do('acousticDoor true','bank 3:31:c')
        c.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=15)
        def voice(v):return v['voices']['0']
        def settled(name,route,extra=lambda r:True):
            def good(v):
                row=voice(v)
                return row.get('route')==route and row.get('dsp') and not v['building'] and extra(row)
            v=until(c,good,timeout=8)
            out['readings'][name]=v
            return voice(v)
        def listen(name,wait=.84):
            time.sleep(wait)
            start=wave.stat().st_size
            time.sleep(1.36)
            item=out['levels'][name]=sample(wave,start)
            print('Output',name,item,flush=True)
            if name=='blockedCorner':
                # Over four metres of contiguous stone across this diagonal.
                # Check that the cursor keeps decoding above the dither floor,
                # without requiring sealed and open rooms to be equally loud.
                before=voice(out['readings'][name])
                after=voice(details(c))
                item['decodedBytes']=after['bytes']-before['bytes']
                assert before['wallMetres']>4 and before['returnGain']==0 and before['room']['wet']==0
                assert before['cursor']==after['cursor'] and item['decodedBytes']>96000
                assert 1<item['minRms']<=item['rms']<out['levels']['corner']['rms']*.05
            else:
                assert item['minRms']>12
            return item
        time.sleep(1.12)
        first=settled('open','DIRECT')
        assert out['readings']['open']['pathTracing'] and first['loss']==0
        base=http(c)
        assert base['/signal/900031/lossless.flac']==1
        direct=listen('open')
        # Times include delivery of the server command and draining queued PCM.
        start=wave.stat().st_size
        s.do('acousticDoor false')
        closed=settled('closed','TRANSMITTED')
        shut=listen('closed')
        samples=band(pcm(wave,start))
        assert .25<closed['loss']<.55 and shut['highLowDb']<direct['highLowDb']-1.45
        halfway=(shut['highLowDb']+direct['highLowDb'])/2
        hits=np.flatnonzero((samples[:-2]<halfway)&(samples[1:-1]<halfway)&(samples[2:]<halfway))
        assert len(hits)>0
        out['doorMs']=int((hits[0]+.5)*32)
        print('First sustained door response (ms)',out['doorMs'])
        s.do('acousticDoor true')
        reopened=settled('reopened','DIRECT')
        clear=listen('reopened')
        assert abs(clear['highLowDb']-direct['highLowDb'])<1.2
        s.console(wall)
        stone=settled('solid','TRANSMITTED',lambda r:r['loss']>.65)
        sealed=listen('solid')
        assert sealed['highLowDb']<shut['highLowDb']-3
        ok('open, closed and reopened hinged door, solid wall, ordered treble attenuation and restoration')
        def aperture(x):
            s.console(wall)
            s.console(f'fill {x} -60 0 {x} -59 0 air')
        def bend(label,sign):
            path=settled(label,'EDGE',lambda r:(r['x']-.5)*sign>1.8)
            level=listen(label)
            after=voice(details(c))
            assert abs(after['radius']-after['physical'])<.001
            assert (after['located'][0]-.5)*sign>1.0,after
            assert 0<path['extraMs']<20 and path['steer']>.44
            return level
        aperture(3)
        right=bend('east',1)
        aperture(-3)
        left=bend('west',-1)
        assert left['panDb']*right['panDb']<0 and abs(left['panDb']-right['panDb'])>3
        ok('opposite openings pan to opposite ears, physical radius retained')
        c.do('menu','wait .35','tap pathTracing','mouse 2 2')
        simple=settled('light',None)
        assert not out['readings']['light']['pathTracing'] and simple['room']['wet']>0
        c.shot('path-light')
        c.do('tap done','traceBegin','wait 2.5')
        light=out['timings']['light']=stats(c)
        assert light['sources']==0 and light['fields']==0
        assert not json.loads((local/'config/cloudvinyl/client.json').read_text())['pathTracing']
        unbent=listen('light')
        assert abs(unbent['panDb'])<.5
        c.do('menu','wait .35','tap pathTracing','mouse 5 5','wait .45')
        c.shot('path-enabled')
        c.do('tap done')
        assert json.loads((local/'config/cloudvinyl/client.json').read_text())['pathTracing']
        settled('restored','EDGE')
        assert http(c)==base
        ok('user switch persists, lightweight mode retains reverb with no paths, no seek or extra requests')
        # The player is in the long arm of an L. The opening is beyond the
        # direct-path obstacle. An additional solid divider blocks both legs.
        s.console('fill -7 -60 0 7 -55 0 air')
        s.console('fill -3 -60 -8 7 -55 0 stone')
        s.console('tp VinylTest -4.5 -60 -4.5 0 0')
        time.sleep(.65)
        corner=settled('corner','EDGE')
        assert corner['z']>=1 and corner['x']<=-2.9 and corner['extraMs']>3
        listen('corner')
        s.console('fill -7 -60 -1 7 -55 -1 stone')
        settled('blockedCorner','TRANSMITTED')
        listen('blockedCorner')
        assert len({voice(v)['cursor'] for v in out['readings'].values()})==1
        assert http(c)==base
        ok('L corridor bends around the elbow and loses the path when the second segment is blocked')
        s.console('fill -7 -60 -8 7 -55 0 air')
        s.console('tp VinylTest 0.5 -60 -4.5 0 0')
        s.do('bank 0:31:c 1:31:c 2:31:c 4:31:c 5:31:c 6:31:c')
        # The first record is many seconds ahead. A shared media response
        # needs two PCM windows until the old box is restarted near the new six.
        c.check('mix','tracked=7 ready=7 channels=7 feeds=1 windows=2 pool=1 failed=0',timeout=20)
        out['staggered']=details(c)
        assert http(c)==base
        s.do('bank 3:0')
        c.check('mix','tracked=6 ready=6 channels=6 feeds=1 windows=1 pool=1 failed=0')
        s.do('bank 3:31:c')
        c.check('mix','tracked=7 ready=7 channels=7 feeds=1 windows=1 pool=1 failed=0',timeout=20)
        ok('staggered offsets share HTTP with two PCM windows, aligned cursors merge into one')
        def seven():
            return until(c,lambda v:len(v['voices'])==7 and all(r.get('route') and r.get('dsp') for r in v['voices'].values()))
        time.sleep(1)
        fleet=seven()
        assert len({r['window'] for r in fleet['voices'].values()})==1
        assert http(c)==base
        c.do('traceBegin','wait 5.4')
        still=out['timings']['stationary']=stats(c)
        assert still['idle']>still['ticks']*.4
        c.do('traceBegin')
        for i in range(30):
            s.console(f'tp VinylTest {3.5*math.sin(i*.55)+.5:.3f} -60 -4.5 0 0')
        moving=out['timings']['moving']=stats(c)
        assert moving['sources']>still['sources'] and moving['maxReads']<=2048
        assert moving['p95Us']<600 and still['p95Us']<500
        unchanged=seven()
        assert http(c)==base
        assert all(unchanged['voices'][x]['cursor']==r['cursor'] for x,r in fleet['voices'].items())
        ok('seven collector cursors use one response and one decoder, sampling stays bounded while moving')
        c.do('traceBegin')
        for i in range(24):s.do('acousticDoor '+str(i%2==0).lower())
        out['timings']['doors']=stats(c)
        assert http(c)==base
        out['http']=base
        s.do('bank 0:0 1:0 2:0 3:0 4:0 5:0 6:0')
        c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0')
        c.do('traceBegin','wait 2.5')
        quiet=out['timings']['idle']=stats(c)
        assert quiet['sumReads']==0 and quiet['sources']==0 and quiet['fields']==0
        assert 'CV_TEST HTTP' not in s.read()
        ok('rapid door changes did not restart audio, no path sampling after ejection')
        # Capture synthetic taps *after* the real vanilla stereo mixer.
        # Every trigger is identical, never rescale left/right or normalize.
        clips=fresh(root+'taps')
        s.console('tp VinylTest 0.5 -60 -4.5 0 0')
        s.console(wall)
        s.do('acousticDoor true','bank 3:33:c')
        c.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=15)
        def capture(label,route,condition=lambda r:True):
            time.sleep(.90)
            voice_state=settled('tap'+label,route,condition)
            time.sleep(.76)
            begin=wave.stat().st_size
            trigger=16 if label=='blockedCorner' else 900
            deadline=time.monotonic()+7.4
            while True:
                time.sleep(.30)
                audio=pcm(wave,begin)
                hits=np.flatnonzero(np.max(np.abs(audio),axis=1)>trigger)
                edges=hits[np.r_[True,np.diff(hits)>RATE]] if len(hits) else []
                good=[i for i in edges if i>=RATE//8 and i+3*RATE-RATE//8<=len(audio)]
                if len(good):break
                if time.monotonic()>deadline:raise AssertionError((label,len(audio),edges,np.max(np.abs(audio))))
            i=good[0]-RATE//8
            audio=audio[i:i+3*RATE]
            peak=int(np.max(np.abs(audio)))
            assert trigger<peak<32767
            if label=='blockedCorner':
                assert peak<out['clips']['corner']['peak']*.1
                assert np.max(np.abs(audio[:RATE//10]))<5 and np.max(np.abs(audio[-RATE//5:]))<5
            target=clips/(label+'.wav')
            with audio_wave.open(str(target),'wb') as wav:
                wav.setparams((2,2,RATE,len(audio),'NONE','not compressed'))
                wav.writeframes(audio.astype('<i2').tobytes())
            out['clips'][label]=dict(sha256=digest(target),route=route,peak=peak,
                stereo=np.sqrt(np.mean(audio**2,axis=0)).round(4).tolist(),extraMs=voice_state['extraMs'])
            print('Tap',label,out['clips'][label],flush=True)
        capture('open','DIRECT')
        s.do('acousticDoor false');capture('closed','TRANSMITTED')
        s.console(wall);capture('solid','TRANSMITTED',lambda r:r['loss']>.65)
        aperture(3);capture('east','EDGE',lambda r:r['x']>2)
        aperture(-3);capture('west','EDGE',lambda r:r['x']<-1)
        s.console('fill -7 -60 0 7 -55 0 air')
        s.console('fill -3 -60 -8 7 -55 0 stone')
        s.console('tp VinylTest -4.5 -60 -4.5 0 0')
        capture('corner','EDGE')
        s.console('fill -7 -60 -1 7 -55 -1 stone');capture('blockedCorner','TRANSMITTED')
        assert http(c)['/signal/900033/pulse.flac']==1
        assert len({voice(v)['cursor'] for k,v in out['readings'].items() if k.startswith('tap')})==1
        ok('seven actual stereo mixer taps using the same dry signal, single cursor and response')
    out['result']='pass'
    (WORK/(root+'.json')).write_text(json.dumps(out,indent=2,ensure_ascii=False)+'\n')
    wave.unlink();signal.unlink();pulse.unlink()

if __name__=='__main__':run(options())
