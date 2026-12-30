"""Check real edition selection and the spatialized reverb path without real recordings."""
import json, re, shutil, subprocess, time
from pathlib import Path
from collections import Counter
import numpy as np
from multiplayer import options,profile
from qa import SERVER_JAR, JAR,WORK,Instance,digest,fresh

def signals(d):
    tmp=d/'diagnostic'
    tmp.mkdir()
    ffmpeg=['ffmpeg','-nostdin','-loglevel','error','-threads','1']
    source=['-f','lavfi','-i','anoisesrc=duration=166:sample_rate=44100:amplitude=0.022:seed=664:color=pink','-ac','2','-threads','1']
    for name,encode in [
        ('low.m4a',['-c:a','aac','-b:a','64k','-movflags','+faststart']),
        ('high.mp3',['-c:a','libmp3lame','-b:a','320k']),
        ('middle.mp3',['-c:a','libmp3lame','-b:a','128k']),
        ('lossless.flac',['-ar','48000','-sample_fmt','s32'])]:
        subprocess.run(ffmpeg+source+encode+[str(tmp/name)],check=True)
    # An isolated broadband test impulse every second. Only used for
    # measuring reflection energy in the output from OpenAL Soft.
    block=bytearray(96000)
    block[0:2]=(28000).to_bytes(2,'little')
    subprocess.run(ffmpeg+['-f','s16le','-ar','48000','-ac','1','-i','pipe:0','-threads','1',str(tmp/'pulse.flac')],
                   input=bytes(block)*166,check=True)
    (tmp/'broken.m4a').write_bytes(bytes(32))
    return tmp

def http(c):
    return dict(Counter(re.findall(r'CV_TEST HTTP (\S+) \d+ id=',c.read())))

def details(c):
    return json.loads(c.do('details').split('details=',1)[1].splitlines()[0])

def until(c,predicate,timeout=9):
    end=time.monotonic()+timeout
    while True:
        sample=details(c)
        if predicate(sample):return sample
        if time.monotonic()>end:raise AssertionError(sample)
        time.sleep(.22)

