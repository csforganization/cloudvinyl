"""Measure edge and ceiling arrivals from the game mixer using local 1 ms pulses."""
import json, math, shutil, subprocess, time
from pathlib import Path

import numpy as np

from acoustic_profiles import expected as settings
from artifacts import PROBE
from multiplayer import extra_operators, options, profile
from path_tracing import RATE, pcm
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from renditions import http, until


PERIOD=RATE//2


def edge_delay(radius, bottom, top):
    # The ear is 1.62 m above the player's feet. Both source and ear are
    # on the centre line. Measure along the two sloping legs and the rim.
    ear=-60+1.62
    source=-28+.5
    length=math.hypot(radius,bottom-ear)+top-bottom+math.hypot(radius,source-top)
    return (length-(source-ear))*1000/343


def stepped_delay():
    # Seven overhangs 4 m apart. The shortest clear line follows the
    # undersides on the way out, both corners of the widest ledge and the
    # upper faces on the way back. Derive this before reading the sketch.
    points=[(.5,-58.38),(5,-56),(8,-52),(10,-48),(11,-44),
            (11,-43),(10,-39),(8,-35),(5,-31),(.5,-27.5)]
    return (sum(math.dist(a,b) for a,b in zip(points,points[1:]))-30.88)*1000/343


def capture(wave):
    # Keep the phase of the continuous file when folding successive pulses.
    # Writer boundaries can fall at any point in a half-second period.
    start=wave.stat().st_size
    time.sleep(2.35)
    with wave.open('rb') as f:
        first=f.read(128).index(b'data')+8
    samples=pcm(wave,start).mean(axis=1)
    count=len(samples)//PERIOD
    assert count>=4,count
    folded=samples[:count*PERIOD].reshape(count,PERIOD).mean(axis=0)
    return np.roll(folded,((start-first)//4)%PERIOD),count


def test_paths(server, client):
    rows={}

    def measure(label, route, expected, reference=None, condition=lambda v:True):
        def ready(d):
            v=d['voices'].get('0',{})
            return v.get('route')==route and v['dsp'] and not d['building'] and condition(v)
        until(client,ready,timeout=11)
        time.sleep(1.65)  # drain old audio pages and settle both tap banks
        state=until(client,ready,timeout=10)
        voice=state['voices']['0']
        folded,count=capture(client.d/'mix.wav')
        phase=int(np.argmax(abs(folded)))
        base=phase
        if reference:
            assert rows[reference]['cursor']==voice['cursor']
            base=rows[reference]['phase']
        location=phase
        if route=='REFLECTED':
            # A transmitted pulse can be louder than the reflection. Find
            # the strongest later peak without using the predicted delay.
            times=np.arange(RATE*5//1000,RATE*120//1000)
            index=np.argmax(abs(folded[(times+base)%PERIOD]))
            location=int((base+times[index])%PERIOD)
        delta=(location-base+PERIOD//2)%PERIOD-PERIOD//2
        measured=delta*1000/RATE
        row=rows[label]=dict(route=route,analyticMs=round(expected,4),reportedMs=voice['extraMs'],
            measuredMs=round(measured,4),phase=phase,count=count,framesPerPulse=PERIOD,
            peak=round(float(abs(folded[location])),3),cursor=voice['cursor'],dsp=voice['backend'],
            cutoffHz=voice['room']['toneHz'],directDb=round(20*math.log10(max(1e-15,voice['directGain'])),3))
        if 'pathPoints' in voice:
            row.update(contacts=len(voice['pathPoints'])//3-2,pathPoints=voice['pathPoints'],
                       rays=state['fieldRays'],order=state['fieldOrder'])
        print(label,row,flush=True)
        assert abs(voice['extraMs']-expected)<.08 and abs(expected-measured)<.6 and row['peak']>3,row
        return row

    def insert(pos):
        server.do('array '+pos+':33:c:0')
        client.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=16)

    def eject(pos):
        server.do('array '+pos)
        client.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0')

    def platform(width, y):
        r=width//2
        server.console(f'fill {-r} {y} {-r} {r} {y+4} {r} obsidian')
        server.console(f'fill {-r} {y-1} {-r} {r} {y-1} {r} quartz_slab[type=top]')

    client.do('focus','clear','mouse 3 3')
    server.console('gamerule random_tick_speed 0')
    server.console('gamerule send_command_feedback false')
    server.console('tp VinylTest 0.5 -60 0.5 0 -87')
    insert('0:-28:0')
    measure('air','DIRECT',0)
    baseline=http(client)
    for width in (5,21):
        platform(width,-42)
        measure('platform'+str(width),'EDGE',edge_delay(width/2,-42.5,-37),'air',
                lambda v:abs(v['wallMetres']-5.5)<.01)
    server.console('fill 2 -43 1 2 -38 1 air')
    shaft=measure('shaft','EDGE',edge_delay(math.sqrt(5),-42.5,-37),'air',lambda v:v['x']==2.5)
    server.console('setblock 2 -40 1 quartz_slab[type=top]')
    blocked=measure('blocked','EDGE',edge_delay(10.5,-42.5,-37),'air',lambda v:v['x']!=2.5)
    assert blocked['measuredMs']>shaft['measuredMs']+20
    assert abs(blocked['measuredMs']-rows['platform21']['measuredMs'])<.2
    server.console('fill -10 -43 -10 10 -38 10 air')
    for y in range(-55,-29,5):
        server.console(f'fill -10 {y} -10 10 {y} 10 stone')
    measure('floors','EDGE',edge_delay(10.5,-55,-29),'air',lambda v:v['layers']==6)
    server.console('fill -10 -55 -10 10 -30 10 air')
    for width in (21,49):
        platform(width,-33)
        measure('roof'+str(width),'EDGE',edge_delay(width/2,-33.5,-28),'air',
                lambda v:abs(v['wallMetres']-5.5)<.01)
    server.console('fill -24 -34 -24 24 -29 24 air')
    # Switch the preset and then only the bend count on the same stream.
    # Seven bends cannot wrap all seven ledges. A more distant, valid
    # two-bend path remains, with a different measured first arrival.
    client.do('menu','wait .3','tap acousticSettings','tap quality.ULTRA','mouse 2 2')
    assert 'auto=false quality=ULTRA values='+str(list(settings('ULTRA').values())) in client.do('acoustics')
    client.shot('ultra-basic')
    client.do('tap section.EDGES','mouse 2 2')
    client.shot('ultra-edges')
    client.do('tap bends.less','tap done','pathKey')
    for y,width in zip(range(-56,-31,4),(4,7,9,10,9,7,4),strict=True):
        server.console(f'fill -22 {y} -22 {width} {y} 22 stone')
    def wrapped(v,turns):
        return v['layers']==7 and len(v.get('pathPoints',[]))==3*(turns+2)
    wide=measure('seven-limit','EDGE',edge_delay(10.5,-56,-31),'air',lambda v:wrapped(v,2))
    client.do('menu','wait .3','tap acousticSettings','tap section.EDGES','tap bends.more','tap done')
    tight=measure('eight-turns','EDGE',stepped_delay(),'air',lambda v:wrapped(v,8))
    assert tight['measuredMs']+20<wide['measuredMs'] and tight['directDb']==wide['directDb']
    assert tight['rays']==wide['rays']==48 and tight['order']==wide['order']==8
    client.shot('eight-turns')
    client.do('pathKey','menu','wait .3','tap acousticSettings','tap quality.AUTO','tap done')
    for y in range(-56,-31,4):
        server.console(f'fill -22 {y} -22 10 {y} 22 air')
    measure('restored','DIRECT',0,'air')
    assert http(client)==baseline
    eject('0:-28:0')

    server.console('tp VinylTest 0.5 -60 -4.5 0 0')
    server.console('fill -8 -60 -9 8 -52 7 oak_planks outline')
    server.console('fill -7 -60 -8 7 -60 6 air')
    insert('0:-60:2')
    measure('room','DIRECT',0)
    baseline=http(client)
    server.console('fill -7 -60 0 7 -58 0 stone')
    # Mirror the source across the ceiling, then subtract the direct path.
    expected=(math.hypot(7,6.38+7.5)-math.hypot(7,1.12))*1000/343
    previous=None
    for material in ('glass','stone','oak_planks','white_wool'):
        server.console(f'fill -7 -52 -8 7 -52 6 {material}')
        time.sleep(.7)
        row=measure('ceiling-'+material,'REFLECTED',expected,'room',lambda v:v['y']>-53)
        if previous:
            assert row['peak']<previous['peak'] and row['cutoffHz']<previous['cutoffHz']
            assert row['directDb']==previous['directDb']
        previous=row
    assert http(client)==baseline
    eject('0:-60:2')
    assert 'CV_TEST HTTP' not in server.read()
    return rows


def run(o):
    name=o.prefix+'arrivals'
    root,ear=fresh(name),fresh(name+'ear')
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,root/'eula.txt')
    ops=[profile('VinylTest',2),*extra_operators(o.owner)]
    (root/'ops.json').write_text(json.dumps(ops)+'\n')
    signal=np.zeros(PERIOD,dtype='<i2')
    signal[:49]=np.rint(np.hanning(49)*20000).astype('<i2')
    subprocess.run(['ffmpeg','-nostdin','-loglevel','error','-f','s16le','-ar',str(RATE),'-ac','1',
                    '-i','pipe:0','-threads','1',str(ear/'pulse.flac')],input=signal.tobytes()*330,check=True)
    flags=['--fixture','--stage','duo']
    with Instance(name,'server',*flags,port=o.port) as server:
        server.ready()
        assert all(op in json.loads((root/'ops.json').read_text()) for op in ops)
        with Instance(ear.name,'client',*flags,'--menu','20.0.5','--capture-noise','--connect','--width','1280','--height','800',
                      port=o.port) as client:
            client.ready(True)
            rows=test_paths(server,client)
    out=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),rateHz=RATE,
             method='Local 1 ms Hann pulse every 500 ms. Ordinary stereo OpenAL at 48 kHz, mono average. '
                    'Fold at least 4 periods per scene. Compare peak phase to the matching unobstructed run '
                    'without a cursor restart. Independent geometry at 343 m/s.',
             samples=rows,result='pass')
    (WORK/(name+'.json')).write_text(json.dumps(out,indent=2)+'\n')
    (ear/'mix.wav').unlink()
    (ear/'pulse.flac').unlink()
    print('PASS',name,flush=True)


if __name__=='__main__':
    run(options())
