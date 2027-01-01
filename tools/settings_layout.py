"""Compare the real playback navigation before/after joining a world.

Use the widest ZstdNet connection label plus Jade, Mod Menu and an OP footer.
Neither a screenshot of the title menu alone nor hit boxes alone detect text
painted across an otherwise clickable navigation button.
"""
import json
from itertools import combinations
from pathlib import Path
import shutil

from PIL import Image, ImageChops
from acoustic_profiles import SECTIONS, expected
from artifacts import PROBE
from multiplayer import options, profile
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh


def bounds(client,width,height):
    client.check('screen',f'size={width}x{height}')
    rects=json.loads(client.check('settingsBounds',r'bounds=\{".+\}').split('bounds=')[1].splitlines()[0])
    for name,(x,y,w,h) in rects.items():
        assert x>=0 and y>=0 and w>=12 and h>=12 and x+w<=width and y+h<=height,(name,x,y,w,h)
    for (a,(x,y,w,h)),(b,(i,j,u,v)) in combinations(rects.items(),2):
        assert x+w<=i or i+u<=x or y+h<=j or j+v<=y,(a,b,rects)
    return rects


def wheel(client,rect,amount):
    x,y,w,h=rect
    client.check(f'scroll {x+w//2} {y+h//2} {amount}','scrolled=true')


