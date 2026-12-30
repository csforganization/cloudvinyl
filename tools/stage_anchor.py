"""Track a wall spotlight aimed at a walking player on a private display.

The test uses a real first-person viewpoint, vanilla strafing and sprinting,
the 2 Hz synthetic kick fixture and the controller in the GameTest JAR.
CV_ANCHOR_BASELINE=1 expects the pre-fix detachment with view bobbing.
"""
import json, os, re, shutil, time
from pathlib import Path

import numpy as np
from PIL import Image

from artifacts import PROBE
from multiplayer import options, profile
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from renditions import http
from stage_optics import backend_used

CASES={'both':(True,True),'bobOnly':(True,False),'danceOnly':(False,True)}
SPRINT={'sprint':(True,True),'sprintControl':(False,True)}
LANES=(-.58,1.58,-.70,1.70)
RADIUS=70
THRESHOLD=.68

def groups(present):
    indices=np.flatnonzero(present)
    return np.split(indices,np.flatnonzero(np.diff(indices)>1)+1)

def edge_marks(strip):
    # A coloured beam can merge a sea lantern with its surroundings at
    # every intensity cutoff. Its square border still has four sharp steps.
    # Find the edge centres over a 3 px span to tolerate slight camera roll.
    light=strip.mean(axis=2)
    dx=light[1:-1,3:]-light[1:-1,:-3]
    dy=light[3:,1:-1]-light[:-3,1:-1]
    def peaks(counts,minimum):
        return [int(g[len(g)//2]) for g in groups(counts>minimum) if len(g)]
    lefts=peaks((dx>16).sum(axis=0),16)
    rights=peaks((dx< -16).sum(axis=0),16)
    for left in lefts:
        for right in rights:
            w=right-left
            if not 25<=w<=137:continue
            band=dy[:,left+1:right+1]
            for top in peaks((band>16).sum(axis=1),w*.6):
                for bottom in peaks((band< -16).sum(axis=1),w*.6):
                    h=bottom-top
                    if abs(h-w)>max(3,w*.08):continue
                    sides=dx[top+1:bottom+1]
                    if (sides[:,left]>16).mean()>.6 and (sides[:,right]< -16).mean()>.6:
                        yield ((left+right+3)*.5,315+(top+bottom+3)*.5,w,h)

def bright_marks(rgb,top,bottom):
    # A sea lantern can be in the beam, so try several brightness levels.
    val=rgb[top:bottom].min(axis=2)
    points=[]
    for threshold in (85,120,155,195,225):
        mask=val>threshold
        for cols in groups(mask.sum(axis=0)>16):
            if not 25<=len(cols)<=137:continue
            rows=max(groups(mask[:,cols].sum(axis=1)>len(cols)*.45),key=len)
            if .7 < len(rows)/len(cols) < 1.4:
                points.append(((int(cols[0])+int(cols[-1]))*.5,top+(int(rows[0])+int(rows[-1]))*.5,len(cols),len(rows)))
    return points

def diagonal_reference(side,upper):
    # In the lateral walk the middle lantern is two blocks above the
    # lamp. Each side lantern is three blocks away on the same plane.
    # Solve the projected block axes directly, including camera roll.
    dx,dy=upper[0]-side[0],upper[1]-side[1]
    horizontal=3 if dx>0 else -3
    right=np.array([horizontal*dx-2*dy,2*dx+horizontal*dy])/13
    return np.asarray(side[:2])+horizontal*right,6*right

def clipped_reference(rgb,points):
    # Only accept two complete square markers plus the visible remnant
    # of the third marker at the predicted edge of the frame.
    def square(p):
        return min(p[2:])>=75 and max(p[2:])<=109 and abs(p[2]-p[3])<=4
    upper=bright_marks(rgb,95,295)
    for side in filter(square,points):
        for above in filter(square,upper):
            mid,(width,roll)=diagonal_reference(side,above)
            if not (598<width<648 and abs(roll)<24): continue
            x,y=2*mid-np.asarray(side[:2])
            if not (0<=x<width/12 or rgb.shape[1]-width/12<x<rgb.shape[1]): continue
            edge=rgb[round(y)-28:round(y)+28,0 if x<width/12 else -1]
            if (edge.min(axis=1)>85).mean()>.8:
                return mid,width
    raise AssertionError(('Wall marks could not be identified',points))

def anchor(rgb,sprint,vertical=False):
    # Fit at least two sea lanterns in the same frame. The player position
    # sampled on another tick is never used to locate the lamp.
    points=bright_marks(rgb,315,485)
    # The glowing lens itself may look like a third marker. Apply the
    # known wall spacing before scoring candidates by how square they are.
    lo,hi=(550,710) if vertical else (225,740) if sprint else (598,648)
    def compatible(marks):
        return [(a,b) for a in marks for b in marks
                if lo<b[0]-a[0]<hi and abs(a[1]-b[1])<24 and all(4.8<(b[0]-a[0])/v<9.1 for v in a[2:]+b[2:])]
    pairs=compatible(points)
    if not pairs:
        pairs=compatible(list(edge_marks(rgb[315:485])))
    def score(pair):
        a,b=pair
        width=(b[0]-a[0])/6
        return abs(a[1]-b[1])+sum(abs(v-width) for v in a[2:]+b[2:])
    if pairs:
        a,b=min(pairs,key=score)
        mid=np.mean([a[:2],b[:2]],axis=0)
        spacing=b[0]-a[0]
    else:
        assert not (sprint or vertical), ("Wall marks could not be identified",points)
        mid,spacing=clipped_reference(rgb,points)
    # The 6 m wall reference projects to ~623 px on the lateral walk.
    # Sprint changes both FOV and distance. Use the observed spacing for
    # the scale and an approximate sprint focal length for the small
    # parallax correction to the lens 0.868 m in front of the wall.
    center=np.array([639.5,399.5])
    distance=6*571/spacing if vertical else 6*530/spacing if sprint else 5.5
    return center+(mid-center)*distance/(distance-.868),spacing,not pairs

def measure(path,sprint,vertical=False):
    with Image.open(path) as im:
        assert im.size==(1280,800),im.size
        rgb=np.asarray(im.convert('RGB'))
    try:
        (x,y),spacing,diagonal=anchor(rgb,sprint,vertical)
    except AssertionError as exc:
        raise AssertionError(path.name,*exc.args) from exc
    scale=spacing/623 if sprint or vertical else 1
    radius=RADIUS*scale
    # Find strong beam pixels on either side of the light, away from
    # the three reference blocks. Use a robust per-frame peak in the
    # brightest channel, since the light continually changes hue.
    width=round(184*scale)
    left=int(x)-width
    top=int(y)-round(112*scale)
    field=rgb[top:,left:left+2*width].max(axis=2)
    dy=np.arange(field.shape[0])[:,None]+top-y
    dx=np.arange(field.shape[1])+left-x
    radius2=dx**2+dy**2
    outside=radius2>radius**2
    peak=float(np.percentile(field[outside],99.7))
    assert peak>40,('No shaft in frame',path.name,peak)
    ring=np.percentile(field[outside & (radius2<(radius+20)**2)],97)
    lit=outside & (field>peak*THRESHOLD)
    j,i=np.unravel_index(np.argmin(np.where(lit,radius2,np.inf)),field.shape)
    # Conservative lower bound on separation. This is the extra empty
    # radius outside the head mask, not a geometric world-space distance.
    gap=max(0,float(np.sqrt(radius2[j,i]))-radius)
    def px(value): return round(float(value),2)
    return dict(**({'reference':'side+upper'} if diagonal else {}),
                lensX=px(x),lensY=px(y),nearestX=left+int(i),nearestY=top+int(j),
                gapPx=px(gap),spacing=px(spacing),maskPx=px(radius),peak=px(peak),nearRatio=px(ring/peak))

def series(c,s,label,bob,dance,*,ground=-60,cross=-4.5,axis='x',left=1,count=36):
    # Query the standard test probe once per client tick, without the
    # controller's extra 0.1 s UI wait. The probe samples bracketing a
    # screenshot verify movement only. All alignment is measured in its PNG.
    command=c.d/'cv.request'
    tmp=command.with_suffix('.tmp')
    rows=[]
    with c.log.open(errors='replace') as log:
        log.seek(0,2)
        def do(msg):
            tmp.write_text(msg)
            tmp.replace(command)
            data=''
            end=time.monotonic()+8
            while 'CV_TEST DONE '+msg not in data:
                data+=log.read()
                if time.monotonic()>end or 'CV_FAIL' in data: raise AssertionError(data[-1200:])
                time.sleep(.002)
            return dict(re.findall(r'\b(\w+)=([-+.\dEe]+|true|false)',data))
        sprint=label in SPRINT
        flags=(str(bob).lower(),str(dance).lower())
        for j,z in enumerate(LANES if sprint else (cross,)):
            if sprint:
                s.console(f'tp VinylTest 11.5 -60 {z} 90 0')
                c.do('wait .25')
            side='sprint' if sprint else 'left'
            do('anchorWalk '+side+' '+' '.join(flags))
            try:
                for i in range(count):
                    move=do('anchorWalk')
                    assert (move['bob'],move['camera'])==flags,move
                    fixed='z' if axis=='x' else 'x'
                    assert float(move['y'])==ground and abs(float(move[fixed])-z)<.001,move
                    x=float(move[axis])
                    if sprint:
                        if x<4.9: break
                        if move['sprint']!='true': continue
                    else:
                        assert move['sprint']=='false',move
                        if abs(x-.5)>1.45 and ((x-.5)*left>0)==(side=='left'):
                            side='right' if side=='left' else 'left'
                            do('anchorWalk '+side)
                    shot=f'{label}-{j}-{i:03d}' if sprint else f'{label}-{i:03d}'
                    do('shot '+shot)
                    pose=do('dance')
                    assert pose['audio']=='1' and pose['lamps']=='1' and pose['ground']=='true',pose
                    rows.append(dict(file=shot,x=round(float(move['x']),5),z=round(float(move['z']),5),sprint=sprint,camera=float(pose['camera']),
                                     height=float(pose.get('height',1)),position=int(pose['position'])))
            finally:
                do('anchorWalk stop')
    assert rows,label
    c.wait('CV_TEST shot .*'+shot+r'\.png',timeout=10)
    return rows

def analyze(shots,rows,sprint,*,vertical=False,axis='x'):
    for row in rows:
        path=shots/(row['file']+'.png')
        row['sha256']=digest(path)
        row.update(measure(path,sprint,vertical))
    def values(key): return np.array([r[key] for r in rows])
    x=values(axis)
    travel=abs(np.diff(x))[np.diff(values('z' if axis=='x' else 'x'))==0].sum()
    lens=values('lensX')-639.5
    gap=values('gapPx')
    def span(key): return round(float(np.ptp(values(key))),4)
    # Sample the two near-axis zones separately. Frames far from the
    # optical axis can look correct even in the affected build.
    sides={}
    for name,sign in [('left',-1),('right',1)]:
        selected=(lens*sign>35)&(lens*sign<165)
        side=gap[selected]
        sides[name]=dict(frames=len(side),detached=int(np.sum(side>20)),maxGapPx=float(side.max(initial=0)))
    return dict(frames=len(rows),left=sides['left'],right=sides['right'],
                travel=round(float(travel),3),cameraRange=span('camera'),
                heightRange=span('height'),lensRangeY=span('lensY'),lensRangeX=span('lensX'),
                maxGapPx=float(gap.max()),p95GapPx=round(float(np.percentile(gap,95)),2),
                detached=int(np.sum(gap>20)),worst=rows[int(gap.argmax())]['file'])

def validate(out):
    for case,(bob,dance) in (CASES|SPRINT).items():
        s=out['checks'][case]
        assert s['travel']>12 and s['heightRange']>.35,s
        assert s['lensRangeX']>(145 if case in SPRINT else 330),s
        assert s['left']['frames']>=3 and s['right']['frames']>=3,s
        if dance: assert s['cameraRange']>.15 and s['lensRangeY']>(8 if case in SPRINT else 16),s
        else: assert s['cameraRange']==0,s
        if out['baseline'] and bob:
            assert s['detached']>=3 and s['maxGapPx']>60,s
        else:
            assert s['detached']==0,s
    assert out['requests'].get('/signal/900001')==1

def run(o):
    name=o.prefix+'anchor'
    d=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,d/'eula.txt')
    (d/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    local=fresh(name+'a')
    cfg=local/'config/cloudvinyl/client.json'
    cfg.parent.mkdir(parents=True)
    cfg.write_text(json.dumps(dict(danceModels=True,danceCamera=True,calmLights=True,
                                   stageLights=True,beamShader=True))+'\n')
    args=['--fixture','--stage','duo']
    result=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
                baseline=os.getenv('CV_ANCHOR_BASELINE')=='1',series={},checks={},
                fixture='Survival, first person, 2 Hz local synthetic kicks, fixed light facing north (walk) and east (sprint)',
                method='Nearest strong light outside the projected head mask. Per-frame 99.7th percentile peak, '
                       '68% cutoff, 70 px housing radius scaled with wall marks on sprint. Count gaps over 20 px in 1280 x 800 screenshots.')
    with Instance(name,'server',*args,port=o.port).ready() as s,Instance(name+'a','client',*args,
            '--user','VinylTest','--connect','--kick','--height','800',port=o.port).ready(True) as c:
        result['backend']=backend_used(c)
        c.do('focus','clear','third false','slot 8','hud')
        s.console('time set midnight\nweather clear\ngamerule advance_time false\ngamerule spawn_mobs false\ngamerule send_command_feedback false')
        s.do('display silent')
        s.console('fill -12 -61 -16 12 -50 6 black_concrete hollow\nfill -11 -60 1 11 -51 1 black_concrete')
        s.console('setblock -3 -59 1 sea_lantern\nsetblock 3 -59 1 sea_lantern\nsetblock 0 -57 1 sea_lantern')
        s.console('gamemode survival VinylTest\neffect give VinylTest minecraft:saturation infinite 0 true\ntp VinylTest .5 -60 -4.5 0 0')
        s.do('lights 0:-59:0:NORTH:77')
        s.console('data merge block 0 -59 0 {motion:2}')
        s.do('array 0:-60:-12:1:c:77:162000:masterloop')
        s.check('lamp 0 -59 0','mode=FIXED light=5')
        c.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=20)
        c.check('dance','groups=1 lamps=1 audio=1 .*ground=true',timeout=20)
        # Passing extra arguments to lightsView disables camera movement.
        c.do('wait 1')
        c.check('lightsView',r'visible=1 .*faces=25 depth=15\..*体积散射',timeout=15)
        for case,(bob,dance) in CASES.items():
            result['series'][case]=series(c,s,case,bob,dance)
        s.console('setblock 0 -59 0 air\nfill -11 -60 1 11 -51 1 air\nfill -1 -60 -9 -1 -51 5 black_concrete')
        s.console('setblock -1 -59 -3 sea_lantern\nsetblock -1 -59 3 sea_lantern\nsetblock -1 -57 0 sea_lantern')
        s.do('lights 0:-59:0:EAST:77')
        s.console('data merge block 0 -59 0 {motion:2}\ntp VinylTest 11.5 -60 .5 90 0')
        s.check('lamp 0 -59 0','mode=FIXED light=5')
        c.check('dance','groups=1 lamps=1 audio=1 .*ground=true',timeout=20)
        c.check('lightsView',r'visible=1 .*faces=25 depth=11\..*体积散射',timeout=15)
        for case,(bob,dance) in SPRINT.items():
            result['series'][case]=series(c,s,case,bob,dance)
        result['requests']=http(c)
    (WORK/(name+'.json')).write_text(json.dumps(result,indent=2)+'\n')
    for case,rows in result['series'].items():
        result['checks'][case]=analyze(local/'screenshots',rows,case in SPRINT)
        print(case,result['checks'][case],flush=True)
    (WORK/(name+'.json')).write_text(json.dumps(result,indent=2)+'\n')
    validate(result)
    print('PASS', 'original view bobbing fault reproduced' if result['baseline']
          else 'walking and sprinting through the beam, with camera controls')

if __name__=='__main__': run(options())