def capture(c):
    # The OpenAL queue contains up to one previous second. Sample after
    # it has drained, including >2 complete impulse responses per window.
    path=c.d/'mix.wav'
    time.sleep(1.65)
    start=path.stat().st_size
    time.sleep(3.25)
    with path.open('rb') as f:
        head=f.read(128)
        offset=head.index(b'data')+8
        f.seek(start-((start-offset)%4))
        raw=f.read()
    pcm=np.frombuffer(raw[:len(raw)//4*4],dtype='<i2').astype(float).reshape(-1,2)
    peak=np.max(np.abs(pcm),axis=1)
    hits=np.flatnonzero(peak>1500)
    onset=hits[np.r_[True,np.diff(hits)>20000]] if hits.size else []
    rows=[]
    for x in onset:
        if x+27840>=len(pcm):continue
        after=pcm[x+42:x+10560]
        rows.append([int(peak[x:x+200].max()),int(abs(after).max()),float(np.sum(after**2)),
                     float(np.sum(pcm[x+11520:x+27840]**2)),
                     float(np.sum(pcm[x+1920:x+10560]**2))])
    assert len(rows)>=2,(len(pcm),peak.max(),rows)
    return dict(peak=int(np.median([r[0] for r in rows])),tailPeak=int(np.median([r[1] for r in rows])),
                tailEnergy=round(float(np.median([r[2] for r in rows])),3),pulses=len(rows),
                lateEnergy=round(float(np.median([r[3] for r in rows])),3),
                after40ms=round(float(np.median([r[4] for r in rows])),3))

def run(o):
    name=o.prefix+'quality'
    d=fresh(name)
    shutil.copyfile(o.eula_file,d/'eula.txt')
    assert 'eula=true' in (d/'eula.txt').read_text().splitlines()
    ops=[profile('VinylTest',2)]
    if o.owner:ops.append(profile(o.owner,4))
    (d/'ops.json').write_text(json.dumps(ops)+'\n')
    report=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),instance=name,checks=[],samples={},output={},requests={})
    def ok(label):
        report['checks'].append(label)
        print('PASS',label,flush=True)
    src=signals(d)
    args=['--fixture','--stage','duo']
    def client(tag,user,*more):
        dst=fresh(name+tag)
        if tag=='b':
            prefs=dst/'config/cloudvinyl/client.json'
            prefs.parent.mkdir(parents=True)
            prefs.write_text(json.dumps(dict(nativeAcceleration=False))+'\n')
        for f in src.iterdir(): (dst/f.name).hardlink_to(f)
        return Instance(name+tag,'client',*args,'--user',user,'--connect','--height','960',*more,port=o.port)
    with Instance(name,'server',*args,port=o.port).ready() as s, \
            client('a','VinylTest','--capture-noise','--menu','20.0.5') as a, \
            client('b','GuestTest','--loader','0.19.3','--api','0.154.0') as b:
        for c in (a,b):
            c.ready(True)
            c.do('focus','wait 0.4','clear','mouse 10 10')
        # Keep A/B geometry fixed while comparing Java and native PCM.
        s.console('gamerule random_tick_speed 0')
        s.console('time set noon')
        s.console('weather clear')
        s.console('tp VinylTest 0.5 -60 -1.5 0 12')
        s.console('tp GuestTest 0.5 -60 -1.5 0 12')
        def reset():
            s.do('bank '+' '.join(f'{x}:0' for x in range(7)))
            for c in (a,b):c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0')
        def voices(label,spec,feeds,windows=None):
            s.do('bank '+' '.join(f'{i+1}:{value}' for i,value in enumerate(spec)))
            n=len(spec)
            for c in (a,b):
                c.check('mix',fr'tracked={n} ready={n} channels={n} feeds={feeds} windows={windows or feeds} .*failed=0',timeout=15)
                v=details(c)
                report['samples'][label+c.name[-1]]=v
                report['requests'][label+c.name[-1]]=http(c)
                assert all(row['bytes']>0 for row in v['voices'].values())
            return report['samples'][label+'a']['voices']
        def calls(c,song,grants,files):
            label='9000'+str(song)
            log=c.read()
            tiers=sorted(int(x) for x in re.findall('CV_TEST tier id='+label+' requested=(\\d+)',log))
            paths=sorted(re.findall('CV_TEST HTTP /signal/'+label+'/(\\S+)',log))
            assert tiers==sorted(grants) and paths==sorted(files),(c.name,label,tiers,paths)
        def pair(label,k,streams):
            return voices(label,[str(k)+':s',str(k)+':c']*2,streams)
        first=pair('editions',26,2)
        for c in (a,b):
            view=report['samples']['editions'+c.name[-1]]['voices']
            for x,row in view.items():
                assert row['collector']==(int(x)%2!=0)
                assert (row['codec'],row['bitrate'])==(('MP3',320000) if row['collector'] else ('M4A',64000))
                if not row['collector']:assert row['room']['wet']==0 and not row['dsp']
                else:assert row['room']['space']=='FIELD' and row['room']['wet']>0
            assert len({row['cursor'] for row in view.values()})==4
            calls(c,26,[64000,320000],['low.m4a','high.mp3'])
        ok('two editions, two renditions, four independent playheads and only two HTTP streams per client')
        reset()
        both=pair('sameFile',27,1)
        assert len({row['session'] for row in both.values()})==1
        for c in (a,b):calls(c,27,[64000,320000],['middle.mp3'])
        ok('two tier grants resolve to one actual file, one decoder and one HTTP stream per client')
        reset()
        middle=pair('fallback',28,1)
        assert all(row['bitrate']==128000 for row in middle.values())
        for c in (a,b):calls(c,28,[64000,128000,320000],['middle.mp3'])
        reset()
        broken=pair('badHeader',29,2)
        for row in broken.values():
            assert row['bitrate']==(320000 if row['collector'] else 128000)
        for c in (a,b):calls(c,29,[64000,128000,320000],['broken.m4a','middle.mp3','high.mp3'])
        ok('unsupported grants skipped before media, invalid AAC header retried once without disrupting high-quality playback')
        reset()
        s.do('bank 1:30:s 2:30:c 3:30:s 4:30:c')
        for c in (a,b):
            c.check('mix','tracked=4 ready=0 channels=0 feeds=0 windows=0 .*failed=4')
            c.check('notice','没有兼容的音频格式')
            calls(c,30,[64000,128000,320000],[])
        reset()
        lossless=voices('lossless',['31:c','31:c','31:s'],2)
        assert all(r['codec']==('FLAC' if r['collector'] else 'M4A') for r in lossless.values())
        for c in (a,b):calls(c,31,[64000,999000],['low.m4a','lossless.flac'])
        a.do('focus','clear','command cloudvinyl')
        a.check('screen','ShopScreen')
        a.do('field 0 900032','tap search')
        a.check('songs','selection=900032')
        a.do('tap playSelected')
        a.check('preview','正在试听')
        prev=until(a,lambda v:v.get('preview','').startswith('M4A'))
        assert prev['previewWet']==0
        calls(a,32,[128000,64000],['low.m4a'])
        a.do('close')
        reset()
        ok('complete incompatibility is visible with zero media fetches, 24-bit FLAC plays, preview skips an incompatible ALAC grant')
        def structure(block,w=5,d=6,h=5,thick=1):
            # Separate vertical faces and lid. An outline at y=-60 would
            # replace the instrument itself and invalidate the continuity test.
            top=-60+h
            for x in (-w,w):s.console(f'fill {x} -60 {-d} {x} {top} {d} minecraft:{block}')
            for z in (-d,d):s.console(f'fill {-w} -60 {z} {w} {top} {z} minecraft:{block}')
            s.console(f'fill {-w} {top} {-d} {w} {top+thick-1} {d} minecraft:{block}')
            time.sleep(1.35)
        def room(label,c=a,condition=lambda v:True):
            data=until(c,lambda v:'room' in v['voices'].get('0',{}) and condition(v))
            report['samples'][label]=data
            return data
        def tone(v):return v['voices']['0']
        def wet(v):return tone(v)['room']['wet']
        def scene(label,expected,c=a,*,source=None):
            # The new walls arrive in batches. Listener and emitter surveys
            # have independent cadences. Only compare stable, processed scenes.
            def matches(v):
                voice=tone(v)
                return (voice['room']['space']==expected and voice.get('processedSpace')==expected
                        and voice['dsp'] and (source is None or voice['materialRoom']['space']==source))
            room(label,c,lambda v: not v['building'] and matches(v))
            time.sleep(.16)
            return room(label,c,matches)
        def wave(label):
            value=report['output'][label]=capture(a)
            print(label,value,flush=True)
            return value
        s.do('bank 3:33:c')
        for c in (a,b):
            c.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 .*failed=0',timeout=12)
            calls(c,33,[999000],['pulse.flac'])
        dry=scene('outside','FIELD')
        other=scene('outsideJava','FIELD',b)
        simd=tone(dry)['backend']
        assert simd in ('AVX2','SSE2','NEON') and dry['nativeAcceleration'],dry
        assert tone(other)['backend']=='Java' and not other['nativeAcceleration'],other
        assert '环境混响自检通过' not in b.read() and '原生混响不可用' not in b.read()
        base=[http(c) for c in (a,b)]
        quiet=wave('outside')
        assert quiet['tailPeak']>4 and quiet['after40ms']==0
        s.console('fill -10 -55 -10 10 -55 10 minecraft:oak_leaves[persistent=true]')
        scene('forest','FOREST')
        leaves=wave('forest')
        assert leaves['after40ms']>0
        s.console('fill -10 -55 -10 10 -55 10 air')
        s.console('fill -18 -60 10 18 -50 10 stone')
        scene('cliff','CLIFF')
        cliff=wave('cliff')
        assert cliff['after40ms']>leaves['after40ms']
        s.console('fill -18 -60 10 18 -50 10 air')
        ok('open ground has an early bounce, foliage scatters short reflections and a rock face gives a separate return')
        structure('oak_planks',12,22,14)
        hall=scene('hall','HALL',source='HALL')
        deep=wave('hall')
        assert deep['lateEnergy']>1000 and 1.8<tone(hall)['room']['decaySec']<2.3
        s.console('tp GuestTest 11.5 -60 21.5 0 0')
        # A teleport updates the ear before the ray budget necessarily permits
        # a new path. Compare the source's actual listener with the target too.
        def at_corner(v):
            voice=tone(v)
            return (not v['building'] and v['ear']['nearest']<1
                    and voice['room']['space']==voice.get('processedSpace')=='HALL'
                    and voice['listener'][::2]==[11.5,21.5])
        corner=room('hallCorner',b,at_corner)
        assert tone(corner)['room']['pattern']['a']<tone(hall)['room']['pattern']['a']
        s.console('tp GuestTest 0.5 -60 -1.5 0 12')
        a.do('menu','mouse 6 6','wait 0.45')
        a.shot('reverb-hall')
        a.do('tap nativeAcceleration','mouse 6 6','wait 0.6')
        switched=room('hallJava',a,lambda v:not v['nativeAcceleration'] and tone(v)['backend']=='Java')
        a.shot('reverb-java')
        a.do('tap done')
        assert not json.loads((a.d/'config/cloudvinyl/client.json').read_text())['nativeAcceleration']
        javaWave=wave('hallJava')
        assert abs(javaWave['lateEnergy']/deep['lateEnergy']-1)<.01,(deep,javaWave)
        a.do('menu','wait 0.4','tap nativeAcceleration','mouse 5 5','wait 0.6')
        restored=room('hallNative',a,lambda v:v['nativeAcceleration'] and tone(v)['backend']==simd)
        a.do('tap done')
        assert json.loads((a.d/'config/cloudvinyl/client.json').read_text())['nativeAcceleration']
        for k in ('session','cursor','window'):
            assert tone(switched)[k]==tone(hall)[k]==tone(restored)[k]
        assert tone(hall)['bytes']<tone(switched)['bytes']<tone(restored)['bytes']
        assert tone(details(b))['backend']=='Java' and [http(c) for c in (a,b)]==base
        ok('SIMD and Java clients coexist, live switches preserve cursor, decoder, network and measured hall response')
        a.do('menu','wait 0.4','scrub reverbStrength 1','mouse 6 6','wait 0.4')
        loud=room('hallFull',a,lambda v:v['strength']==1 and tone(v)['room']['space']=='HALL')
        a.shot('reverb-full')
        a.do('tap done')
        maximum=wave('hallFull')
        assert abs(maximum['peak']/deep['peak']-1)<.01 and 2.20<maximum['lateEnergy']/deep['lateEnergy']<2.55
        assert maximum['lateEnergy']>1_500_000 and deep['lateEnergy']>700_000
        assert tone(loud)['cursor']==tone(hall)['cursor']
        a.do('menu','wait 0.45','tap reset','wait 0.35','tap reset','wait 0.4','tap done')
        room('hallReset',a,lambda v:v['strength']==.65 and wet(v)==wet(hall)
             and tone(v)['materialRoom']['space']==tone(v)['processedSpace']=='HALL')
        # Same listener under a skylight, then a low beam under that opening.
        # A single vertical sample would lose the entire hall in both cases.
        s.console('fill -1 -46 -3 1 -46 -1 air')
        time.sleep(1.2)
        gap=scene('skylight','HALL')
        s.console('setblock 0 -55 -2 oak_planks')
        time.sleep(1.2)
        beam=scene('beam','HALL')
        assert gap['ear']['height']==beam['ear']['height']==hall['ear']['height']
        s.console('setblock 0 -55 -2 air')
        structure('glass',12,22,14)
        s.console('fill -1 -60 22 1 -57 22 air')
        time.sleep(1.1)
        glass=room('glassDoor',a,lambda v:v['ear']['reflectivity']>.85 and tone(v)['room']['space']=='HALL')
        assert .6<glass['ear']['walls']<1 and wet(glass)>0
        assert all(tone(v)['cursor']==tone(hall)['cursor'] for v in (gap,beam,glass))
        assert [http(c) for c in (a,b)]==base
        ok('100% hall increases the diffuse field with identical attack, skylight, low beam and glass with doorway remain a hall')
        structure('stone',12,22,14,5)
        scene('cave','CAVE')
        cave=wave('cave')
        assert cave['lateEnergy']>deep['lateEnergy']
        structure('stone',3,22,4,5)
        scene('tunnel','TUNNEL')
        tube=wave('tunnel')
        assert tube['lateEnergy']<cave['lateEnergy'] and tube['after40ms']>0
        ok('same-size wood hall and thick natural stone cave sound different, narrow passage has a shorter late decay')
        structure('air',3,22,4,5)
        structure('air',12,22,14,5)
        structure('stone')
        full=scene('stone','ROOM')
        strong=wave('stone')
        assert strong['tailPeak']>50 and abs(strong['peak']/quiet['peak']-1)<.03
        assert strong['lateEnergy']<deep['lateEnergy'] and wet(full)>.13
        structure('oak_planks')
        wood=room('wood',condition=lambda v:.06<wet(v)<wet(full))
        timber=wave('wood')
        structure('white_wool')
        wool=room('wool',condition=lambda v:0<wet(v)<wet(wood))
        soft=wave('wool')
        assert 0<soft['tailEnergy']<timber['tailEnergy']<strong['tailEnergy']
        assert soft['tailEnergy']<strong['tailEnergy']*.45
        ok('unchanged direct impulse and measured reflection energy ordered stone > wood > wool')
        structure('stone')
        s.console('tp GuestTest 0.5 -60 -12.5 0 12')
        away=room('away',b,lambda v:wet(v)==0 and tone(v)['room']['space']=='FIELD'
                  and tone(v).get('route')=='TRANSMITTED' and tone(v)['wallMetres']>=1
                  and tone(v)['directGain']<.45 and tone(v)['dsp'])
        assert wet(details(a))==wet(full)
        s.console('tp GuestTest 0.5 -60 0.5 0 12')
        close=room('close',b,lambda v:wet(away)<wet(v)<wet(full))
        s.console('fill 0 -60 0 0 -58 0 water')
        submerged=scene('underwater','WATER',b)
        assert submerged['submerged'] and tone(submerged)['room']['immersion']>.8
        assert not details(a)['submerged']
        # A single column would push the listener onto dry ground before playback.
        s.console('fill -4 -60 -5 4 -57 5 water replace air')
        s.console('fill -4 -60 -5 4 -57 5 water replace water')
        s.console('tp VinylTest 0.5 -60 -1.5 0 12')
        scene('dive','WATER')
        underwater=wave('underwater')
        assert details(a)['submerged']
        assert 50<underwater['peak']<quiet['peak']*.35
        s.console('fill -4 -60 -5 4 -56 5 air replace water')
        for c,user in ((b,'GuestTest'),(a,'VinylTest')):
            s.console('tp '+user+' 0.5 -60 -1.5 0 12')
            room('returned'+c.name[-1],c,lambda v:not v['submerged'] and abs(wet(v)-wet(full))<.001)
        ok('independent listener movement, immersion and resurfacing with measured high frequency attenuation')
        a.do('menu','mouse 6 6','wait 0.4')
        a.shot('reverb-settings')
        a.do('scrub reverbStrength 0.32')
        half=room('reduced',a,lambda v:.30<=v['strength']<=.33 and 0<wet(v)<wet(full)*.55)
        adjusted=wave('reduced')
        assert .14<adjusted['tailEnergy']/strong['tailEnergy']<.34
        a.do('tap collectorReverb','wait 0.4')
        off=room('personalOff',a,lambda v:not v['enabled'] and wet(v)==0 and not tone(v)['dsp'])
        a.shot('reverb-disabled')
        assert wave('personalOff')['tailPeak']<3
        after=details(a)
        assert after['earSample']==off['earSample'] and tone(off)['sourceSample']==tone(after)['sourceSample']
        assert wet(details(b))>.13
        a.do('tap done')
        prefs=json.loads((a.d/'config/cloudvinyl/client.json').read_text())
        assert not prefs['collectorReverb'] and prefs['reverbStrength']==half['strength']
        a.do('menu','wait 0.4','tap collectorReverb','scale 4','wait 0.5')
        a.shot('reverb-compact')
        a.do('scale 2','wait 0.5','tap reset','wait 0.4','tap reset','wait 0.5','tap done')
        room('reset',a,lambda v:v['strength']==.65 and v['enabled'] and wet(v)==wet(full))
        ok('local strength controls real reflection energy, switch stops sampling and processing, preference persists and reset restores defaults')
        b.do('request collectorReverb 0')
        b.check('notice','需要 OP 等级 2')
        a.do('command cloudvinyl')
        a.check('screen','ShopScreen')
        a.do('tap policy','mouse 7 7')
        a.check('screen','PolicyScreen')
        a.shot('reverb-policy')
        a.do('tap collectorReverb')
        a.check('notice','配置已保存')
        for c in (a,b):room('serverOff'+c.name[-1],c,lambda v:not v['server'] and v['enabled'] and wet(v)==0 and not tone(v)['dsp'])
        assert not json.loads((d/'config/cloudvinyl/server.json').read_text())['collectorReverb']
        b.do('menu','mouse 7 7','wait .4')
        b.shot('reverb-server-off')
        b.do('tap done')
        a.do('tap collectorReverb')
        a.check('notice','配置已保存')
        a.do('close','close')
        for c in (a,b):
            v=room('serverOn'+c.name[-1],c,lambda v:v['server'] and wet(v)>.13 and tone(v)['dsp'])
            assert tone(v)['cursor']==tone(report['samples']['serverOff'+c.name[-1]])['cursor']
        assert [http(c) for c in (a,b)]==base
        assert all(tone(report['samples'][key])['cursor']==tone(dry)['cursor'] for key in
                   ('stone','wood','wool','personalOff','reduced','reset','serverOffa','serverOna'))
        ok('OP policy, permission denial and synchronization, all environment and option changes reuse the exact same audio and grants')
        reset()
        s.do('bank 0:27:c 1:27:c 2:27:s 3:27:c 4:27:c 5:27:s 6:27:c')
        for c in (a,b):
            c.check('mix','tracked=7 ready=7 channels=7 feeds=1 windows=1 .*failed=0',timeout=15)
            sample=room('mixedSeven'+c.name[-1],c,lambda v:len(v['voices'])==7 and
                 all(r.get('dsp')==r['collector'] for r in v['voices'].values()))
            assert all((r['room']['wet']>0)==r['collector'] for r in sample['voices'].values())
            assert len({r['window'] for r in sample['voices'].values()})==1
            assert all(r['backend']==((simd if c is a else 'Java') if r['collector'] else '')
                       for r in sample['voices'].values())
            assert http(c)['/signal/900027/middle.mp3']==2
        ok('five collector and two standard discs share one decoded window, only five processing networks')
        reset()
        assert 'CV_TEST HTTP' not in s.read()
        assert all('CV_FAIL' not in c.read() for c in (a,b))
    report['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
    (a.d/'mix.wav').unlink()
    for file in src.iterdir():
        for c in (a,b):(c.d/file.name).unlink()
        file.unlink()
    src.rmdir()

if __name__=='__main__':run(options())
