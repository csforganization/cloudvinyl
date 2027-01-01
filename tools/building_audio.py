"""Check OpenAL progress on a slow server and sound under a multi-storey building."""
import json, math, re, shutil, subprocess, time, wave
from pathlib import Path

import numpy as np

from ceiling import heads
from multiplayer import options, profile, extra_operators
from path_tracing import pcm, stats
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from renditions import details, http, until
from wall_playback import spectrum


def slow_pulse(server, client):
    server.do('stand')
    server.do('array -2:-60:2:1:s:0 -1:-60:2:2:c:0 1:-60:2:3:s:29:165000:master 2:-60:2:3:c:29:165000:follow')
    client.check('mix', 'tracked=4 ready=4 channels=4 feeds=3 windows=', timeout=18)

    def ticks():
        return int(re.search(r'ticksToPulse=(\d+)', server.do('pulsetick'))[1])

    def read():
        row=json.loads(client.do('pulseinfo').split('pulse=',1)[1].splitlines()[0])
        row['heads']=heads(client)
        assert row['voices'].keys()==row['heads'].keys()=={'-2','-1','1','2'}
        return row

    def progress(before, after, replacements):
        elapsed=after['time']-before['time']
        advance={}
        errors={}
        for key, voice in after['voices'].items():
            prior=before['voices'][key]
            assert (voice['cursor']!=prior['cursor'])==(key in replacements)
            errors[key]=voice['pos']-prior['pos']-elapsed
            assert abs(errors[key])<120, (elapsed,errors)
            a,b=before['heads'][key],after['heads'][key]
            advance[key]=round(1000*(b['sample']/b['rate']-a['sample']/a['rate']))
            assert advance[key]>0 and abs(advance[key]-elapsed)<450, (elapsed,advance)
        return dict(elapsedMs=elapsed, mixerAdvanceMs=advance, clockErrorsMs=errors)

    def return_to_range(wait=0):
        # Cross the radius while the source chunks keep ticking. The local
        # distance check can stop sound several ticks before the -2 packet.
        server.console('tp VinylTest 47.5 -60 -45.5 0 0')
        client.check('mix','tracked=0 ready=0 channels=0',timeout=6)
        time.sleep(wait)
        server.do('stand')
        client.check('mix','tracked=4 ready=4 channels=4 feeds=3 windows=',timeout=6)
        time.sleep(.55)
        row=read()
        assert http(client)==requests
        assert all(v['pos']-v['offset']>2000 for v in row['voices'].values())
        return row

    time.sleep(ticks()*.05+.6)
    requests=http(client)
    server.console('tick rate 10')
    try:
        # Straddle the next real 100-tick heartbeat. The decoder and mixer
        # have been playing for ten seconds while the server advanced five.
        remaining=ticks()
        assert remaining>55,remaining
        time.sleep(remaining*.1-1.45)
        before=read()
        time.sleep(1.65)
        after=read()
        for key,v in after['voices'].items():
            assert v['offset']-before['voices'][key]['offset']==5000
            assert v['sync']>before['time'] and v['pos']-v['offset']>2000
        report={'pulse':progress(before,after,set())}
        returned=return_to_range()
        report['slowReentry']=progress(after,returned,set(returned['voices']))
    finally:
        server.console('tick rate 20')
    client.do('losevoice 900001')
    time.sleep(1)
    recovered=read()
    report['voice']=progress(returned,recovered,{'-2'})
    client.do('reloadsound')
    time.sleep(1.4)
    reloaded=read()
    report['reload']=progress(recovered,reloaded,set(recovered['voices']))
    # A single small drift can be hard to hear. Check the cumulative
    # playhead over repeated crossings as well as each individual hop.
    last=reloaded
    for i,wait in enumerate((0,0,1.1,0,0,0,0)):
        current=return_to_range(wait)
        report['reentry'+str(i+1)]=progress(last,current,set(current['voices']))
        last=current
    report['reentry']=progress(reloaded,last,set(last['voices']))
    server.do('array -2:-60:2 -1:-60:2 1:-60:2 2:-60:2')
    client.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0')
    print('PASS mixer clocks', report, flush=True)
    return report


