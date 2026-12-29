"""Move under, above and across four more mounts in first person.

stage_anchor covers the north and east walls, including sprint FOV changes.
Each run uses both camera effects and a new local world. No player settings
or saves are loaded. CV_STAGE_LAYERED=1 exercises the no-volume path.
"""
import json, os, shutil
from pathlib import Path
from PIL import Image
from artifacts import PROBE
from multiplayer import options, profile
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from renditions import http
from stage_anchor import analyze, series
from stage_optics import backend_used

# Lens block, viewing position and rotation, two symmetric wall markers,
# player travel axis and signed direction of the left key.
CASES={
    'south':((0,-59,0),'.5 -60 5.5 180 0',('-3 -59 -1','3 -59 -1'),'x',-1),
    'west':((0,-59,0),'-4.5 -60 .5 -90 0',('1 -59 -3','1 -59 3'),'z',-1),
    'down':((0,-54,0),'.5 -60 .5 0 -90',('-3 -53 0','3 -53 0'),'x',1),
    'up':((0,-58,0),'.5 -54 .5 0 90',('-3 -59 0','3 -59 0'),'x',1)
}

def run(o):
    name=o.prefix+'mounts'
    d=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,d/'eula.txt')
    (d/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    local=fresh(name+'a')
    config=local/'config/cloudvinyl/client.json'
    config.parent.mkdir(parents=True)
    analytic=os.getenv('CV_STAGE_LAYERED')!='1'
    config.write_text(json.dumps(dict(danceModels=True,danceCamera=True,calmLights=True,
                                     stageLights=True,beamShader=analytic))+'\n')
    # A vanilla glass seam can cover half a reference block while walking.
    # Keep real collision and material, but use a blank test texture to
    # measure the floor shot. No shader or lamp resource is overridden.
    pack=local/'resourcepacks/StageError'
    glass=pack/'assets/minecraft/textures/block/glass.png'
    glass.parent.mkdir(parents=True)
    Image.new('RGBA',(16,16)).save(glass)
    (pack/'pack.mcmeta').write_text(json.dumps({'pack':{'description':'Clear measuring platform',
                'min_format':[88,0],'max_format':[88,0]}}))
    args=['--fixture','--stage','duo']
    result=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
                series={},checks={},analytic=analytic,fixture='First-person survival, bob and dance, four mounts')
    with Instance(name,'server',*args,port=o.port).ready() as s, Instance(name+'a','client',*args,
            '--user','VinylTest','--connect','--kick','--height','800',port=o.port).ready(True) as c:
        result['backend']=backend_used(c)
        c.do('focus','clear','third false','slot 8','hud')
        s.console('time set midnight\nweather clear\ngamerule advance_time false\ngamerule spawn_mobs false\ngamerule send_command_feedback false')
        s.do('display silent')
        s.console('fill -12 -61 -16 12 -48 12 black_concrete hollow\ngamemode survival VinylTest')
        for label,(lamp,view,marks,axis,left) in CASES.items():
            s.console('fill -10 -60 -10 10 -49 10 air')
            if label=='south': s.console('fill -10 -60 -1 10 -49 -1 black_concrete')
            if label=='west': s.console('fill 1 -60 -10 1 -49 10 black_concrete')
            if label=='down': s.console('fill -10 -53 -10 10 -53 10 black_concrete')
            if label=='up':
                c.do('stagePack bad')
                c.wait('stageReload=true ok=true',timeout=50)
                c.check('overlay','overlay=null',timeout=20)
                result['floorGlassTexture']=digest(glass)
                s.console('fill -10 -59 -10 10 -59 10 black_concrete\nfill -9 -55 -9 9 -55 9 glass')
            s.console('tp VinylTest '+view+'\n'+'\n'.join('setblock '+p+' sea_lantern' for p in marks))
            pos=' '.join(map(str,lamp))
            s.do('lights '+pos.replace(' ',':')+':'+label.upper()+':77')
            s.console('data merge block '+pos+' {motion:2}')
            if not result['series']:
                s.do('array -5:-60:-12:1:c:77:162000:masterloop')
            s.check('lamp '+pos,'mode=FIXED light=5')
            c.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=20)
            c.check('dance','groups=1 lamps=1 audio=1 .*ground=true',timeout=20)
            c.do('wait .5')
            c.check('lightsView',r'visible=1 .*faces=25 .*'+('体积散射' if analytic else '分层雾光'),timeout=15)
            x,y,z=map(float,view.split()[:3])
            rows=series(c,s,label,True,True,ground=y,cross=z if axis=='x' else x,axis=axis,left=left,count=30)
            result['series'][label]=rows
            print('Captured',label,len(rows),flush=True)
        result['requests']=http(c)
    target=WORK/(name+'.json')
    target.write_text(json.dumps(result,indent=2)+'\n')
    for label,rows in result['series'].items():
        check=analyze(local/'screenshots',rows,False,vertical=label in ('up','down'),axis=CASES[label][3])
        result['checks'][label]=check
        print(label,check,flush=True)
    target.write_text(json.dumps(result,indent=2)+'\n')
    for check in result['checks'].values():
        assert check['travel']>10 and check['cameraRange']>.15 and check['heightRange']>.35,check
        assert check['lensRangeX']>300 and min(check['left']['frames'],check['right']['frames'])>=2,check
        assert not check['detached'],check
    assert result['requests']['/signal/900001']==1
    print('PASS south and west walls, ceiling, and floor under glass')

if __name__=='__main__':run(options())
