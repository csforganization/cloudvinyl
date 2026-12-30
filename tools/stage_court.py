"""Regression for missing wedges at the throw limit and over recessed tiles.

Run like stage_optics.py. Vanilla stone bricks are always covered. Set
CV_COURT_BALLSPORTS=1 for the blue floor from a local Rhythm of the Racket jar,
CV_COURT_SODIUM=1 for Vitrail + Sodium without a pack, or use the pack variables
from stage_transparency.py. CV_IMPROVED_TRANSPARENCY=1 checks split depth.
No downloaded assets, screenshots or test worlds are needed as input.
"""
import json, math, os, re, shutil
from pathlib import Path
import numpy as np
from PIL import Image
from multiplayer import options, profile
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from artifacts import PROBE
from stage_optics import backend_used, setup_iris, setup_vitrail
from renditions import http


def measure(shots, tag, style):
    """Subtract unlit controls before testing continuity, brightness and depth."""
    def image(tile, mode):
        with Image.open(shots/f'{tag}-{tile}-{mode}.png') as im:
            assert im.size == (1280, 800)
            return np.array(im.crop((500, 315, 780, 480)).convert('RGB'), np.float32)

    background = image('flat', 'off')
    opened = image('pit', 'off')
    flat = (image('flat', style)-background).max(axis=2)
    pit = (image('pit', style)-opened).max(axis=2)
    # Find the real recess in the unlit controls. Limit the search to the
    # expected centre so movement elsewhere cannot silently enlarge the mask.
    yy, xx = np.indices(flat.shape)
    fixed = '-gap-' in tag
    y, x = np.nonzero((np.abs(background-opened).max(axis=2)>14) &
                      (np.abs(xx-140)<42) & (np.abs(yy-85)<32))
    assert len(x)>80, (tag, 'No change at the expected opening')
    if fixed:
        # One block right of the axis, inside the 25-ray inner ring. None
        # of the rays see this hole. The volume still contributes haze here.
        inside = (np.abs(xx-140)<=12) & (np.abs(yy-85)<=12)
        outside = (np.abs(xx-140)>30) | (np.abs(yy-85)>30)
    else:
        assert 24<=np.ptp(x)<=44 and 9<=np.ptp(y)<=44, (tag, np.ptp(x), np.ptp(y))
        outside = (xx<x.min()-4) | (xx>x.max()+4) | (yy<y.min()-4) | (yy>y.max()+4)
        inside = (xx>=x.min()+4) & (xx<=x.max()-4) & (yy>=y.min()+4) & (yy<=y.max()-4)
    # Keep the raw worst case, and measure *persistent* edges separately.
    # Temporal jitter of a pack moves isolated brick details by a pixel.
    # A real wedge retains its long sharp edge after a 3 by 3 median.
    def median3(image):
        return np.median(np.lib.stride_tricks.sliding_window_view(image, (3,3)), axis=(2,3))
    smooth = median3(flat)
    jumps = [np.abs(np.diff(smooth, axis=m)) for m in (0,1)]
    delta = (flat-pit)[outside]
    sustained = (smooth-median3(pit))[outside[1:-1,1:-1]]
    return dict(flatP90=round(float(np.quantile(flat, .9)), 2),
                maxEdge=max(int(np.abs(np.diff(flat, axis=m)).max()) for m in (0,1)),
                edgesOver9=sum(int((j>9).sum()) for j in jumps),
                outsideLossOver9=int((sustained>9).sum()),
                outsideMeanChange=round(float(np.abs(delta).mean()), 3),
                centreFlat=round(float(flat[inside].mean()), 2),
                centrePit=round(float(pit[inside].mean()), 2))


def verify(tag, stats):
    assert stats['flatP90']>24 and stats['centreFlat']>30, (tag, 'Dark floor', stats)
    assert stats['centreFlat']-stats['centrePit']>24, (tag, 'Light over a void', stats)
    if '-gap-' in tag:
        # Here the camera looks down the bright volume, so the haze itself
        # varies slightly with scene depth. Test that the decal vanishes
        # inside the hole while retaining the light on the surrounding floor.
        assert stats['outsideMeanChange']<5, (tag, stats)
        return
    # A missing wedge leaves hundreds of sharp edges and thousands of
    # dimmer pixels outside the actual hole. Allow small rounding changes.
    assert stats['maxEdge']<24 and stats['edgesOver9']<20 and stats['outsideLossOver9']<80, (tag, stats)
    assert stats['outsideMeanChange']<2.5, (tag, stats)