def building(server, client):
    recording=client.d/'mix.wav'
    clips=client.d/'clips'
    clips.mkdir()
    server.console('gamerule random_tick_speed 0')
    server.console('gamerule send_command_feedback false')
    server.console('tp VinylTest 0.5 -60 0.5 0 -87')
    server.do('array 0:-28:0:31:c:0')
    client.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=',timeout=18)
    rows={}

    def fill(y, height, material, radius=10):
        server.console(f'fill {-radius} {y} {-radius} {radius} {y+height-1} {radius} {material}')

    def measure(label,route,thickness,condition=lambda v: True):
        def ready(d):
            v=d['voices']['0']
            return v.get('route')==route and abs(v['wallMetres']-thickness)<.001 and condition(v)
        until(client,ready)
        time.sleep(1.5)  # drain four previously queued pages and both tap banks
        state=details(client)
        assert ready(state),state
        voice=state['voices']['0']
        assert abs(voice['physical']-voice['radius'])<.001
        start=recording.stat().st_size
        time.sleep(1.4)
        audio=pcm(recording,start)
        assert len(audio)>48000
        target=clips/(label+'.wav')
        with wave.open(str(target),'wb') as stream:
            stream.setparams((2,2,48000,0,'NONE','not compressed'))
            stream.writeframes(audio.astype('<i2').tobytes())
        row={k:voice[k] for k in ('cursor','route','wallMetres','layers','directGain','directHF',
                                  'backend','extraMs','reflections','room','physical','radius','x','y','z')}
        row.update(rms=float(np.sqrt((audio**2).mean())),levels=spectrum(audio),sha256=digest(target))
        air=rows.get('air',row)
        row['dB']=round(20*math.log10(max(.01,row['rms'])/air['rms']),2)
        row['bandDb']={k:round(row['levels'][k]-v,2) for k,v in air['levels'].items()}
        if route=='EDGE':
            assert 0<row['extraMs']<208 and -28<row['dB']<0,row
            assert row['bandDb']['treble']<row['bandDb']['bass']-3,row
        print(label,route,row['dB'],row['bandDb'],flush=True)
        rows[label]=row
        return row

    measure('air','DIRECT',0)
    requests=http(client)
    client.do('traceBegin')
    for n in range(6):
        fill(-55+5*n,1,'stone')
    floors=measure('floors','EDGE',6)
    assert floors['layers']==6
    fill(-55,26,'air')
    fill(-42,5,'obsidian',2)
    fill(-43,1,'quartz_slab[type=top]',2)
    canopy=measure('canopy','EDGE',5.5)
    fill(-42,5,'obsidian')
    fill(-43,1,'quartz_slab[type=top]')
    wide=measure('wide','EDGE',5.5,lambda v:v['extraMs']>canopy['extraMs']+5)
    assert wide['extraMs']>canopy['extraMs'] and wide['dB']<canopy['dB']-3
    client.do('pathKey')
    client.check('pathView',r'debug=true .+ lines=[1-9]\d* labels=1 overlay=false')
    client.shot('overhang')
    client.do('pathKey')
    # The diagonal shaft and the exposed rim are both available. A slab
    # half-way up the shaft should send the sound back around the outside.
    server.console('fill 2 -43 1 2 -38 1 air')
    shaft=measure('shaft','EDGE',5.5,lambda v:v['x']==2.5 and v['z']==1.5)
    assert shaft['extraMs']<wide['extraMs']/5 and shaft['dB']>wide['dB']+3
    server.console('setblock 2 -40 1 quartz_slab[type=top]')
    blocked=measure('blocked','EDGE',5.5,lambda v:v['extraMs']==wide['extraMs'])
    assert abs(blocked['dB']-wide['dB'])<1.5
    server.console('fill 2 -42 1 2 -38 1 obsidian')
    server.console('setblock 2 -43 1 quartz_slab[type=top]')
    # Keep the same 5.5 m vertical transmission, close the sides to the ground.
    server.console('fill -10 -60 -10 10 -43 10 stone outline')
    server.console('fill -9 -60 -9 9 -43 9 air')
    fill(-43,1,'quartz_slab[type=top]',9)
    sealed=measure('sealed','TRANSMITTED',5.5)
    assert sealed['room']['wet']==0 and sealed['dB']<-35
    assert sealed['directGain']==wide['directGain'] and sealed['directHF']==wide['directHF']
    fill(-60,18,'air')
    fill(-43,1,'quartz_slab[type=top]')
    client.do('menu','wait .4','tap nativeAcceleration','tap done')
    java=measure('reopened','EDGE',5.5,lambda v:v['backend']=='Java')
    assert java['backend']=='Java' and abs(java['dB']-wide['dB'])<1.5
    timing=stats(client)
    client.do('traceBegin')
    # Compare a narrow plinth and a full extension of the same height.
    fill(-37,9,'obsidian',1)
    plinth=measure('plinth','EDGE',14.5)
    fill(-37,9,'obsidian')
    full=measure('extension','EDGE',14.5,lambda v:v['extraMs']>plinth['extraMs']+5)
    assert wide['extraMs']<plinth['extraMs'] and plinth['dB']>full['dB']
    assert plinth['directGain']==full['directGain']
    fill(-43,15,'air')
    # Repeat with the record player standing directly on the roof.
    fill(-33,5,'obsidian')
    fill(-34,1,'quartz_slab[type=top]')
    rooftop=measure('rooftop','EDGE',5.5,lambda v:v['extraMs']>wide['extraMs'])
    assert rooftop['dB']<wide['dB'] and rooftop['directGain']==wide['directGain']
    fill(-33,5,'obsidian',24)
    fill(-34,1,'quartz_slab[type=top]',24)
    broad=measure('broad','EDGE',5.5,lambda v:v['extraMs']>70)
    assert broad['dB']<rooftop['dB']-3 and broad['dB']>sealed['dB']+10
    fill(-34,6,'air',24)
    assert abs(measure('clear','DIRECT',0)['dB'])<1.5
    assert len({v['cursor'] for v in rows.values()})==1 and http(client)==requests
    roof_timing=stats(client)
    server.do('array 0:-28:0')
    client.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0')
    return dict(samples=rows,timing=timing,roofTiming=roof_timing)


