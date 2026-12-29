"""Regression test for triangle-shaped colour seams where four floor spots meet."""
import json
import os
from pathlib import Path
import shutil

import numpy as np
from PIL import Image

from artifacts import PROBE
from multiplayer import options, profile
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from renditions import http
from stage_optics import backend_used, setup_iris, setup_vitrail


def measure(path):
    """Measure chromatic discontinuities without counting stone texture edges.

    A sharp ordering change swaps one lamp colour for another. A floor
    texture edge mainly changes brightness. Subtracting the minimum RGB
    difference from the maximum rejects the latter even for dark stone.
    Require the same edge to continue in both neighbouring columns within
    one pixel, in either orientation, to reject isolated grain and sparks.
    """
    with Image.open(path) as image:
        assert image.size==(1280,800),image.size
        rgb=np.asarray(image.convert('RGB').crop((529,295,691,445)),dtype=np.int16)
    left=rgb[35:90,18:48].mean(axis=(0,1))
    right=rgb[35:90,95:125].mean(axis=(0,1))
    peak=sharp=linked=0
    for axis in (0,1):
        delta=np.diff(np.swapaxes(rgb,axis,0),axis=0)
        jump=np.ptp(delta,axis=2)
        peak=max(peak,int(jump.max()))
        edges=jump>15
        pad=np.pad(edges,((1,1),(0,0)))
        near=pad[:-2]|pad[1:-1]|pad[2:]
        sharp+=int(edges.sum())
        linked+=int((edges[:,1:-1]&near[:,:-2]&near[:,2:]).sum())
    return dict(maxChromaJump=peak,sharpEdges=sharp,linkedEdges=linked,
                colourSpread=round(float(np.ptp(left-right)),1),
                chromaP95=round(float(np.percentile(np.ptp(rgb,axis=2),95)),1),
                leftRGB=left.round(1).tolist(),rightRGB=right.round(1).tolist())


def check(row):
    # Flat grey screenshots would trivially pass the edge detector.
    assert row['colourSpread']>25 and row['chromaP95']>20,('Missing two-colour overlap',row)
    # Three known broken Vulkan captures have 277, 293 and 343 linked
    # edge points. Their corresponding single-light controls both have 0.
    assert row['linkedEdges']<=14,('Sharp colour seam across a floor spot',row)


def run(o):
    name=o.prefix+'overlap'
    world=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,world/'eula.txt')
    (world/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    args=['--fixture','--stage','duo']
    client=fresh(name+'a')
    if os.getenv('CV_IRIS_PACK'): setup_iris(client)
    if os.getenv('CV_VITRAIL_PACK'): setup_vitrail(client)
    report=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
                roi=[529,295,691,445],chromaThreshold=15,maxLinkedEdges=14,frames={})
    with Instance(name,'server',*args,port=o.port).ready() as s,Instance(name+'a','client',*args,
            '--user','VinylTest','--connect','--kick','--height','800',port=o.port).ready(True) as a:
        report['backend']=backend_used(a)
        if os.getenv('CV_SHADER_ZIP'):
            pack=Path(os.environ['CV_SHADER_ZIP'])
            if os.getenv('CV_VITRAIL_PACK'):
                import re
                a.wait('Drawing '+re.escape(pack.stem)+' from .* for minecraft:overworld',timeout=45)
            elif os.getenv('CV_IRIS_PACK'):
                assert 'Using shaderpack: '+pack.name in a.read()
            report['pack']=dict(name=pack.name,sha256=digest(pack))
        a.do('focus','clear','mouse 4 4','slot 8','hud')
        s.console('time set midnight\nweather clear\ngamerule advance_time false\n'
                  'gamerule send_command_feedback false\ngamerule spawn_mobs false')
        # Same camera relative to the four lamps as the failing captures.
        # Translating camera and lamps by (+3,0,+1) selects the pink/cyan
        # palette banks immediately instead of 34 s into the lighting cycle.
        s.console('gamemode spectator VinylTest\ntp VinylTest 3.5 -55 -.5 0 65')
        s.console('fill -9 -61 -11 15 -48 13 polished_deepslate hollow\n'
                  'fill -8 -61 -10 14 -61 12 smooth_stone\nfill -8 -60 -10 14 -49 12 air')
        lamps=[(3,2),(4,2),(3,3),(4,3)]
        s.do('lights '+' '.join(f'{x}:-49:{z}:DOWN:77' for x,z in lamps))
        s.console('\n'.join(f'data merge block {x} -49 {z} {{motion:2}}' for x,z in lamps))
        s.do('array 3:-60:-9:1:c:77:162000:masterloop')
        for x,z in lamps:
            s.check(f'lamp {x} -49 {z}','mode=FIXED light=5')
        a.check('mix',r'tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=20)
        for label,setting,status in (('analytic','true','体积散射'),('compatible','false','分层雾光')):
            a.do('lightsView true true '+setting)
            diagnostic=a.check('lightsView',r'visible=4 .*faces=100 depth=11\..*'+status,timeout=15)
            # Let a previously extracted frame drain after the mode switch.
            a.do('lightsView','lightsView')
            a.shot(label,.35)
            path=client/'screenshots'/(label+'.png')
            row=report['frames'][label]=measure(path)
            row.update(diagnostic=diagnostic,sha256=digest(path))
            print('MEASURE',label,row,flush=True)
        report['requests']=http(a)
        assert report['requests']['/signal/900001']==1
        log=a.read()
        assert '射灯已启用单次绘制' in log and '射灯与光影合成失败' not in log
        assert 'This pack stopped drawing after an error' not in log
    # Preserve diagnostics for both modes, even if just one of them regresses.
    result=WORK/(name+'.json')
    result.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
    for label,row in report['frames'].items():
        check(row)
        print('PASS',label,'four overlapping lamps, linked colour edges',row['linkedEdges'])
    report['result']='pass'
    result.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')


if __name__=='__main__':
    run(options())