def run(o):
    name=o.prefix+'settings'
    d=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,d/'eula.txt')
    (d/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    args=['--fixture','--stage','duo']
    result=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
                cases=[],additional=[],checks=[])

    def passed(text):
        result['checks'].append(text)
        print('PASS',text,flush=True)

    with Instance(name,'server',*args,port=o.port).ready():
        for screen_width,pixels,scales in [(1920,1080,[3]),(1365,768,[3]),(1280,960,[2,4,3]),(1280,900,[3])]:
            full=screen_width==1280
            root=fresh(name+str(pixels))
            with Instance(root.name,'client',*args,'--jade','--zstdnet','--menu','20.0.5',
                          '--width',str(screen_width),'--height',str(pixels),port=o.port).ready() as c:
                before={}
                for state in ('offline','online'):
                    if state=='online':
                        c.do('tap done',f'joinlocal {o.port} direct')
                        c.check('session',r'connected=true .*operator=true',timeout=60)
                        c.check('screen','state=null',timeout=40)
                        # Wait for the game's own connection and social toasts.
                        c.do('focus','clear','wait 9')
                    c.do('mouse 2 2','menu')
                    c.check('network','route='+('DIRECT' if state=='online' else 'OFFLINE'))
                    for n in scales:
                        w,h=(screen_width+n-1)//n,(pixels+n-1)//n
                        c.do(f'scale {n}','mouse 2 2','wait .35')
                        rects=bounds(c,w,h)
                        assert {'stageSettings','jadeSettings','reset','bassCompensation','pathTracing',
                                'acousticSettings','done'}<=rects.keys()
                        assert ('admin' in rects)==(state=='online')
                        key=f'{state}-{w}x{h}'
                        c.shot(key)
                        path=root/'screenshots'/(key+'.png')
                        x,y,bw,bh=rects['stageSettings']
                        with Image.open(path) as im:
                            button=im.convert('RGB').crop((x*n,y*n,(x+bw)*n,(y+bh)*n))
                        if state=='offline':
                            before[n]=button
                        else:
                            assert ImageChops.difference(button,before[n]).getbbox() is None,key
                        case=dict(screen=key,scale=n,rects=rects,sha256=digest(path))
                        result['cases' if full else 'additional'].append(case)
                        c.do('tap stageSettings')
                        c.check('screen','StageSettingsScreen')
                        stage=bounds(c,w,h)
                        assert {'stageReset','stageEarlier','stageLater','danceMotion.FOLLOW','danceMotion.SWAY','danceMotion.SPIN',
                                'bar.stage','playerMotion','return','done'}<=stage.keys()
                        assert stage['done']==rects['done'] and stage['acousticSettings']==rects['acousticSettings']
                        c.shot(key+'-stage')
                        case['stage']=stage
                        # Go directly between sibling tabs without making a stack of hidden screens.
                        c.do('tap acousticSettings')
                        c.check('screen','AcousticSettingsScreen')
                        acoustic=bounds(c,w,h)
                        case['acoustics']=acoustic
                        assert {'quality.AUTO','quality.ECO','quality.LOW','quality.MEDIUM','quality.HIGH',
                                'quality.ULTRA','return','acousticReset'}<=acoustic.keys()
                        assert all('bar.'+k in acoustic for k in SECTIONS['BASIC'])
                        assert acoustic['done']==rects['done'] and acoustic['return']==stage['return']
                        assert acoustic['stageSettings']==rects['stageSettings']
                        if w>=640 and h>=360:
                            assert rects['reset'][0]>=100 and rects['close'][1]>=48,key
                        c.shot(key+'-acoustics')
                        case['sections']={}
                        for section, keys in SECTIONS.items():
                            if section=='BASIC':continue
                            c.do('tap section.'+section)
                            group=bounds(c,w,h)
                            assert {k[4:] for k in group if k.startswith('bar.')}==set(keys)
                            assert all(group[k]==acoustic[k] for k in ('done','return','acousticReset','pathTracing'))
                            case['sections'][section]=group
                            if state=='online' and w in (320,640):c.shot(key+'-'+section)
                        c.do('tap section.BASIC','tap return')
                        c.check('screen','SettingsScreen')
                if full:passed(f'{pixels}px window, navigation pixels identical offline and online, all three pages have disjoint controls')
                else:print('PASS',pixels,'3x navigation and acoustic controls online and offline',flush=True)
                cfg_path=root/'config/cloudvinyl/client.json'
                initial=json.loads(cfg_path.read_text())
                assert initial['acoustics']=={'preset':'AUTO'}
                c.do('tap acousticSettings','tap quality.ULTRA')
                c.check('acoustics',r'auto=false quality=ULTRA values=\[48, 8, 64, 65, 100, 100, 100, 100, 8,')
                # Pressing the inner edge of the thumb must not flip a preset to custom.
                x,y,w,h=acoustic['bar.range']
                c.do(f'click {x+w-5} {y+h//2}')
                c.check('acoustics',r'auto=false quality=ULTRA values=\[48, 8, 64, 65')
                c.do('scrub bar.occlusion 0','tap stageSettings','tap acousticSettings','tap undo')
                # A drag is one undo entry, even across tabs. Redo must survive the same trip.
                c.check('acoustics',r'auto=false quality=ULTRA values=\[48, 8, 64, 65, 100, 100, 100, 100, 8,')
                c.do('tap return','tap acousticSettings','press 89 2','tap decay.more',
                     'scrub bar.bounces 0','scrub bar.bounces 1','tap section.EDGES',
                     'scrub bar.bends 0','scrub bar.bends 1','tap openingRange.more',
                     'tap section.RETURNS','tap minEnergy.less','tap section.REVERB','tap tailGain.less',
                     'tap section.BASIC','tap return')
                saved=json.loads(cfg_path.read_text())
                custom=expected('ULTRA',occlusion=0,decay=101,openingRange=7,minEnergy=8,tailGain=99)
                assert saved==dict(initial,acoustics=dict(preset='CUSTOM',**custom))
                c.do('tap acousticSettings','tap quality.ECO','tap return')
                assert json.loads(cfg_path.read_text())==dict(initial,acoustics=dict(preset='ECO',custom=custom))
                c.do('tap acousticSettings','tap quality.AUTO')
                c.check('acoustics','auto=true quality=MEDIUM')
                c.do('tap quality.CUSTOM','tap return')
                assert json.loads(cfg_path.read_text())==saved
                c.do('tap acousticSettings','tap occlusion.default')
                c.check('acoustics',r'auto=false quality=null values=\[48, 8, 64, 65, 100, 100, 100, 101, 8,')
                wheel(c,acoustic['bar.adaptation'],-.75)
                wheel(c,acoustic['bar.decay'],-.25)
                c.check('acoustics',r'quality=null values=\[48, 8, 64, 65, 100, 100, 100, 101, 8,')
                wheel(c,acoustic['bar.decay'],-.75)
                c.check('acoustics',r'quality=null values=\[48, 8, 64, 65, 100, 100, 100, 100, 8,')
                for _ in range(18):
                    c.do('press 258')
                    if 'key=bar.rays' in c.do('acoustics'):break
                else:raise AssertionError('Tab cannot reach the first acoustic slider')
                c.do('press 263')
                c.check('acoustics',r'auto=false quality=null values=\[46, 8, 64, 65, 100, 100, 100, 100, 8,')
                c.do('press 268')
                c.check('acoustics',r'values=\[12, 8, 64, 65')
                c.do('press 269','press 258')
                c.check('acoustics',r'values=\[48, 8, 64, 65.*key=bar.bounces')
                c.do('press 268')
                c.check('acoustics',r'values=\[48, 1, 64, 65')
                c.do('press 269','press 262')
                c.check('acoustics',r'values=\[48, 8, 64, 65')
                c.do('press 259')
                c.check('acoustics',r'values=\[48, 3, 64, 65')
                c.do('tap acousticReset','wait .3','tap acousticReset','press 90 2')
                c.check('acoustics',r'values=\[48, 3, 64, 65')
                c.do('press 90 3','press 51 2')
                c.check('screen','StageSettingsScreen')
                x,y,w,h=stage['bar.stage']
                c.do('tap danceMotion.SPIN','scrub bar.stage 0',f'click {x+4} {y+h//2}','press 49 2')
                assert json.loads(cfg_path.read_text())==dict(initial,danceMotion='SPIN',stageOffsetMs=-250)
                c.do('press 258 3')
                c.check('screen','StageSettingsScreen')
                c.do('scrub bar.stage 1','tap danceMotion.FOLLOW','tap stageReset')
                wheel(c,stage['bar.stage'],-1)
                c.do('press 258 2')
                c.check('screen','SettingsScreen')
                assert json.loads(cfg_path.read_text())==dict(initial,stageOffsetMs=-10)
                c.do('tap stageSettings','tap stageReset','tap return')
                assert json.loads(cfg_path.read_text())==initial
                wheel(c,rects['reverbStrength'],-.75)
                wheel(c,rects['bar.1'],-.25)
                c.check('preview',r'volume=0\.65\b')
                wheel(c,rects['bar.1'],-.75)
                c.check('preview',r'volume=0\.6\b')
                wheel(c,rects['bar.1'],1)
                c.do('press 50 2','press 256')
                c.check('screen','state=null')
                assert json.loads(cfg_path.read_text())==initial
                c.do('menu','wait .3')
                passed(f'{pixels}px direct tabs, single-step exit, independent wheels, thumb clicks, beat slider, saved custom slot, grouped undo/redo across tabs and page reset')
                c.do(f'scale {max(scales)}','mouse 2 2','wait .3','scrub bar.1 0','scrub reverbStrength 1')
                c.check('preview','volume=0.0')
                c.do('tap speaker.1','tap bassCompensation','tap done','wait .3')
                cfg=json.loads((root/'config/cloudvinyl/client.json').read_text())
                assert cfg['previewVolume']>0 and cfg['reverbStrength']==1 and not cfg['bassCompensation']
                c.do('menu','wait .4','tap reset','wait .3','tap reset','tap done')
                cfg=json.loads((root/'config/cloudvinyl/client.json').read_text())
                assert cfg['bassCompensation'] and cfg['reverbStrength']==cfg['previewVolume']==.65
                assert 'CV_TEST HTTP ' not in c.read()
                if full:passed(f'{pixels}px window, both sliders, speaker and bottom switch work and reset without media requests')
    (WORK/(name+'.json')).write_text(json.dumps(result,indent=2)+'\n')


if __name__=='__main__':
    run(options())
