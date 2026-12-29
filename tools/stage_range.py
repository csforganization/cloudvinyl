"""Walk across the configured dance radius in a disposable flat world."""
import json
from pathlib import Path
import re
import shutil

from artifacts import PROBE
from multiplayer import options, profile
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from renditions import http
from stage_optics import backend_used


def run(o):
    name=o.prefix+'radius'
    world=fresh(name)
    fresh(name+'a')
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,world/'eula.txt')
    (world/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    config=world/'config/cloudvinyl/server.json'
    args=['--fixture','--stage','duo']
    result=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),samples=[])
    with Instance(name,'server',*args,port=o.port).ready() as s,Instance(name+'a','client',*args,
            '--user','VinylTest','--connect','--kick',port=o.port).ready(True) as a:
        assert json.loads(config.read_text())['spotlightRange']==32
        result['backend']=backend_used(a)
        a.do('focus','clear','slot 8')
        s.console('time set midnight\nweather clear\ngamerule spawn_mobs false\ngamerule advance_time false')
        # Half slabs align the player's feet with the centre of the upward lamp.
        s.console('fill 28 -60 -1 36 -60 1 smooth_stone_slab[type=bottom]\ntp VinylTest 31.5 -59.5 0.5 90 -12')
        s.do('display silent','lights 0:-60:0:UP:77')
        s.console('data merge block 0 -60 0 {motion:2}')
        s.do('array 0:-60:4:1:c:77:150000:masterloop')
        s.check('lamp 0 -60 0','mode=FIXED light=5')
        a.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=20)

        def sample(blocks,radius,active):
            a.check('config',f'"spotlightRange":{radius},')
            a.check('lightsView',rf'visible=1 .*depth={radius}\.0 .*position=\({blocks}\.5, -59\.5, 0\.5\)',timeout=15)
            a.do('wait .4')
            if active:
                a.check('dance',r'groups=1 lamps=1 audio=1 .*pose=Move.*ground=true')
            else:
                for i in range(8):
                    row=a.do('dance')
                    assert 'groups=1 lamps=1 audio=1' in row and 'pose=null ground=true' in row and 'camera=0.0 ' in row,row
            a.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0')
            result['samples'].append(dict(distance=blocks,radius=radius,dance=active,audible=True))
            print(f'PASS distance {blocks}, radius {radius}, dancing {active}, audio still playing',flush=True)

        sample(31,32,True)
        for d in (32,33):
            s.console(f'tp VinylTest {d}.5 -59.5 0.5 90 -12')
            sample(d,32,False)
        for radius in (64,32):
            a.do('request spotlightRange 0 '+str(radius))
            sample(33,radius,radius==64)
            assert json.loads(config.read_text())['spotlightRange']==radius
        s.console('tp VinylTest 30.5 -59.5 0.5 90 -12')
        sample(30,32,True)
        result['requests']=http(a)
        assert result['requests'].get('/signal/900001')==1
    (WORK/(name+'.json')).write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')


if __name__=='__main__':
    run(options())