def run(o):
    name=o.prefix+'building'
    root,ear=fresh(name),fresh(name+'ear')
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,root/'eula.txt')
    ops=[profile('VinylTest',2),*extra_operators(o.owner)]
    (root/'ops.json').write_text(json.dumps(ops)+'\n')
    signal='anoisesrc=d=96:sample_rate=48000:amplitude=0.33:seed=865:color=pink'
    subprocess.run(['ffmpeg','-nostdin','-loglevel','error','-f','lavfi','-i',signal,'-threads','1',
                    str(ear/'lossless.flac')],check=True)
    flags=['--fixture','--stage','duo']
    extra=['--directional'] if o.directional else []
    out=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),signal=signal,directional=o.directional)
    with Instance(name,'server',*flags,port=o.port) as server:
        server.ready()
        assert all(op in json.loads((root/'ops.json').read_text()) for op in ops)
        with Instance(ear.name,'client',*flags,*extra,'--capture-noise','--connect',port=o.port) as client:
            client.ready(True)
            client.do('focus','clear','mouse 3 4')
            out['clock']=slow_pulse(server,client)
            out.update(building(server,client))
    out['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(out,indent=2)+'\n')
    (ear/'lossless.flac').unlink()
    (ear/'mix.wav').unlink()
    print('PASS',name,flush=True)


if __name__=='__main__':
    run(options())
