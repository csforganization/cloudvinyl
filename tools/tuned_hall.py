"""Seven mixed-rate speakers, two loop boundaries, and withdrawal of the only loop disc."""
import json,re
from pathlib import Path
import shutil
import subprocess
import time

from ceiling import heads, spread
from multiplayer import options, profile
from qa import JAR, SERVER_JAR, WORK, Instance, digest, fresh
from renditions import details, http, until


def build_hall(server):
    """An empty wooden room with a lit stage. All seven speaker X positions are distinct."""
    for cmd in ('gamerule send_command_feedback false', 'gamerule random_tick_speed 0',
                'gamerule advance_time false', 'time set noon', 'weather clear',
                'tp VinylTest .5 -60 -10.5 0 -20',
                'fill -22 -61 -16 22 -46 16 oak_planks hollow',
                'fill -21 -61 -15 21 -61 15 dark_oak_planks',
                'fill -20 -60 4 20 -59 15 spruce_planks',
                'fill -20 -60 3 20 -60 3 spruce_stairs[facing=south]',
                'fill -3 -61 -15 3 -61 2 red_wool',
                'fill -20 -58 15 20 -47 15 red_terracotta'):
        server.console(cmd)
    for x in (-16,-8,0,8,16):
        server.console(f'fill {x} -46 -15 {x} -46 14 sea_lantern')
    for x in (-13,-4,4,13):
        server.console(f'fill {x} -61 -15 {x} -61 2 ochre_froglight')
        server.console(f'fill {x} -59 4 {x} -59 13 ochre_froglight')
    for x in (-18,-14,-10,-6,-2,2,6,10,14,18):
        server.console(f'fill {x} -58 14 {x} -47 14 dark_oak_log')
        server.console(f'fill {x} -57 13 {x} -51 13 ochre_froglight')
    for x in (-11,11):
        server.console(f'setblock {x} -61 2 ochre_froglight')
        server.console(f'setblock {x} -60 3 stripped_dark_oak_log')


def run(o):
    name=o.prefix+'hallloops'
    world,ear=fresh(name),fresh(name+'ear')
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,world/'eula.txt')
    (world/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    ffmpeg=['ffmpeg','-nostdin','-loglevel','error']
    flac,low=ear/'lossless.flac',ear/'low.m4a'
    subprocess.run(ffmpeg+['-f','lavfi','-i','anoisesrc=d=32:sample_rate=48000:amplitude=0.018:seed=305:color=white',
                           '-threads','1',str(flac)],check=True)
    subprocess.run(ffmpeg+['-i',str(flac),'-ar','44100','-c:a','aac','-b:a','64k','-movflags','+faststart',
                           '-threads','1',str(low)],check=True)
    result=dict(instance=name,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),periodMs=20000,
                method='Local seeded white noise. One world, one HRTF device, five FLAC and two AAC voices.',
                rounds=[],checks=[])
    flags=['--fixture','--stage','duo']
    with Instance(name,'server',*flags,port=o.port).ready() as s, \
            Instance(ear.name,'client',*flags,'--menu','20.0.5','--directional','--connect',port=o.port).ready(True) as c:
        c.do('focus','clear','mouse 5 5')
        build_hall(s)
        s.do('array -11:-60:2:31:c:81:20000:masterloop')
        c.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 .*failed=0',timeout=12)
        time.sleep(1.6)
        s.do('array -4:-47:9:31:s:81:20000:follow 0:-47:10:31:c:81:20000:follow 4:-47:9:31:c:81:20000:follow '
             '9:-47:7:31:s:81:20000:follow -9:-47:7:31:c:81:20000:follow 11:-60:2:31:c:81:20000:follow')
        c.check('mix','tracked=7 ready=7 channels=7 feeds=2 windows=2 .*failed=0',timeout=12)
        requests=result['requests']=http(c)
        assert requests=={'/api/v3/song/detail':1,'/api/song/enhance/player/url':2,
                          '/signal/900031/lossless.flac':1,'/signal/900031/low.m4a':1},requests
        def active(d):
            v=d['voices']
            return (d['ear']['space']=='HALL' and len(v)==7 and
                    all(a.get('bytes',0)>0 and a['collector']==a['dsp'] and
                        (not a['collector'] or a.get('processedSpace')=='HALL') for a in v.values()))
        previous={}
        for i in range(3):
            def switched(d):
                return active(d) and all(a['cursor']!=previous.get(k) and 0<a['position']<10000
                                         for k,a in d['voices'].items())
            state=until(c,switched,timeout=24)
            previous={k:v['cursor'] for k,v in state['voices'].items()}
            item=dict(height=state['ear']['height'],readings=[],cursors=previous.copy())
            result['rounds'].append(item)
            assert item['height']==14
            if i==0:
                c.do('third true','pathKey')
                result['overlay']=c.check('pathView',r'debug=true .+ lines=[1-9]\d* labels=5 overlay=false',timeout=8)
                c.shot('tuned-hall',2.5)
                c.do('pathKey','third false')
            elif i==1:
                s.console('tp VinylTest 6.5 -60 -7.5 21 -24')
                c.do('longframe')
            c.do('audio')
            opened=c.read().rsplit('CV_TEST DO audio',1)[-1]
            item['hrtfVoices']=opened.count('relative=0 directional=true hrtf=true hrtfStatus=1')
            assert item['hrtfVoices']==len(previous),opened[-1600:]
            for _ in range(12):
                time.sleep(.42)
                reading=heads(c)
                assert {k:v['cursor'] for k,v in reading.items()}==previous
                assert all(v['rate']==(44100 if k in ('-4','9') else 48000) for k,v in reading.items())
                item['readings'].append(reading)
            item['spreadMs']=max(map(spread,item['readings']))
            print('Round',i+1,'max spread',item['spreadMs'],'ms',flush=True)
            assert item['spreadMs']<1
            assert http(c)==requests
            result['checks'].append(('Seven mixed-rate voices and five visible paths',
                                    'New loop with a moving listener and a 1750 ms render stall',
                                    'The second loop also retains phase across all seven cabinets')[i])
        # Withdraw during the third round. Drop the master through the
        # owner's actual interaction, never by overwriting a protected box.
        s.console('tp VinylTest -10.5 -60 .5 0 25')
        c.do('wait .6')
        result['beforeStop']=s.check('boxes -11 11',r'deck=11 disc=900031 playing=true')
        positions=[int(t) for t in re.findall('ticks=([0-9]+)',result['beforeStop'])]
        assert len(positions)==2 and positions[0]==positions[1] and 0<positions[0]<330
        start=time.monotonic()
        c.do('use -11')
        s.check('stamps VinylTest',r'id=900031 edition=true owner=VinylTest loop=true .*role=MASTER')
        result['afterStop']=s.check('boxes -11 11',r'deck=11 disc=900031 playing=false ticks=0',timeout=1)
        assert 'deck=-11 disc=empty playing=false' in result['afterStop']
        c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0',timeout=2)
        result['stopCheckMs']=round(1000*(time.monotonic()-start))
        assert result['stopCheckMs']<3000
        assert not details(c)['voices'] and http(c)==requests and 'CV_TEST HTTP' not in s.read()
        result['checks'].append('Master ejection stops all six followers during the same cycle, without media traffic')
    flac.unlink()
    low.unlink()
    result['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(result,indent=2)+'\n')


if __name__=='__main__':
    run(options())
