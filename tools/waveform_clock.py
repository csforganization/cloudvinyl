"""Independent 10 TPS, two-pulse test. Locate mono source samples in the captured stereo waveform."""
from pathlib import Path
import argparse, hashlib, json, re, shutil, subprocess, time

import numpy as np

from artifacts import PROBE
from multiplayer import extra_operators, profile
from path_tracing import RATE, pcm
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from renditions import details, http


def correlation(a,b):
    energy=(a@a)*(b@b)
    return round(float(abs(a@b)/np.sqrt(energy)),5) if energy>0 else 0


def check(dry,wet):
    # White noise from a fixed seed is an unambiguous sample-position marker.
    # Independently find each complete 200-ms chunk in the original lossless
    # reference. No clocks, server packets, effect delays or AL offsets here.
    window=RATE//5
    width=1<<(len(dry)+window-1).bit_length()
    spectrum=np.fft.rfft(dry,width)
    offsets=[]
    scores=[]
    for start in range(0,len(wet)-window+1,window):
        segment=wet[start:start+window]
        segment=segment-segment.mean()
        curve=np.fft.irfft(spectrum*np.fft.rfft(segment,width).conj(),width)
        loc=int(np.argmax(abs(curve[:len(dry)-window+1])))
        offsets.append(loc-start)
        scores.append(correlation(segment,dry[loc:loc+window]))
    assert offsets, 'no complete output window'
    # Low-pass filtering broadens the peak. A different sample on that peak
    # can win in neighbouring windows. Check *every* window a second time
    # with one fixed offset, so small errors cannot add up across the file.
    fixed=int(np.median(offsets))
    fixedScores=[]
    for i in range(len(offsets)):
        pos=i*window
        start=pos+fixed
        segment=wet[pos:pos+window]
        fixedScores.append(correlation(segment-segment.mean(),dry[start:start+window])
                           if 0<=start<=len(dry)-window else 0)
    changes=[dict(atMs=i*200,deltaFrames=y-x,deltaMs=round((y-x)*1000/RATE,3))
             for i,(x,y) in enumerate(zip(offsets,offsets[1:]),1) if abs(y-x)>=RATE//1000]
    return dict(framesPerWindow=window,windows=len(offsets),durationMs=len(offsets)*200,
                spreadFrames=max(offsets)-min(offsets),fixedOffsetFrames=fixed,minFixedCorrelation=min(fixedScores),
                minCorrelation=min(scores),sourceOffsetsFrames=offsets,scores=scores,changes=changes)


def run(opt):
    name=opt.prefix+'continuity'
    d=fresh(name)
    ear=fresh(name+'ear')
    assert 'eula=true' in Path(opt.eula_file).read_text().splitlines()
    shutil.copyfile(opt.eula_file,d/'eula.txt')
    ops=[profile('VinylTest',2),*extra_operators(opt.owner)]
    (d/'ops.json').write_text(json.dumps(ops)+'\n')
    signal=np.random.default_rng(180072).integers(-22000,22001,size=42*RATE,dtype='<i2')
    subprocess.run(['ffmpeg','-nostdin','-loglevel','error','-f','s16le','-ar',str(RATE),'-ac','1',
                    '-i','pipe:0','-threads','1',ear/'lossless.flac'],input=signal.tobytes(),check=True)
    args=['--fixture','--stage','duo']
    extra=['--directional'] if opt.directional else []
    out=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
        method='Mono 48 kHz seeded white noise in a collector jukebox 32 blocks above the player, '
               'separated by a 21-block wide, 5.5-block thick platform. Two 100-tick pulses at 10 TPS. '
               'FFT cross-correlation searches the full original signal for each 200 ms of stereo OpenAL '
               'output (channel average). Offsets subtract the number of captured frames elapsed. '
               'Changes list jumps of at least 1 ms. Negative jumps indicate replay. Recheck every window '
               'at the same fixed median offset. No mixer cursor is used in these calculations.',
        rateHz=RATE,seed=180072,directional=opt.directional,signalSha256=hashlib.sha256(signal.tobytes()).hexdigest())
    with Instance(name,'server',*args,port=opt.port) as s:
        s.ready()
        assert all(op in json.loads((d/'ops.json').read_text()) for op in ops)
        with Instance(ear.name,'client',*args,*extra,'--capture-noise','--connect',port=opt.port) as c:
            c.ready(True)
            c.do('focus','clear','mouse 3 3')
            s.console('gamerule random_tick_speed 0')
            s.console('gamerule send_command_feedback false')
            s.console('tp VinylTest 0.5 -60 0.5 0 -87')
            s.console('fill -10 -42 -10 10 -38 10 obsidian')
            s.console('fill -10 -43 -10 10 -43 10 quartz_slab[type=top]')
            s.do('array 0:-28:0:31:c:0')
            c.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=18)
            def pulse():
                return int(re.search(r'ticksToPulse=(\d+)',s.do('pulsetick'))[1])
            def info():
                j=json.loads(c.do('pulseinfo').split('pulse=',1)[1].splitlines()[0])
                return j['voices']['0']
            time.sleep(.6+pulse()*.05)
            a=details(c)['voices']['0']
            out['settings']={k:a[k] for k in ('wallMetres','route','physical','extraMs','directGain','backend')}
            assert abs(a['wallMetres']-5.5)<.01 and a['codec']=='FLAC' and a['dsp']
            assert a['route']==('TRANSMITTED' if opt.baseline else 'EDGE')
            c.do('audio')
            flag=str(opt.directional).lower()
            assert 'directional='+flag+' hrtf='+flag in c.read().split('CV_TEST DO audio')[-1]
            requests=http(c)
            s.console('tick rate 10')
            try:
                remaining=pulse()
                assert remaining>60
                first=info()
                wave=ear/'mix.wav'
                start=wave.stat().st_size
                time.sleep(remaining*.1+1.6)
                middle=info()
                time.sleep(10.5)
                last=info()
                audio=pcm(wave,start)
                readings=(first,middle,last)
                out['serverOffsetsMs']=off=[r['offset'] for r in readings]
                out['cursorSwitches']=sum(x['cursor']!=y['cursor'] for x,y in zip(readings,readings[1:]))
                out['stereoCaptureSha256']=hashlib.sha256(audio.astype('<i2').tobytes()).hexdigest()
                assert off[1]-off[0]==off[2]-off[1]==5000,off
                assert http(c)==requests
            finally:
                s.console('tick rate 20')
            s.do('array 0:-28:0')
            c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0')
    out['waveform']=w=check(signal.astype(float),audio.mean(axis=1))
    print('waveform',out['settings'],off,w['durationMs'],w['minCorrelation'],w['minFixedCorrelation'],w['changes'],flush=True)
    assert w['durationMs']>17000 and w['minCorrelation']>.07
    if opt.baseline:
        assert sum(step['deltaMs']<-2500 for step in w['changes'])==2 and out['cursorSwitches']==2
        out['result']='baseline'
    else:
        assert w['spreadFrames']<RATE//1000 and w['minFixedCorrelation']>.07
        assert w['changes']==[] and out['cursorSwitches']==0
        out['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(out,indent=2)+'\n')
    for f in ['lossless.flac','mix.wav']:
        (ear/f).unlink()
    print('PASS',name,flush=True)


if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--prefix',required=True)
    parser.add_argument('--eula-file',required=True)
    parser.add_argument('--port',type=int,default=25862)
    parser.add_argument('--owner')
    parser.add_argument('--directional',action='store_true')
    parser.add_argument('--baseline',action='store_true',help='only for an older client that replays both pulses')
    run(parser.parse_args())
