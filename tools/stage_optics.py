"""Inspect a single fixture and a crowded floor in a private test world."""
import os, json, re, shutil, time, statistics
from pathlib import Path
from multiplayer import options, profile
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from artifacts import PROBE
from renditions import http

def setup_vitrail(client,full=False):
    """Use an isolated Vitrail + Sodium setup, not the user's options or world."""
    src=Path(os.environ['CV_VITRAIL_PACK'])
    assert not os.getenv('CV_IRIS_PACK') and os.getenv('CV_GRAPHICS_API')=='vulkan'
    if not full:
        (client/'mods').mkdir(exist_ok=True)
        for pattern in ('*vitrail-*.jar','*sodium-fabric-*.jar'):
            jar,=src.glob(pattern)
            shutil.copyfile(jar,client/'mods'/jar.name)
    pack=Path(os.environ['CV_SHADER_ZIP'])
    assert pack.is_file() and pack.suffix=='.zip'
    (client/'shaderpacks').mkdir()
    shutil.copyfile(pack,client/'shaderpacks'/pack.name)
    (client/'vitrail').mkdir()
    (client/'vitrail/pack.txt').write_text('pack='+pack.name+'\nenabled=true\n')

def setup_iris(client):
    """Supply only local mods plus an original, minimal pass-through test pack."""
    path=Path(os.environ['CV_IRIS_PACK'])
    mods=client/'mods'
    mods.mkdir()
    for pattern in ('*iris-fabric-*.jar','*sodium-fabric-*.jar'):
        src,=path.glob(pattern)
        shutil.copyfile(src,mods/src.name)
    external=os.getenv('CV_SHADER_ZIP')
    if external:
        src=Path(external)
        assert src.is_file() and src.suffix=='.zip'
        (client/'shaderpacks').mkdir()
        shutil.copyfile(src,client/'shaderpacks'/src.name)
        (client/'config').mkdir()
        (client/'config/iris.properties').write_text('enableShaders=true\nshaderPack='+src.name+'\n')
        return
    pack=client/'shaderpacks'/'StageTest'/'shaders'
    pack.mkdir(parents=True)
    (pack/'gbuffers_terrain.vsh').write_text("""#version 120
varying vec2 coord;
varying vec2 light;
varying vec4 tint;
void main() {
    gl_Position = ftransform();
    coord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
    light = (gl_TextureMatrix[1] * gl_MultiTexCoord1).xy;
    tint = gl_Color;
}
""")
    (pack/'gbuffers_terrain.fsh').write_text("""#version 120
uniform sampler2D gtexture;
uniform sampler2D lightmap;
varying vec2 coord;
varying vec2 light;
varying vec4 tint;
void main() {
    gl_FragData[0] = texture2D(gtexture,coord) * tint * max(texture2D(lightmap,light),vec4(.14));
}
""")
    (pack/'final.vsh').write_text("""#version 120
varying vec2 coord;
void main() {
    gl_Position = ftransform();
    coord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
}
""")
    (pack/'final.fsh').write_text("""#version 120
varying vec2 coord;
uniform sampler2D colortex0;
void main() {
    gl_FragColor = vec4(texture2D(colortex0, coord).rgb * vec3(0.98, 0.99, 1.0), 1.0);
}
""")
    if os.getenv('CV_IRIS_SHADOW'):
        (pack/'shadow.vsh').write_text("""#version 120
const int shadowMapResolution = 512;
const float shadowDistance = 40.0;
void main() {
    gl_Position = ftransform();
}
""")
        (pack/'shadow.fsh').write_text("""#version 120
void main() { gl_FragData[0] = vec4(1.0); }
""")
        (pack/'shaders.properties').write_text('shadowEnabled=true\nshadowBlockEntities=true\n')
    (client/'config').mkdir()
    (client/'config/iris.properties').write_text('enableShaders=true\nshaderPack=StageTest\n')

def backend_used(client):
    """Do not count the game's automatic OpenGL fallback as a Vulkan pass."""
    match=re.search(r'Using graphics backend ([^,]+), using drivers: ([^\r\n]+)',client.read())
    assert match,'Missing graphics backend in game log'
    driver=match.group(1)
    requested=os.getenv('CV_GRAPHICS_API')
    if requested:
        assert driver.lower()==requested.lower(),f'Requested {requested}, actual {driver}'
    return dict(api=driver,driver=match.group(2))

def beam_pixels(client,label,y=365,x=640):
    # Catch the case where a pipeline compiles but the external composite
    # silently replaces its color. Average a 12px patch to tolerate dithering.
    from PIL import Image,ImageStat
    with Image.open(client/'screenshots'/(label+'.png')) as image:
        mean=ImageStat.Stat(image.crop((x-6,y-6,x+6,y+6))).mean[:3]
        return round(max(mean)-min(mean),1)

