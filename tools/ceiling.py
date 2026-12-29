"""Ceiling-mounted array. Compare actual AL playheads and stereo output using seeded local noise."""
import json,os,shutil,subprocess,time
from pathlib import Path
import numpy as np
from multiplayer import options,profile
from qa import SERVER_JAR,JAR,WORK,Instance,digest,fresh
from renditions import details,until,http
from path_tracing import RATE,pcm,stats
from alignment import alignment

def heads(c,recovered=False):
    raw=json.loads(c.do('heads').split('heads=')[1].splitlines()[0])
    assert all(v['state']==4114 and v['queued']>v['offset']>=0 and (recovered or not v['silence']) for v in raw.values()),raw
    return raw

def spread(data,keys=None):
    positions=[v['sample']*1000/v['rate'] for x,v in data.items() if keys is None or int(x) in keys]
    return round(max(positions)-min(positions),5)

def run(o,baseline=False):
    root=o.prefix+'ceiling'
    d=fresh(root)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,d/'eula.txt')
    (d/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    local=fresh(root+'ear')
    wave=local/'mix.wav'
    subprocess.run(['ffmpeg','-loglevel','error','-nostdin','-f','lavfi','-i',
        'anoisesrc=d=165:sample_rate=48000:amplitude=0.026:seed=1877:color=white','-threads','1',
        str(local/'lossless.flac')],check=True)
    for name,codec,rate in [('low.m4a','aac','64k'),('high.mp3','libmp3lame','320k')]:
        subprocess.run(['ffmpeg','-loglevel','error','-nostdin','-i',str(local/'lossless.flac'),
            '-ar','44100','-ac','1','-c:a',codec,'-b:a',rate,'-threads','1',
            *(['-movflags','+faststart'] if name.endswith('m4a') else []),str(local/name)],check=True)
    out=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),instance=root,
             fixture='local mono 48 kHz white noise, one 43 by 31 by 14 hall, actual AL mixer and stereo output',
             scenes={},arrays={},checks=[])
    def ok(t):
        print('PASS',t,flush=True);out['checks'].append(t)
    flags=['--fixture','--stage','duo']
    with Instance(root,'server',*flags,port=o.port).ready() as s, \
            Instance(root+'ear','client',*flags,'--menu','20.0.5','--capture-noise','--connect',port=o.port).ready(True) as c:
        c.do('focus','clear','mouse 5 5')
        s.console('gamerule random_tick_speed 0')
        s.console('time set noon');s.console('weather clear')
        s.console('gamemode spectator VinylTest')
        def move(x,y,z):
            s.console(f'tp VinylTest {x+.5} {y} {z+.5} 0 0')
        move(-5,-48,-2)
        s.console('fill -22 -61 -16 22 -46 16 oak_planks outline')
        def array(*spec):
            s.do('array '+' '.join(spec))
        def ready(n):
            c.check('mix',fr'tracked={n} ready={n} channels={n} .*failed=0',timeout=14)
        def scene(label,space='HALL',height=14):
            time.sleep(1.52)
            row=details(c)
            out['scenes'][label]=row
            print('Space',label,row['ear'],flush=True)
            if not baseline:
                a=row['ear']
                assert a['space']==space and (height is None or a['height']==height),a
                assert all(v.get('processedSpace')==space for v in row['voices'].values()),row
            return row
        def measure(label,n,keys=None,stereo=False):
            ready(n)
            time.sleep(.53)
            readings=[heads(c,label=='mixedRecovery') for _ in range(3)]
            assert all(len(h)==n for h in readings)
            item=out['arrays'][label]=dict(readings=readings,spreadMs=max(spread(h,keys) for h in readings))
            if stereo:
                start=wave.stat().st_size
                time.sleep(1.4)
                frames=pcm(wave,start)
                assert len(frames)>RATE
                # For AAC at low bitrates, compare transient timing only
                # within the common encoded passband.
                if label.startswith('mixed'):
                    spectrum=np.fft.rfft(frames,axis=0)
                    spectrum[np.fft.rfftfreq(len(frames),1/RATE)>5500]=0
                    frames=np.fft.irfft(spectrum,n=len(frames),axis=0)
                lag,score=alignment(frames[:,0],frames[:,1])
                item.update(stereoLagMs=round(1000*lag/RATE,4),correlation=score,frames=len(frames))
            print('Array',label,{k:v for k,v in item.items() if k!='readings'},flush=True)
            if not baseline:
                assert item['spreadMs']<1,item
                if stereo:assert abs(item['stereoLagMs'])<=1 and item['correlation']>.60,item
            return readings[-1]
        array('-5:-47:0:31:c:1')
        ready(1)
        scene('face')
        move(0,-60,0)
        scene('ground')
        move(0,-48,0)
        scene('high')
        initial=http(c)
        array('19:-47:0:31:c:1')
        measure('late',2,stereo=True)
        array('-18:-47:-11:31:c:1','-11:-47:11:31:c:1','6:-57:10:31:c:1','10:-60:-4:31:c:1','15:-49:6:31:c:1')
        measure('seven',7)
        c.do('traceBegin','wait 2.65')
        out['cost']=stats(c)
        array('-5:-47:0')
        measure('six',6)
        array('-5:-47:0:31:c:1')
        measure('reinsert',7)
        assert initial==http(c) and initial['/signal/900031/lossless.flac']==1
        out['requests']=initial
        ok('one authorized response throughout a late join, seven emitters, removal and reinsert')
        if not baseline:
            c.do('directional true')
            measure('headphones',7)
            c.do('losevoice 900031','wait .6')
            measure('recovery',7)
            c.do('menu','wait .35','tap pathTracing','tap done','wait .5')
            measure('light',7)
            assert not details(c)['pathTracing']
            c.do('menu','wait .35','tap pathTracing','tap done','wait .5')
            measure('tracing',7)
            assert details(c)['pathTracing']
            c.do('directional false')
            measure('plain',7)
            assert http(c)==initial
            ok('HRTF reloads, one lost native voice and live queue size changes stay aligned without new media')
            array('-18:-47:-11','-11:-47:11','6:-57:10','10:-60:-4','15:-49:6')
            ready(2)
            move(-51,-48,0)
            ready(1)
            move(0,-48,0)
            measure('return',2,stereo=True)
            assert http(c)==initial
            array('4:-47:0:31:c:2')
            time.sleep(.78)
            array('11:-47:0:31:c:2','-10:-47:0:31:c:0')
            separate=measure('other',5,keys={4,11})
            assert spread(separate,{-5,19})<1 and spread(separate,{-5,4})>2000 and spread(separate,{4,-10})>400
            ok('a second group with the same song and an untuned record keep independent clocks')
            array('4:-47:0','11:-47:0','-10:-47:0','-5:-47:0')
            ready(1)
            array('-5:-47:0:31:s:1')
            measure('mixedFlac',2,stereo=True)
            out['mixedRequests']=http(c)
            array('19:-47:0','-5:-47:0')
            ready(0)
            array('-5:-47:0:26:s:3')
            ready(1)
            time.sleep(.8)
            array('19:-47:0:26:c:3')
            measure('mixedMp3',2,stereo=True)
            ok('AAC, MP3 and FLAC alignment verified in stereo across two quality tiers')
            array('19:-47:0','-5:-47:0')
            ready(0)
            array('19:-47:0:34:c:8')
            ready(1)
            array('-5:-47:0:34:s:8')
            ready(2)
            before=heads(c,True)
            time.sleep(4.8)
            after=measure('mixedRecovery',2,stereo=True)
            assert after['19']['silence']>200 and after['-5']['silence']==0,after
            assert all(before[k]['cursor']==after[k]['cursor'] for k in after)
            assert after['-5']['sample']-before['-5']['sample']>44100*5
            out['afterGap']=http(c)
            assert all(out['afterGap']['/signal/900034/'+key]==1 for key in ('low.m4a','high.mp3'))
            ok('during a 3530 ms input stall only the starved voice buffers, then rejoins on the original response')
            array('19:-47:0','-5:-47:0')
            ready(0)
            array('0:-46:0:31:c:4')
            move(0,-49,-2)
            ready(1)
            flush=scene('embedded')
            src=flush['voices']['0']['materialRoom']
            assert src['space']=='HALL' and src['width']==31 and src['height']==14,src
            move(0,-60,0)
            scene('under')
            ok('ceiling flush, suspended front, high and floor listener see the same occupied volume')
            s.console('fill -22 -60 -16 22 -47 16 air')
            for x in [-7,7]:
                for z in [-7,7]:
                    s.console(f'fill {x} -60 {z} {x} -47 {z} oak_planks')
            shade=scene('shade','CLIFF')
            assert shade['ear']['walls']<.35 and shade['ear']['enclosure']<.35
            s.console('fill -22 -46 -16 22 -46 16 air replace oak_planks')
            scene('open','FIELD',None)
            s.console('fill -4 -60 -4 4 -56 4 oak_planks outline')
            s.console('fill -3 -60 -3 3 -60 3 air')
            scene('room','ROOM',4)
            ok('open column canopy, suspended deck without roof and enclosed small room remain distinct')
        assert 'CV_TEST HTTP' not in s.read()
    wave.unlink()
    out['result']='baseline' if baseline else 'pass'
    (WORK/(root+'.json')).write_text(json.dumps(out,indent=2)+'\n')

if __name__=='__main__':run(options(),os.getenv('CV_BASELINE')=='1')
