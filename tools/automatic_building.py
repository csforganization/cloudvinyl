"""Measure automatic presets in a real game below a platform, a shaft and seven ledges."""
import json
import math
import os
import shutil
import subprocess
import time
from unittest.mock import patch

from acoustic_profiles import expected
from artifacts import PROBE
from automatic_presets import CASES, check
from multiplayer import options, profile, extra_operators
from path_tracing import sample, stats
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from renditions import until, http


def run(o):
    name = o.prefix + 'live'
    root = fresh(name)
    shutil.copyfile(o.eula_file, root / 'eula.txt')
    assert 'eula=true' in (root / 'eula.txt').read_text().splitlines()
    ops = [profile('VinylTest', 2), *extra_operators(o.owner)]
    (root / 'ops.json').write_text(json.dumps(ops) + '\n')
    flags = ['--fixture', '--stage', 'duo']
    audio_flags = ['--directional'] if o.directional else []
    indices = (0, 1, 8) if o.directional else range(len(CASES))
    output = 'directional OpenAL with HRTF enabled' if o.directional else 'stereo OpenAL'
    data = dict(sha256=digest(JAR), serverSha256=digest(SERVER_JAR), testSha256=digest(PROBE), cases=[],
                method=f'Fresh 26.2 clients, automatic quality, same mono seeded pink noise, 48 kHz {output}. '
                       'Read field resolution and debug path, then record a settled segment for each scene. '
                       'Per-launch dB relative to the same unobstructed distance. A 21-block square platform, '
                       '5.5 blocks thick, a 1x1 shaft, a sealed enclosure and 7 stepped ledges. Listener feet '
                       '32 blocks below the jukebox block. Mobile launcher marker simulated on the desktop.')
    if o.directional:
        data['directional'] = True

    def measure(c,label,route,depth,condition=lambda v:True):
        def ready(state):
            row=state['voices'].get('0',{})
            return (not state['building'] and state.get('fieldRays')==values['rays'] and state.get('fieldOrder')==values['bounces']
               and row.get('route')==route and row.get('pathPoints') and abs(row['wallMetres']-depth)<.001 and condition(row))
        until(c,ready,timeout=15)
        time.sleep(1.45)
        d=until(c,ready,timeout=15)
        row=d['voices']['0']
        if rows:
            prev=list(rows.values())[-1]
            assert prev['cursor']==row['cursor'] and prev['position']<row['position'] and http(c)==requests
        pointCount=len(row['pathPoints'])//3-2
        assert 0<=pointCount<=values['bends']
        wave=c.d/'mix.wav'
        a=wave.stat().st_size
        time.sleep(1.35)
        recorded=sample(wave,a)
        db=round(20*math.log10(recorded['rms']/rows['air']['audio']['rms']),2) if rows else 0
        assert recorded['minRms']>0 and (not o.directional or min(recorded['stereo'])>0), recorded
        if route=='EDGE':assert pointCount>=1 and -32<db<0
        if label=='sealed':assert db<-35 and pointCount==0 and row['room']['wet']==0
        rows[label]={k:row[k] for k in ['route','position','cursor','wallMetres','directGain','extraMs','pathPoints','physical','backend','layers']}
        rows[label].update(audio=recorded,dB=db,turns=pointCount,fieldRays=d['fieldRays'],fieldOrder=d['fieldOrder'])
        print(quality,label,db,pointCount,row['extraMs'],flush=True)

    with Instance(name,'server',*flags,port=o.port) as server:
        server.ready()
        assert all(op in json.loads((root/'ops.json').read_text()) for op in ops)
        server.console('gamerule random_tick_speed 0')
        server.console('gamerule send_command_feedback false')
        server.console('gamerule advance_time false')
        server.console('time set noon')
        server.console('weather clear')
        for idx in indices:
            phone,cores,heap,quality=CASES[idx]
            values=expected(quality)
            ear=fresh(name+str(idx))
            signal=ear/'lossless.flac'
            subprocess.run(['ffmpeg','-nostdin','-loglevel','error','-f','lavfi','-i',
                     'anoisesrc=d=63:sample_rate=48000:amplitude=0.33:seed=865:color=pink','-threads','1',str(signal)],check=True)
            with patch.dict(os.environ,_JAVA_OPTIONS=f'-Xmx{heap}M -XX:ActiveProcessorCount={cores}'):
                if phone:os.environ['POJAV_NATIVEDIR']=str(ear/'simulated')
                else:os.environ.pop('POJAV_NATIVEDIR',None)
                instance=Instance(ear.name,'client',*flags,*audio_flags,'--capture-noise','--connect',port=o.port)
            with instance as c:
                c.ready(True)
                c.do('focus','clear','mouse 3 3')
                check(c,quality,True)
                server.console('tp VinylTest 0.5 -60 0.5 0 -87')
                server.do('array 0:-28:0:31:c:0')
                c.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=20)
                if o.directional:
                    c.do('audio')
                    assert 'directional=true hrtf=true' in c.read().split('CV_TEST DO audio')[-1]
                c.do('pathKey','traceBegin')
                rows={}
                measure(c,'air','DIRECT',0)
                requests=http(c)
                server.console('fill -10 -42 -10 10 -38 10 obsidian')
                server.console('fill -10 -43 -10 10 -43 10 quartz_slab[type=top]')
                measure(c,'wide','EDGE',5.5,lambda v:abs(v['extraMs']-22.80)<.05)
                server.console('fill 2 -43 1 2 -38 1 air')
                measure(c,'shaft','EDGE',5.5,lambda v:abs(v['extraMs']-1.214)<.05)
                server.console('fill 2 -42 1 2 -38 1 obsidian')
                server.console('fill -10 -60 -10 10 -43 10 stone outline')
                server.console('fill -9 -60 -9 9 -43 9 air')
                server.console('fill -9 -43 -9 9 -43 9 quartz_slab[type=top]')
                measure(c,'sealed','TRANSMITTED',5.5)
                server.console('fill -10 -60 -10 10 -38 10 air')
                for y,width in zip(range(-56,-31,4),(4,7,9,10,9,7,4),strict=True):
                    server.console(f'fill -22 {y} -22 {width} {y} 22 stone')
                measure(c,'stepped','EDGE',7)
                if quality=='ULTRA':assert rows['stepped']['turns']==8
                assert rows['shaft']['dB']>rows['wide']['dB']+5>rows['sealed']['dB']+25
                assert http(c)==requests
                for y in range(-56,-31,4):
                    server.console(f'fill -22 {y} -22 10 {y} 22 air')
                c.do('pathKey')
                data['cases'].append(dict(androidMarker=phone,processors=cores,heapMiB=heap,selected=quality,values=values,scenes=rows,timing=stats(c)))
                server.do('array 0:-28:0')
                c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0',timeout=12)
            signal.unlink()
            (ear/'mix.wav').unlink()
            print('PASS',phone,cores,heap,quality,flush=True)
    assert len(data['cases']) == len(indices)
    data['result'] = 'pass'
    (WORK / (name + '.json')).write_text(json.dumps(data, indent=2, allow_nan=False) + '\n')


if __name__ == '__main__':
    run(options())
