"""Exercise the actual lighting, dance poses, and shared audio on an isolated stage."""
import json, os, re, shutil, time
from contextlib import ExitStack
from pathlib import Path
from multiplayer import options, profile
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from artifacts import PROBE
from renditions import http
from settings_layout import bounds

def stage_model(client):
    """Original geometric mannequin. Never read the player's model directory."""
    from PIL import Image,ImageDraw
    root=client/'config/openysm_showcase_client'
    body=root/'models/custom/StageDancer'
    body.mkdir(parents=True)
    bones=[]
    atlas=Image.new('RGBA',(64,64),(50,250,174,255))
    draw=ImageDraw.Draw(atlas)
    def part(name,offset,size,row,tint):
        x,y,z=offset
        w,h,d=size
        bones.append({'name':name,'pivot':[x+w/2,y+h,z+d/2],
                      'cubes':[{'origin':offset,'size':size,'uv':[0,row]}]})
        draw.rectangle([0,row,63,row+d+h-1],fill=tint)
    part('head',[-5,22,-4],[10,9,8],0,'#12ffc0')
    for x in (8,26):
        draw.rectangle([x+1,9,x+8,14],fill='#033943')
        for a in (x+2,x+6):
            draw.rectangle([a,10,a+1,12],fill='#ffe990')
    part('body',[-5,10,-3],[10,12,6],18,'#1aeacb')
    draw.rectangle([0,31,63,32],fill='#086272')
    part('leftArm',[5,12,-2],[3,10,4],37,'#49ffa0')
    part('rightArm',[-8,12,-2],[3,10,4],37,'#49ffa0')
    part('rightLeg',[-4,0,-2],[3,10,4],50,'#13fbb0')
    part('leftLeg',[1,0,-2],[3,10,4],50,'#13fbb0')
    info={'identifier':'geometry.cloudvinyl_dancer','texture_width':64,'texture_height':64,
          'visible_bounds_width':2,'visible_bounds_height':2,'visible_bounds_offset':[0,1,0]}
    geo={'format_version':'1.12.0','minecraft:geometry':[{'description':info,'bones':bones}]}
    for filename in ('main.json','arm.json'):
        (body/filename).write_text(json.dumps(geo))
    atlas.save(body/'surface.png')
    pref=root/'preferences'
    pref.mkdir()
    (pref/'selection.json').write_text(json.dumps({'model_id':'StageDancer','texture_id':'surface'}))

def doll_pixels(path):
    """Measure the green test avatar directly in the captured HUD, excluding the minimap."""
    from PIL import Image
    with Image.open(path) as image:
        patch=image.crop((12,24,110,184)).convert('RGB')
    pixels=patch.load()
    body=[(x+12,y+24) for y in range(patch.height) for x in range(patch.width)
          for r,g,b in [pixels[x,y]] if g>142 and g>r*1.7 and g>b*1.05 and b>100]
    assert len(body)>290, (path,len(body))
    x,y=zip(*body)
    # Ignore isolated green flecks around the doll on busy HUDs.
    lines=[i for i in range(24,184) if y.count(i)>=6]
    assert lines and 166<=max(lines)<=177,(path,lines)
    # A green minimap marker above the head can span several pixels.
    # Only a connected stack of scanlines up from the feet is the avatar.
    top=max(lines)
    while top-1 in lines:
        top-=1
    x=[col for col,row in body if top<=row<=max(lines)]
    # Two yellow eye patches move horizontally as the doll turns. Scaling
    # an unrotated model around its centre cannot produce that displacement.
    eyes=[x+12 for x in range(20,76) for y in range(top-24,top-2)
          for r,g,b in [pixels[x,y]] if r>155 and 145<g<240 and 60<b<160 and r>=g]
    assert len(eyes)>20,(path,lines,len(eyes))
    return dict(frame=path.stem,top=top,foot=max(lines),eyeX=round(sum(eyes)/len(eyes),1),
                height=max(lines)-top+1,width=max(x)-min(x)+1)

def pose_data(row):
    def metric(key):
        return float(re.search(r'\b'+key+r'=([-+.\deE]+)',row)[1])
    frame={key:metric(key) for key in ('position','mobYaw','playerYaw','mobHeight','viewYaw','camera')}
    frame['playerHeight']=1 if 'pose=null' in row else metric('height')
    return frame