def run(o):
    name=o.prefix+'optics'
    world=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,world/'eula.txt')
    (world/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    args=['--fixture','--stage','duo']
    client=fresh(name+'a')
    if os.getenv('CV_IRIS_PACK'): setup_iris(client)
    if os.getenv('CV_VITRAIL_PACK'): setup_vitrail(client)
    result=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),checks=[],render={})
    def ok(text):
        result['checks'].append(text)
        print('PASS',text,flush=True)
    with Instance(name,'server',*args,port=o.port).ready() as s,Instance(name+'a','client',*args,
            '--user','VinylTest','--connect','--kick','--height','800',port=o.port).ready(True) as a:
        result['backend']=backend_used(a)
        if os.getenv('CV_VITRAIL_PACK'):
            pack=Path(os.environ['CV_SHADER_ZIP'])
            a.wait('Drawing '+re.escape(pack.stem)+' from .* for minecraft:overworld',timeout=45)
            result['pack']=dict(name=pack.name,sha256=digest(pack))
            result['mods']=dict(re.findall(r'- (vitrail|sodium) (\S+)',a.read()))
            ok('Vitrail loads the external shader pack on Vulkan')
        a.do('focus','clear','mouse 4 4','slot 8','hud')
        s.console('time set midnight\nweather clear\ngamerule advance_time false\ngamerule send_command_feedback false\ngamerule spawn_mobs false')
        s.do('display silent')
        s.console('gamemode spectator VinylTest\ntp VinylTest .5 -58 -9.5 0 -10')
        s.console('fill -12 -61 -12 12 -48 12 polished_deepslate hollow\nfill -11 -61 -11 11 -61 11 smooth_stone\nfill -11 -60 -11 11 -49 11 air')
        s.do('lights 0:-49:1:DOWN:77')
        s.console('data merge block 0 -49 1 {motion:2}')
        s.do('array 0:-60:-10:1:c:77:162000:masterloop')
        s.check('lamp 0 -49 1','mode=FIXED light=5')
        a.check('mix',r'tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=20)
        a.do('lightsView true true true','wait 1')
        first=a.check('lightsView',r'visible=1 .*faces=25 depth=11\.')
        result['flat']=first
        if result['backend']['api']=='Vulkan':
            assert 'Vulkan · 体积散射' in first and '射灯已启用单次绘制的体积散射 · Vulkan' in a.read()
        assert '射灯已启用透视投影 · '+result['backend']['api'] in a.read()
        ok('The volume and ground projection shaders are both active on '+result['backend']['api'])
        # Allow real chunk remeshing and shader composite passes to finish
        # on low-frame-rate software devices as well as a desktop GPU.
        fps=max(1,int(re.search(r'fps=(\d+)',first)[1]))
        def settled(label,seconds=.6):
            a.shot(label,max(seconds,7/fps))
        def view(label,pos):
            s.console('tp VinylTest '+pos)
            settled(label)
        view('front','.5 -58 -9.5 0 -10')
        view('low','.5 -61 -4.5 0 -15')
        view('oblique','-3.5 -58 -3.5 -41 -20')
        view('near','.5 -58 -1.5 0 -25')
        view('facing','.5 -60 1.5 0 -90')
        view('axis-edge','.5 -60 -.15 0 -79')
        view('footprint','.5 -55 -1.5 0 65')
        s.console('fill -4 -60 2 4 -55 2 smooth_stone')
        view('corner','.5 -58 -4.5 0 18')
        result['corner']=a.do('lightsView')
        assert re.search(r'tiles=[1-9]',result['corner']),result['corner']
        if os.getenv('CV_IRIS_PACK'):
            assert '光影包 · 体积散射' in result['corner']
            assert '射灯已启用单次绘制' in a.read()
            external=os.getenv('CV_SHADER_ZIP')
            if external:
                zipfile=Path(external)
                assert 'Using shaderpack: '+zipfile.name in a.read()
                result['pack']=dict(name=zipfile.name,sha256=digest(zipfile))
            result['mods']=dict(re.findall(r'- (iris|sodium) (\S+)',a.read()))
            ok('Iris with a real external test pack uses the built-in volumetric shader')
        else:
            assert '射灯已启用单次绘制' in a.read()
            assert '着色器不可用' not in result['corner']
        if os.getenv('CV_STAGE_RELOAD'):
            pack=client/'resourcepacks'/'StageError'
            root=pack/'assets/cloudvinyl/shaders/core'
            root.mkdir(parents=True)
            (pack/'pack.mcmeta').write_text(json.dumps({'pack':{'description':'Intentional invalid lamp shader',
                    'min_format':[88,0],'max_format':[88,0]}}))
            (root/'airlight.fsh').write_text('#version 330\nvoid main() { badSyntaxHere(); }\n')
            a.do('stagePack bad')
            a.wait('stageReload=true ok=true',timeout=45)
            a.check('overlay','overlay=null',timeout=20)
            a.check('lightsView','着色器不可用 · 已回退',timeout=10)
            a.shot('fallback')
            a.do('stagePack good')
            a.wait('stageReload=false ok=true',timeout=45)
            a.check('overlay','overlay=null',timeout=20)
            a.check('lightsView','体积散射',timeout=10)
            assert a.read().count('射灯已启用单次绘制')>=2
            assert a.read().count('射灯已启用透视投影')>=2
            a.shot('recovered')
            ok('A deliberately invalid lamp fragment shader falls back and recovers on live resource reload')
        a.do('lightsView true true false')
        a.shot('compatible-corner')
        result['compatible']=a.check('lightsView','分层雾光')
        s.console('fill -4 -60 2 4 -55 2 air')
        view('compatible','.5 -58 -9.5 0 -10')
        assert beam_pixels(client,'compatible')>10
        ok('Layered compatibility mode remains visible on '+result['backend']['api'])
        a.do('lightsView true true true')
        s.console('fill -4 -56 -2 4 -56 4 glass')
        a.check('lightsView',r'visible=1 .*faces=25 depth=11\.')
        view('glass','.5 -58 -9.5 0 -10')
        s.console('fill -4 -56 -2 4 -56 4 polished_deepslate')
        a.check('lightsView',r'visible=1 .*faces=25 depth=6\.')
        settled('opaque')
        s.console('fill -4 -56 -2 4 -56 4 air')
        a.check('lightsView',r'visible=1 .*faces=25 depth=11\.')
        ok('A real light hits the floor through glass, stops at stone and recovers after removal')
        s.console('fill -6 -60 -4 6 -49 -4 polished_deepslate')
        settled('occluded',.85)
        s.console('fill -6 -60 -4 6 -49 -4 air')
        settled('visible',.85)
        samples=result['colors']={key:beam_pixels(client,key,y) for key,y in
            [('front',365),('glass',560),('opaque',560),('occluded',365),('visible',365)]}
        print('Actual beam chroma',samples,flush=True)
        assert all(samples[k]>10 for k in ('front','visible','glass')),samples
        assert all(samples[k]<5 for k in ('opaque','occluded')),samples
        radial=result['falloff']=[beam_pixels(client,'front',670,x) for x in (640,685,720,745)]
        assert radial[0]>24 and radial[0]*.55>radial[2] and radial[0]*.24>radial[3],radial
        ok('Projected light fades towards the rim, including under an external beacon override')
        ok('Screenshot pixels show volume through glass, no shaft behind a foreground wall')
        if os.getenv('CV_IRIS_PACK'):
            for mode in ('false','true'):
                a.do('irisToggle '+mode,'wait 1')
                a.check('lightsView','光影包 · 体积散射' if mode=='true' else '光锥体积散射',timeout=15)
                settled('toggle-'+mode,1.3)
                assert beam_pixels(client,'toggle-'+mode)>10
            assert 'Missing program cloudvinyl:' not in a.read()
            ok('Toggling Iris off and back on retains a visible beam and no missing pipeline')
        # All 64 lights are within the view distance. A single frame cannot
        # contain all 1600 detailed rays even at the desktop setting.
        s.console('setblock 0 -49 1 air')
        lights=[f'{x}:-49:{z}:DOWN:77' for x in range(-7,8,2) for z in range(-7,8,2)]
        s.do('lights '+' '.join(lights))
        s.console('tp VinylTest .5 -59 -10.0 0 -17')
        # Remove passive mobs generated with the test world before counting the 64 fixtures.
        s.console('kill @e[type=!minecraft:player,x=0,y=-60,z=0,distance=..80]')
        s.console('\n'.join(f'summon sheep {x+.5} -60 {z+.5} {{NoAI:1b,Silent:1b,PersistenceRequired:1b}}'
                            for x in range(-7,8,2) for z in range(-7,8,2)))
        result['actors']=a.check('dance',r'groups=1 lamps=64 audio=1 actors=64\b',timeout=18)
        modes=['off','compatible','analytic','analytic-repeat','compatible-repeat'] if os.getenv('CV_BENCH') else ['off','analytic']
        for mode in modes:
            lights=mode!='off'
            shader=mode.startswith('analytic')
            a.do('lightsView '+str(lights).lower()+' false '+str(shader).lower(),'wait 3')
            a.check('lightsView','visible=64 ' if lights else 'visible=0 ',timeout=12)
            a.shot('crowd-'+mode)
            rows=[a.do('lightsView') for i in range(14)]
            samples=[{k:int(v) for k,v in re.findall(r'(lights|visible|age|fps|frameNs)=(\d+)',r)} for r in rows]
            assert all(t['visible']==(64 if lights else 0) for t in samples),rows
            assert max(t['age'] for t in samples)<2500
            result['render'][mode]=dict(samples=samples,
                 fpsMedian=statistics.median(t['fps'] for t in samples),
                 sampleMeanMs=statistics.mean(t['frameNs'] for t in samples)/1e6,
                 sampleMedianMs=statistics.median(t['frameNs'] for t in samples)/1e6,
                 oldestMs=max(t['age'] for t in samples))
        assert '射灯与光影合成失败' not in a.read()
        assert '地面光照叠加不可用' not in a.read()
        assert '射灯绘制缓冲区不可用' not in a.read()
        assert 'This pack stopped drawing after an error' not in a.read()
        result['requests']=http(a)
        assert result['requests'].get('/signal/900001')==1
        ok('64 lamps and 64 grounded entities use one feed, all lamps receive updates under a shared budget')
    (WORK/(name+'.json')).write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')

if __name__=='__main__':run(options())
