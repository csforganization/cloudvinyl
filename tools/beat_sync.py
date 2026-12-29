"""Measure the first-person dance pose against synthetic kicks leaving OpenAL Soft.

Only for a disposable local fixture. No external song, audio stream, or user
instance. This estimates audiovisual *phase*, not speaker/display latency.
"""
import json
from pathlib import Path
import re
import shutil
import time

import numpy as np

from artifacts import PROBE
from multiplayer import options, profile
from path_tracing import RATE, pcm
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from renditions import http
from stage_optics import backend_used


def round_ms(value):
    return round(float(value), 2)


def collect(client, wave, offset, seconds=5.7):
    """Issue one ordinary test probe request per game tick. Use the same
    monotonic clock for log lines and Wave Writer commits. No test hook in the
    mixer, renderer or production jar. The probe reads the previous frame.
    """
    req=client.d/'cv.request'
    tmp=req.with_suffix('.tmp')
    with wave.open('rb') as src:
        head=src.read(128)
        first=head.index(b'data')+8
    start=wave.stat().st_size
    start-=(start-first)%4
    commits=[]
    samples=[]
    with client.log.open(errors='replace') as log:
        log.seek(0,2)
        zero=time.monotonic()
        msg=None
        while True:
            now=(time.monotonic()-zero)*1000
            written=(wave.stat().st_size-start)*1000/(RATE*4)
            if written>0 and (not commits or written>commits[-1][0]):
                commits.append((written,now))
            if msg is None:
                if now>seconds*1000:
                    break
                tmp.write_text('dance')
                tmp.replace(req)
                msg=''
            msg+=log.read()
            assert 'CV_FAIL' not in msg,msg
            if 'CV_TEST DONE dance' in msg:
                line=next(x for x in msg.splitlines() if 'CV_TEST groups=' in x)
                assert 'groups=1 lamps=1 audio=1' in line and 'ground=true' in line,line
                values=dict(re.findall(r'\b(\w+)=([-+.\dEe]+)',line))
                assert int(values['offset'])==offset
                samples.append([now,float(values.get('height',1)),float(values['flash']),
                                float(values['camera']),int(values['position'])])
                msg=None
            assert now<(seconds+3)*1000,'Missing dance response'
            time.sleep(.001)
    data=pcm(wave,start)
    assert len(samples)>seconds*11 and len(commits)>seconds*10,(len(samples),len(commits))
    # Interpolate consecutive commit timestamps onto the source sample axis.
    # Ignore the first and last partial beat, outside the observed time span.
    level=np.max(np.abs(data),axis=1)
    hit=np.flatnonzero(level>max(100,level.max()*.16))
    assert len(hit)>0,'OpenAL output silent'
    starts=hit[np.r_[True,np.diff(hit)>RATE*.30]]*1000/RATE
    end_ms,commit_ms=np.array(commits).T
    # A window can begin mid-transient, producing a spurious hit at frame 0.
    starts=starts[(starts>150)&(starts<end_ms[-1]-100)]
    assert len(starts)>=9 and np.all(abs(np.diff(starts)-500)<4),starts
    onsets=np.interp(starts,end_ms,commit_ms)
    at,height,flash,camera,_=np.array(samples).T
    beats=onsets[(onsets>at[0]+200)&(onsets<at[-1]-200)]
    # The first downward half-height crossing precedes maximum compression
    # by 40 ms for 2 Hz. Estimate this crossing by linear interpolation.
    # Also report the actual sampled minima without any correction.
    visible=(1-height)/.555
    def rising(sequence):
        i=np.flatnonzero((sequence[:-1]<.5)&(sequence[1:]>=.5))
        return at[i]+(.5-sequence[i])/(sequence[i+1]-sequence[i])*(at[i+1]-at[i])
    def lag(points):
        assert len(beats)>=9 and len(points)>0,(len(beats),len(points))
        matches=np.array([points[np.argmin(abs(points-b))] for b in beats])
        # A missing event must not quietly borrow the neighbouring peak or
        # disappear in the median. Allow frame and writer quantisation.
        assert np.all(np.diff(matches)>0) and np.max(abs(matches-beats-offset))<150,(matches,beats)
        return matches-beats
    down=lag(rising(visible)+40)
    light=lag(rising(flash)+11.5)
    def nearest_peak(seq):
        return np.array([at[np.argmin(np.where(abs(at-b)<250,seq,np.inf))]-b for b in beats])
    report=dict(offsetMs=offset,observations=len(at),capturedBeats=len(beats),
                writerBlockMs=round_ms(np.median(np.diff(end_ms))),
                writerJitterMs=round_ms(np.std(end_ms-commit_ms)),
                sampleIntervalMs=round_ms(np.median(np.diff(at))),
                sampleP95Ms=round_ms(np.percentile(np.diff(at),95)),
                medianCompressionMs=round_ms(np.median(down)),
                medianLightMs=round_ms(np.median(light)),
                medianSampledLowMs=round_ms(np.median(nearest_peak(height))),
                medianSampledCameraLowMs=round_ms(np.median(nearest_peak(camera))),
                medianAbsErrorMs=round_ms(np.median(abs(down-offset))),
                p95AbsErrorMs=round_ms(np.percentile(abs(down-offset),95)),
                pulsesMs=beats.round(2).tolist(),compressionLagsMs=down.round(2).tolist(),
                flashLagsMs=light.round(2).tolist(),
                motionSamples=np.array(samples).round(5).tolist())
    print('MEASURE', {k:v for k,v in report.items() if not isinstance(v,list)},flush=True)
    return report