def run(o):
    name=o.prefix+'stage'
    d=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,d/'eula.txt')
    (d/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    args=['--fixture','--stage','duo']
    client=fresh(name+'a')
    result=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),checks=[])
    def ok(text):
        result['checks'].append(text)
        print('PASS',text,flush=True)
    def key(key):
        a.check('buttons',r'\b'+re.escape(key)+r'\b')
        a.do('tap '+key)
    def shots(stem,n):
        for i in range(n): a.shot(stem+str(i),.07)
    def dance(tag,groups,lamps,driven):
        row=a.check('dance',rf'groups={groups} lamps={lamps} audio={driven}',timeout=12)
        result[tag]=row
    def saved(mode,players,offset):
        pref=json.loads((client/'config/cloudvinyl/client.json').read_text())
        assert (pref['danceMotion'],pref['playerMotion'],pref['stageOffsetMs'])==(mode,players,offset),pref
        result.setdefault('savedPreferences',[]).append({key:pref[key] for key in
            ('danceMotion','playerMotion','stageOffsetMs','beamShader')})
    def motion(mode,spin,players):
        return a.check('dance',f'stageMotion={mode} spin={str(spin).lower()} playerMotion={str(players).lower()}')
    def bounce_only(tag):
        frames=result[tag]=[]
        for i in range(14):
            f=pose_data(a.do('dance'))
            assert f['playerYaw']==0 and f['viewYaw']==0 and abs(f['playerHeight']-f['mobHeight'])<.0001,f
            frames.append(f)
            if len(frames)>=5 and any(abs(v['mobYaw'])>10 for v in frames) and any(v['mobHeight']<.8 for v in frames):
                return
        raise AssertionError(frames)
    pack=['--pack'] if os.getenv('CV_STAGE_PACK') else []
    ysm=os.getenv('CV_STAGE_YSM')
    if os.getenv('CV_VITRAIL_PACK'):
        from stage_optics import setup_vitrail
        setup_vitrail(client,bool(pack))
    if os.getenv('CV_IRIS_PACK'):
        from stage_optics import setup_iris
        setup_iris(client)
        if pack:
            # launch.py supplies exactly the instance's version of Sodium.
            for copy in (client/'mods').glob('*sodium-fabric-*.jar'): copy.unlink()
    if ysm:
        stage_model(client)
        if not pack:
            (client/'mods').mkdir(exist_ok=True)
            src=Path(ysm)
            shutil.copyfile(src,client/'mods'/src.name)
    with Instance(name,'server',*args,*pack,port=o.port).ready() as s,Instance(name+'a','client',*args,*pack,
            '--user','VinylTest','--connect','--kick','--height','960' if not pack else '800','--jade',port=o.port) as a,ExitStack() as cleanup:
        if pack:
            a.ready()
            a.continue_pack_announcements()
        a.ready(True)
        if pack:
            # The pack's cache threads must also retire after a test assertion.
            def disconnect_pack():
                a.do('clear','leave')
                a.check('session','connected=false .*audio=0 preview=false')
                a.do('wait 2','retirebaritone')
            cleanup.callback(disconnect_pack)
        from stage_optics import backend_used
        result['backend']=backend_used(a)
        if pack:
            result['mods']=dict(re.findall(r'- (jade|dynamic_fps|zstdnet|sounds|meshelium|sodium|iris|vitrail|fabric-api|modmenu|jei|ftbquests|openysm[^ ]*) (\S+)',a.read()))
            a.do('focus','clear','wait 1')
            for _ in range(3):
                if 'MesheliumPopupScreen' not in a.do('screen'):break
                a.do('press 256','wait .7')
            a.check('window','focused=true .*paused=false screen=none',timeout=15)
        a.do('focus','clear','mouse 4 4','slot 8')
        if ysm: result['model']=a.check('stageModel','avatar=.*StageDancer ready=true',timeout=20)
        s.console('time set midnight\nweather clear\ngamerule advance_time false\ngamerule send_command_feedback false\ngamerule spawn_mobs false')
        s.do('display silent')
        s.console('tp VinylTest .5 -60 -8.5 0 -8\nfill -12 -61 -12 12 -50 12 polished_deepslate hollow\nfill -11 -61 -11 11 -61 11 smooth_stone\nfill -11 -60 -11 11 -51 11 air')
        for x in (-9,-6,-3,0,3,6,9):
            s.console(f'fill {x} -60 11 {x} -51 11 blackstone\nsetblock {x} -59 11 ochre_froglight')
        s.console('fill -10 -60 8 10 -60 10 polished_blackstone\nfill -8 -59 10 8 -59 10 oxidized_copper')
        # The initial chunks can already contain animals before spawn_mobs is set.
        s.console('kill @e[type=!minecraft:player,x=0,y=-60,z=0,distance=..80]')
        # Compare exhibits spawned directly on the floor (no landing packet)
        # to regular sheep falling onto the same blocks.
        for x in (-5,-3,-1):
            s.console(f'summon sheep {x+.5} -60 4.5 {{NoAI:1b,Silent:1b,PersistenceRequired:1b,Rotation:[180f,0f]}}')
        for x in (1,3,5):
            s.console(f'summon sheep {x+.5} -58.75 4.5 {{Silent:1b,PersistenceRequired:1b,Rotation:[180f,0f],'
                      'attributes:[{id:"minecraft:movement_speed",base:0.0}]}')
        lamps=['-6:-51:3:DOWN:77','-2:-51:3:DOWN:77','2:-51:3:DOWN:77','6:-51:3:DOWN:77',
               '-8:-54:10:NORTH:77','8:-54:10:NORTH:77','-8:-60:0:UP:77','8:-60:0:UP:77']
        s.do('lights '+' '.join(lamps))
        s.check('lamp -6 -51 3','run=0 .*light=0')
        s.do('array 0:-59:9:1:c:77:140000:master')
        s.check('lamp -6 -51 3','run=[1-9].*light=5')
        a.check('mix',r'tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=20)
        dance('live',1,8,1)
        motion('FOLLOW',False,True)
        if ysm:
            frames=result['hud']=[]
            # Vary the spacing so slow software rendering cannot alias the 2 Hz probe.
            for i in range(22):
                label='doll-'+str(i)
                a.shot(label,[.01,.07,.15][i%3])
                frames.append(doll_pixels(client/'screenshots'/(label+'.png')))
                heights=[v['height'] for v in frames]
                eyes=[v['eyeX'] for v in frames]
                if len(frames)>=8 and min(heights)<72 and max(heights)>99 and min(eyes)<56 and max(eyes)>64: break
            else: raise AssertionError(frames)
            feet=[v['foot'] for v in frames]
            assert max(feet)-min(feet)<=5,frames
            ok('OpenYSM HUD mannequin visibly sways, compresses and rebounds with stable feet')
        a.do('hud')
        time.sleep(1.7)
        shots('stage-',6)
        if os.getenv('CV_IRIS_PACK'):
            result['shader']=a.check('lightsView','光影包 · 体积散射')
        if result['backend']['api']=='Vulkan':
            result['shader']=a.check('lightsView','Vulkan · 体积散射')
            if os.getenv('CV_VITRAIL_PACK'):
                src=Path(os.environ['CV_SHADER_ZIP'])
                result['shaderPack']=src.name
                assert 'Drawing '+src.stem+' from ' in a.read()
                assert 'This pack stopped drawing after an error' not in a.read()
                ok('Vitrail draws '+src.name+' and CloudVinyl volumes on Vulkan')
        samples=result['poses']=[]
        for i in range(24):
            samples.append(a.do('dance'))
            f=pose_data(samples[-1])
            assert f['mobYaw']==f['playerYaw'] and f['viewYaw']==0,f
            if len(samples)<12: continue
            motion_data=[pose_data(v) for v in samples]
            angles=[v['mobYaw'] for v in motion_data]
            if (min(angles)<-23 and max(angles)>23 and min(v['mobHeight'] for v in motion_data)<.7 and
                 max(v['mobHeight'] for v in motion_data)>1.035 and max(abs(v['camera']) for v in motion_data)>.07):
                break
            time.sleep(.04*(i%3))
        else: raise AssertionError(samples)
        ok('Default sway goes both ways and stays in phase for the player and sheep without rotating the view')
        ok('One decoder drives eight lamps, actors compress and rebound, first-person camera moves')
        if not pack:
            result['grounded']=[a.check('dance',r'actors=7\b')]
            for block,n in [('air',4),('smooth_stone',7)]:
                s.console('fill -5 -61 4 -1 -61 4 '+block)
                result['grounded'].append(a.check('dance',rf'actors={n}\b'))
            ok('Three stationary exhibits stop and resume on floor removal and replacement, while landed sheep keep dancing')
        a.do('menu')
        key('stageSettings')
        key('danceMotion.SWAY')
        motion('SWAY',False,True)
        key('danceMotion.SPIN')
        key('stageEarlier')
        key('return')
        a.do('clear')
        saved('SPIN',True,-10)
        motion('SPIN',True,True)
        frames=result['spin']=[]
        travel=0
        for i in range(44):
            f=pose_data(a.do('dance'))
            assert f['mobYaw']==f['playerYaw'] and f['viewYaw']==0,f
            if frames:
                step=(f['mobYaw']-frames[-1]['mobYaw'])%360
                assert step<180,(frames[-1],f)
                travel+=step
            frames.append(f)
            if travel>365: break
        assert travel>365,frames
        ok('One complete forward rotation crosses 360 degrees without reversing or turning the first-person view')
        a.do('menu')
        key('stageSettings')
        key('playerMotion')
        key('stageReset')
        key('stageLater')
        key('return')
        a.do('clear')
        saved('SPIN',False,10)
        motion('SPIN',True,False)
        bounce_only('localPlayerOff')
        a.do('menu')
        key('stageSettings')
        key('playerMotion')
        key('stageReset')
        key('danceMotion.FOLLOW')
        key('return')
        a.do('clear')
        saved('FOLLOW',True,0)
        motion('FOLLOW',False,True)
        ok('Local mode, player participation and ±10 ms calibration persist and restore independently')
        a.do('third true')
        shots('stage-third-',3)
        assert 'camera=0.0' in a.do('dance')
        if ysm:
            s.console('tp VinylTest .5 -60 -3.5 0 10')
            s.console('setblock 0 -61 -4 sea_lantern')
            a.do('wait 1')
            shots('avatar-',12)
            a.check('stageModel','avatar=.*StageDancer ready=true')
            ok('OpenYSM loaded the local test avatar during third-person playback')
        a.do('third false')
        s.console('tp VinylTest .5 -60 -3 0 3')
        shots('stage-near-',4)
        s.console('tp VinylTest 1.5 -60 0 0 27\nsetblock 1 -60 2 cloudvinyl:spotlight[facing=up]')
        a.do('hud','wait .55')
        result['jade']=a.check('jade','jade lamp=1 .*在调谐台')
        a.shot('lamp')
        s.do('lights 1:-60:2:UP:77')
        a.do('use 1','wait .3','use 1')
        s.check('lamp 1 -60 2','mode=FIXED light=5')
        result['activeJade']=a.check('jade','jade lamp=1 .*演出中.*定向.*半径 32 格')
        a.shot('lamp-jade')
        a.do('hud')
        s.console('gamemode spectator VinylTest\ntp VinylTest 1.5 -53 2.5 0 90')
        a.shot('beam-facing')
        s.console('tp VinylTest -3.5 -60 -2.0 -47 -17')
        s.wait('Teleported VinylTest to -3.500000, -60.000000, -2.000000')
        s.console('gamemode survival VinylTest')
        a.shot('beam-side',.9)
        a.do('hud')
        s.console('fill -1 -56 0 3 -56 4 smooth_stone')
        s.console('tp VinylTest 1.5 -60 -2.5 0 -13')
        a.do('hud')
        a.shot('lamp-block')
        ok('Six-way fixture cycles modes and a solid ceiling intercepts the fixed light')
        a.do('hud','command cloudvinyl')
        key('policy');key('equipment')
        a.shot('equipment')
        if not pack:
            assert {'rangeUp','rangeDown','lightUp','lightDown','return'}<=bounds(a,640,480).keys()
            a.do('tap rangeUp','scale 3','mouse 2 2')
            a.check('fieldvalue 0','field=33 ')
            assert {'rangeUp','rangeDown','spotlightRange'}<=bounds(a,427,320).keys()
            a.check('config','"spotlightRange":32,')
            a.shot('equipment-three')
            a.do('tap rangeDown','tap rangeLabel','scale 4','mouse 2 2')
            a.check('fieldvalue 0','field=32 focused=true')
            controls=bounds(a,320,240)
            assert {'spinDancers','spotlightRecipe','unsealerRecipe','rangeUp','rangeDown'}<=controls.keys()
            for step in ('Up','Down'):
                assert controls['light'+step][0]==controls['range'+step][0]
            a.shot('equipment-compact')
            x,y,w,h=controls['rangeDown']
            wheel=f"scroll {(x+w+controls['rangeUp'][0])//2} {y+h//2} "
            for delta,n in [(.25,32),(.75,33),(-1,32)]:
                a.check(wheel+str(delta),'scrolled=true')
                a.check('fieldvalue 0',f'field={n} focused=true')
            a.check('config','"spotlightRange":32,')
            a.do('field 0 1280','press 83 2')
            a.check('notice','请输入 1 至 128 的整数')
            a.check('fieldvalue 0','field=1280 focused=true')
            a.do('field 0 32','press 265 1','press 264','tap return')
            a.check('notice','覆盖半径尚未保存')
            a.check('fieldvalue 0','field=41 ')
            a.do('tap spotlightRecipe','tap close')
            a.check('screen','EquipmentScreen')
            a.check('fieldvalue 0','field=41 ')
            a.check('config','"spotlightRange":32,')
            a.do('tap return')
            a.check('screen','EquipmentScreen')
            a.check('notice','覆盖半径尚未保存')
            a.do('tap undoRange')
            a.check('fieldvalue 0','field=32 ')
        key('spinDancers')
        motion('FOLLOW',True,True)
        key('playerMotion')
        motion('FOLLOW',True,False)
        bounce_only('serverPlayerOff')
        policy=json.loads((d/'config/cloudvinyl/server.json').read_text())
        assert policy['spinDancers'] and not policy['playerMotion']
        key('playerMotion')
        motion('FOLLOW',True,True)
        key('spinDancers')
        motion('FOLLOW',False,True)
        if not pack: a.do('scale 2','mouse 2 2')
        ok('Live OP defaults and player permission are applied, saved and restored during playback')
        key('lightDown')
        s.check('lamp 1 -60 2','mode=FIXED light=4')
        key('lightUp')
        s.check('lamp 1 -60 2','mode=FIXED light=5')
        a.do('request spotlightBrightness 0 0','wait .4')
        s.check('lamp 1 -60 2',r'run=[1-9].*mode=FIXED light=0')
        dance('dark_body',1,9,1)
        a.do('request spotlightBrightness 0 5','wait .4')
        ok('Lamp body light adjustable 5 to 4 to 5 to 0 without stopping the moving beam')
        a.do('field 0 3')
        key('spotlightRange')
        a.check('config','"spotlightRange":3,')
        a.do('clear')
        time.sleep(.6)
        assert all('pose=null' in a.do('dance') for _ in range(5))
        a.do('request spotlightRange 0 32','wait .4','request dancing 0','wait .4')
        a.check('config','"spotlightRange":32,')
        assert all('pose=null' in a.do('dance') for _ in range(3))
        s.check('lamp 1 -60 2','mode=FIXED light=5')
        a.do('request dancing 0','wait .4','request spotlights 0')
        s.check('lamp 1 -60 2','light=0')
        dance('disabled',0,0,0)
        a.do('request spotlights 0','wait .45')
        dance('enabled',1,9,1)
        ok('Jade displays 32 blocks by default. Live radius changes to 3 and back to 32, dancing and lights switch independently')
        s.do('array 2:-59:9:2:c:77:120000:master')
        a.check('mix',r'tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0 counts=\{900002=1\}',timeout=12)
        dance('replaced',1,9,1)
        result['requests']=http(a)
        s.do('array 2:-59:9')
        dance('stop',0,0,0)
        s.check('lamp 1 -60 2','light=0')
        ok('Replacement master changes the music and removal clears the stage')
        a.do('menu')
        key('stageSettings')
        a.do('mouse 2 2')
        a.shot('stage-settings')
        if not pack:
            a.do('scale 4','mouse 2 2')
            a.check('screen','size=320x240')
            a.shot('stage-compact')
            for target in ('beamShader','beamShader','danceMotion.SWAY','danceMotion.SPIN','danceMotion.FOLLOW','playerMotion','playerMotion',
                           'stageEarlier','stageLater','stageReset'):
                key(target)
            a.do('scale 2','mouse 2 2')
            ok('Motion, participation and beat controls are reachable at the 320 by 240 GUI minimum')
        key('beamShader')
        a.check('lightsView','分层雾光')
        key('beamShader')
        key('return')
        saved('FOLLOW',True,0)
        a.do('clear')
    if os.getenv('CV_IRIS_PACK'):
        assert 'Using shaderpack:' in a.read()
        assert '射灯与光影合成失败' not in a.read()
        assert 'Missing program cloudvinyl:' not in a.read()
        result['shaderPack']=Path(os.environ.get('CV_SHADER_ZIP','StageTest')).name
    (WORK/(name+'.json')).write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')
if __name__=='__main__':run(options())
