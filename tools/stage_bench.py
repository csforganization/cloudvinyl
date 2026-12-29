"""Client CPU replay. Compare identical geometry in a real 64-lamp client world."""
import json, re, shutil, statistics
from pathlib import Path
from multiplayer import options, profile
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from artifacts import PROBE
from stage_optics import backend_used
from renditions import http


def run(o):
    name=o.prefix+'stagebench'
    world=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,world/'eula.txt')
    (world/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    args=['--fixture','--stage','duo']
    fresh(name+'a')
    result=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
                runs=[],summary={},checks=[])
    with Instance(name,'server',*args,port=o.port).ready() as s,Instance(name+'a','client',*args,
            '--user','VinylTest','--connect','--kick','--height','800',port=o.port).ready(True) as a:
        result['backend']=backend_used(a)
        a.do('focus','clear','mouse 4 4','slot 8','hud')
        s.console('time set midnight\nweather clear\ngamerule advance_time false\ngamerule send_command_feedback false\ngamerule spawn_mobs false')
        s.do('display silent')
        s.console('gamemode spectator VinylTest\ntp VinylTest .5 -59 -10 0 -17')
        s.console('fill -12 -61 -12 12 -48 12 polished_deepslate hollow\nfill -11 -61 -11 11 -61 11 smooth_stone\nfill -11 -60 -11 11 -49 11 air')
        locs=[(x,z) for x in range(-7,8,2) for z in range(-7,8,2)]
        s.do('lights '+' '.join(f'{x}:-49:{z}:DOWN:77' for x,z in locs))
        s.do('array 0:-60:-10:1:c:77:162000:masterloop')
        a.check('mix',r'tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=20)
        a.do('lightsView true false true','wait 2')
        a.check('lightsView',r'visible=64 .*体积散射',timeout=15)
        def measure(*modes):
            for mode in modes:
                a.do('measureLights '+mode)
            for _ in range(4):
                for mode in modes:
                    raw=a.do('measureLights '+mode)
                    row=json.loads(re.search(r'stageCPU (\{.+\})',raw)[1])
                    assert row['frames']==240 and row['lamps']==64
                    result['runs'].append(row)
            for mode in modes:
                runs=[r for r in result['runs'] if r['mode']==mode]
                for key in ('vertices','tiles','hits','crc','lightingCrc'):
                    assert len({r[key] for r in runs})==1,(mode,key,[r[key] for r in runs])
                result['checks'].append(mode+' repeated four times with identical vertices, tiles, hits and buffer checksums')
                result['summary'][mode]={stage:{k:statistics.median(r[stage][k] for r in runs)
                    for k in runs[0][stage]} for stage in ('extract','draw','total')}
        measure('off','analytic','layered','floor')
        full,floor=[next(r for r in result['runs'] if r['mode']==m) for m in ('analytic','floor')]
        assert floor['vertices']<full['vertices']
        assert all(full[k]==floor[k] for k in ('tiles','hits','lightingCrc'))
        result['checks'].append('Culling all overhead housings retains exactly the same light vertices')
        s.console('\n'.join(f'data merge block {x} -49 {z} {{motion:2}}' for x,z in locs))
        s.check('lamp 7 -49 7','mode=FIXED light=5')
        a.do('wait 1')
        a.check('lightsView',r'visible=64 .*depth=11\..*tiles=0',timeout=10)
        measure('fixed','fixed-calm')
        result['requests']=http(a)
        assert result['requests'].get('/signal/900001')==1
        result['checks'].append('One audio feed for the entire 64-fixture replay')
    (WORK/(name+'.json')).write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')
    for k,v in result['summary'].items():
        print('PASS',k,v['total'])
if __name__=='__main__':
    run(options())