def run(o):
    name=o.prefix+'beat'
    server=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,server/'eula.txt')
    (server/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    flags=['--fixture','--stage','duo']
    client=fresh(name+'a')
    wave=client/'mix.wav'
    result=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
        fixture='2 Hz synthetic impulses, 44.1 kHz source, 48 kHz OpenAL Soft Wave Writer',
        method='Linear interpolation of observed writer block endpoints and half-compression crossings. '
               'Positive lag means the pose is later than the output impulse. '
               'The 2 Hz animation starts compressing 80 ms before the impact. '
               'Use the 50% crossing plus 40 ms to estimate full compression, '
               'flash 50% crossing plus 11.5 ms to estimate full intensity. '
               'Pose queries sample the previous frame on the client tick. '
               'Estimates include frame, tick, logging and writer timing. No hardware latency measurement.',
        motionColumns=['ms','height','flash','camera','positionMs'],windows=[])
    with Instance(name,'server',*flags,port=o.port).ready() as s, \
            Instance(name+'a','client',*flags,'--capture-noise','--kick','--connect',port=o.port).ready(True) as c:
        c.do('focus','clear','mouse 5 5')
        result['backend']=backend_used(c)
        s.console('time set noon\nweather clear\ngamerule spawn_mobs false\ngamerule send_command_feedback false')
        s.console('tp VinylTest 0.5 -60 -3.5 0 0')
        s.do('lights 0:-54:1:DOWN:77','array 0:-60:0:1:c:77:140000:master')
        c.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=15)
        c.check('dance','groups=1 lamps=1 audio=1 .*offset=0',timeout=15)
        def heads():
            row=json.loads(c.do('heads').split('heads=')[1].splitlines()[0])['0']
            assert row['silence']==0 and row['state']==4114,row  # AL_PLAYING
            return row
        c.do('wait 1')
        result['start']=heads()
        for i,offset in enumerate((0,-100,100,0)):
            if i:
                c.do('menu','tap stageSettings','tap stageReset')
                for _ in range(abs(offset)//10):
                    c.do('tap stageEarlier' if offset<0 else 'tap stageLater')
                c.do('tap return','clear')
                assert json.loads((client/'config/cloudvinyl/client.json').read_text())['stageOffsetMs']==offset
            c.do('wait .65','lightsView')
            result['windows'].append(collect(c,wave,offset))
        result['finish']=heads()
        assert result['start']['cursor']==result['finish']['cursor']
        assert result['finish']['sample']>result['start']['sample']
        result['requests']=http(c)
        assert result['requests']['/signal/900001']==1
        s.do('array 0:-60:0')
        c.check('dance','groups=0 lamps=0 audio=0')
    wave.unlink()
    rows=result['windows']
    for prop in ('medianCompressionMs','medianLightMs','medianSampledLowMs','medianSampledCameraLowMs'):
        base=(rows[0][prop]+rows[-1][prop])/2
        result[prop]=dict(baseline=round_ms(base),earlyShift=round_ms(rows[1][prop]-base),
                          lateShift=round_ms(rows[2][prop]-base),resetDifference=round_ms(rows[-1][prop]-rows[0][prop]))
    report=WORK/(name+'.json')
    report.write_text(json.dumps(result,indent=2)+'\n')
    for prop in ('medianCompressionMs','medianLightMs','medianSampledCameraLowMs'):
        row=result[prop]
        assert abs(row['baseline'])<90 and abs(row['resetDifference'])<50,row
        assert abs(row['earlyShift']+100)<40 and abs(row['lateShift']-100)<40,row
        print('PASS',prop,row)
    result['result']='pass'
    report.write_text(json.dumps(result,indent=2)+'\n')


if __name__=='__main__':
    run(options())
