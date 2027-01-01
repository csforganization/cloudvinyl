"""Measure near the 64-block playback boundary with a thick platform and a standard disc."""
import json
import math
import shutil
import subprocess
import time
from pathlib import Path

import numpy as np

from multiplayer import extra_operators, options, profile
from path_tracing import pcm
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from renditions import http, until
from wall_playback import spectrum


def run(o):
    name=o.prefix+'range'
    root,ear=fresh(name),fresh(name+'ear')
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,root/'eula.txt')
    ops=[profile('VinylTest',2),*extra_operators(o.owner)]
    (root/'ops.json').write_text(json.dumps(ops)+'\n')
    signal='anoisesrc=d=105:sample_rate=48000:amplitude=0.33:seed=865:color=pink'
    subprocess.run(['ffmpeg','-nostdin','-loglevel','error','-f','lavfi','-i',signal,'-threads','1',str(ear/'lossless.flac')],check=True)
    flags=['--fixture','--stage','duo']
    recording=ear/'mix.wav'
    rows={}
    out=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),signal=signal,samples=rows)
    with Instance(name,'server',*flags,port=o.port) as s:
        s.ready()
        assert all(op in json.loads((root/'ops.json').read_text()) for op in ops)
        with Instance(ear.name,'client',*flags,'--width','960','--height','540','--capture-noise','--connect',port=o.port) as c:
            c.ready(True)
            c.do('focus','clear','mouse 3 4')
            for cmd in ['gamerule random_tick_speed 0','gamerule send_command_feedback false','tp VinylTest 0.5 -60 0.5 0 -87']:
                s.console(cmd)
            def insert(y,edition):
                s.do(f'array 0:{y}:0:{31 if edition=="c" else 1}:{edition}:0')
                c.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=',timeout=18)
            def eject(y):
                s.do(f'array 0:{y}:0')
                c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0')
            def measure(label,route,reference=None):
                time.sleep(1.8)
                v=until(c,lambda d:d['voices']['0'].get('route')==route and not d['building'],timeout=10)['voices']['0']
                start=recording.stat().st_size
                time.sleep(1.65)
                audio=pcm(recording,start)
                assert len(audio)>48000
                row={k:v.get(k) for k in ('cursor','route','wallMetres','layers','directGain','directHF','backend','extraMs','reflections','physical','radius','collector','dsp','position')}
                if row['physical'] is not None:assert abs(row['physical']-row['radius'])<.001
                row.update(rms=float(np.sqrt((audio**2).mean())),levels=spectrum(audio))
                air=rows[reference] if reference else row
                row['dB']=round(20*math.log10(max(.01,row['rms'])/air['rms']),2)
                row['bandDb']={k:round(row['levels'][k]-v,2) for k,v in air['levels'].items()}
                print('test',label,route,row['physical'],row['rms'],row['dB'],row['bandDb'],flush=True)
                rows[label]=row
                return row
            for y,key in [(-4,'56.5'),(3,'63.5')]:
                insert(y,'c')
                name0=key+'clear'
                a=measure(name0,'DIRECT')
                baseline=http(c)
                s.console('fill -10 -55 -10 10 -21 10 obsidian')
                b=measure(key+'thick','EDGE',name0)
                assert abs(b['physical']-(float(key)-1.62))<.01 and b['wallMetres']==35
                assert -28<b['dB']<-3 and b['rms']>2 and a['cursor']==b['cursor']
                s.console('fill -10 -60 -10 10 -55 10 stone outline')
                s.console('fill -9 -60 -9 9 -55 9 air')
                s.console('fill -10 -55 -10 10 -55 10 obsidian')
                d=measure(key+'sealed','TRANSMITTED',name0)
                assert d['wallMetres']==35 and d['rms']<b['rms']*.2
                assert d['cursor']==a['cursor'] and http(c)==baseline
                s.console('fill -10 -60 -10 10 -21 10 air')
                reopened=measure(key+'restore','DIRECT',name0)
                assert abs(reopened['dB'])<1.5
                if y==3:
                    s.console('tp VinylTest 10.5 -60 0.5 0 -87')
                    c.check('mix','tracked=0 ready=0 channels=0',timeout=6)
                    s.console('tp VinylTest 0.5 -60 0.5 0 -87')
                    c.check('mix','tracked=1 ready=1 channels=1 feeds=1',timeout=6)
                    back=measure('backInside','DIRECT',name0)
                    assert back['position']>reopened['position']
                    out['rangeExitAndReentry']=True
                eject(y)
            insert(-28,'s')
            a=measure('standardClear',None)
            s.console('fill -10 -55 -10 10 -31 10 obsidian')
            b=measure('standardWall',None,'standardClear')
            assert a['cursor']==b['cursor'] and abs(b['dB'])<1.5 and not b['collector'] and not b['dsp']
            eject(-28)
            assert 'CV_TEST HTTP' not in s.read()
    out['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(out,indent=2)+'\n')
    (ear/'lossless.flac').unlink()
    recording.unlink()
    print('PASS',name,flush=True)


if __name__ == '__main__':
    run(options())