def run(o):
    name = o.prefix+'court'
    d, a = fresh(name), fresh(name+'a')
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file, d/'eula.txt')
    (d/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    report = dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
                  frames={}, measurements={})
    if os.getenv('CV_IRIS_PACK'): setup_iris(a)
    if os.getenv('CV_VITRAIL_PACK'): setup_vitrail(a)
    if os.getenv('CV_COURT_SODIUM')=='1':
        assert not os.getenv('CV_IRIS_PACK') and not os.getenv('CV_VITRAIL_PACK')
        (a/'mods').mkdir(exist_ok=True)
        for pattern in ('*sodium-fabric-*.jar','*vitrail-*.jar'):
            file, = (Path(os.environ['CV_INSTANCE'])/'mods').glob(pattern)
            shutil.copyfile(file, a/'mods'/file.name)
    floors = [('bricks','stone_bricks')]
    if os.getenv('CV_COURT_BALLSPORTS')=='1':
        ball, = (Path(os.environ['CV_INSTANCE'])/'mods').glob('*Rhythm-of-the-Racket-*.jar')
        for folder in (a,d):
            (folder/'mods').mkdir(exist_ok=True)
            shutil.copyfile(ball, folder/'mods'/ball.name)
        floors.insert(0, ('court','ballsports:blue_court_floor'))
    args = ['--fixture','--stage','duo']
    with Instance(name,'server',*args,port=o.port).ready() as s, Instance(name+'a','client',*args,
            '--user','VinylTest','--connect','--kick','--height','800',port=o.port).ready(True) as c:
        report['backend'] = backend_used(c)
        if os.getenv('CV_SHADER_ZIP'):
            pack = Path(os.environ['CV_SHADER_ZIP'])
            c.wait('Drawing '+re.escape(pack.stem)+' from .* for minecraft:overworld' if os.getenv('CV_VITRAIL_PACK')
                   else 'Using shaderpack: '+re.escape(pack.name),timeout=45)
            report['pack'] = dict(name=pack.name,sha256=digest(pack))
        report['mods'] = dict(re.findall(r'- (vitrail|sodium|iris|ballsports(?:-liequan)?) (\S+)',c.read()))
        c.do('focus','clear','mouse 4 4','slot 8','hud')
        report['improvedTransparency'] = os.getenv('CV_IMPROVED_TRANSPARENCY')=='1'
        if report['improvedTransparency']:
            c.do('stageTransparency true','wait 1')
            c.check('stageTransparency','improved=true active=true')
        s.console('time set midnight\nweather clear\ngamerule advance_time false\ngamerule spawn_mobs false\ngamerule send_command_feedback false')
        # Remove mobs already spawned before the fixture disabled spawning.
        s.console('kill @e[type=!minecraft:player,x=0,y=-60,z=0,distance=..80]')
        s.do('display silent')
        s.console('gamemode spectator VinylTest\ntp VinylTest 0 -51 0 0 45\nfill -32 -60 -21 32 -55 32 air')
        # The test clock looks up the playback session at this position.
        # Keep the high shelves from the fixture to exercise grazing blockers.
        s.do('lights 0:-49:1:UP:77')
        s.do('array 0:-60:-12:1:c:77:162000:masterloop')
        c.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=25)
        line = c.check('lightsView',r'visible=1 .*体积散射',timeout=15)
        fps = max(1, int(re.search(r'fps=(\d+)',line)[1]))
        delay = max(.5, 5/fps)

        def capture(tag, block, x, z, fixed=False):
            for tile in ('flat','pit'):
                if tile=='pit': s.console(f'setblock {x} -61 {z} air')
                for style in ('off','analytic','layered'):
                    label = f'{tag}-{tile}-{style}'
                    c.do('lightsView '+('false' if style=='off' else 'true')+' false '+('false' if style=='layered' else 'true'))
                    match = 'visible=0 ' if style=='off' else (
                        (r'visible=1 .*faces=25 depth=22\..*tiles=0 ' if fixed else r'visible=2 ') +
                        '.*'+('体积散射' if style=='analytic' else '分层雾光'))
                    line = c.check('lightsView',match,timeout=16)
                    c.shot(label,delay)
                    report['frames'][label] = dict(sha256=digest(a/'screenshots'/(label+'.png')),diagnostic=line)
            s.console(f'setblock {x} -61 {z} {block}')
            for style in ('analytic','layered'):
                key = tag+'-'+style
                row = measure(a/'screenshots',tag,style)
                print('MEASURE',key,row,flush=True)
                report['measurements'][key] = row

        for mat,block in floors:
            s.console(f'fill -34 -61 -25 34 -61 36 {block}')
            c.do('wait 1')
            for key,height,t,x,z in [('range',-40,4.79,-17.04,13.33),('near',-43,.46,17.98,5.72)]:
                s.do(f'lights 0:{height}:1:DOWN:77')
                for view,cam in [('top',f'{x} -49 {z} 0 90'),('side',f'{x} -55 {z-14} 0 25')]:
                    s.console('tp VinylTest '+cam)
                    c.do('wait .5','freezeLights '+str(t))
                    capture(f'{mat}-{key}-{view}',block,math.floor(x),math.floor(z))
                s.console(f'setblock 0 {height} 1 air')
        c.do('freezeLights .72')
        s.console('setblock 0 -49 1 air\ntp VinylTest 1.5 -49 1.5 0 90\nkill @e[type=minecraft:item]')
        s.do('lights 0:-38:1:DOWN:77')
        s.console('data merge block 0 -38 1 {motion:2}')
        s.check('lamp 0 -38 1','mode=FIXED light=5')
        c.do('wait 1')
        capture('bricks-gap-top','stone_bricks',1,1,True)
        c.do('freezeLights -1')
        report['requests'] = http(c)
        for error in ('射灯与光影合成失败','无法保留舞台深度','射灯透光着色器不可用'):
            assert error not in c.read(),error
    (WORK/(name+'.json')).write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
    assert report['requests'].get('/signal/900001')==1,report['requests']
    for key, row in report['measurements'].items(): verify(key,row)
    print('PASS',len(report['frames']),'frames across intact floors, pits and gaps between rays')


if __name__=='__main__':
    run(options())
