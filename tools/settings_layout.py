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


def run(o):
    name=o.prefix+'settings'
    d=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,d/'eula.txt')
    (d/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    args=['--fixture','--stage','duo']
    result=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
                cases=[],checks=[])

    def passed(text):
        result['checks'].append(text)
        print('PASS',text,flush=True)

    with Instance(name,'server',*args,port=o.port).ready():
        for pixels,scales in [(960,[2,4,3]),(900,[3])]:
            root=fresh(name+str(pixels))
            with Instance(root.name,'client',*args,'--jade','--zstdnet','--menu','20.0.5',
                          '--height',str(pixels),port=o.port).ready() as c:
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
                        w,h=(1280+n-1)//n,pixels//n
                        c.do(f'scale {n}','mouse 2 2','wait .35')
                        rects=bounds(c,w,h)
                        assert {'stageSettings','jadeSettings','reset','bassCompensation','done'}<=rects.keys()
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
                        result['cases'].append(dict(screen=key,scale=n,rects=rects,sha256=digest(path)))
                        c.do('tap stageSettings')
                        c.check('screen','StageSettingsScreen')
                        stage=bounds(c,w,h)
                        assert {'stageReset','stageEarlier','stageLater','danceMotion','playerMotion','return'}<=stage.keys()
                        c.do('tap return')
                        c.check('screen','SettingsScreen')
                passed(f'{pixels}px window, navigation pixels identical offline and online, both pages have disjoint controls')
                c.do(f'scale {max(scales)}','mouse 2 2','wait .3','scrub bar.1 0','scrub reverbStrength 1')
                c.check('preview','volume=0.0')
                c.do('tap speaker.1','tap bassCompensation','tap done','wait .3')
                cfg=json.loads((root/'config/cloudvinyl/client.json').read_text())
                assert cfg['previewVolume']>0 and cfg['reverbStrength']==1 and not cfg['bassCompensation']
                c.do('menu','wait .4','tap reset','wait .3','tap reset','tap done')
                cfg=json.loads((root/'config/cloudvinyl/client.json').read_text())
                assert cfg['bassCompensation'] and cfg['reverbStrength']==cfg['previewVolume']==.65
                assert 'CV_TEST HTTP ' not in c.read()
                passed(f'{pixels}px window, both sliders, speaker and bottom switch work and reset without media requests')
    (WORK/(name+'.json')).write_text(json.dumps(result,indent=2)+'\n')


if __name__=='__main__':
    run(options())
