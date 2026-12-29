"""Measure field tails and render identical, synthetic noise taps for the offline guide."""
import argparse,json,math,os,subprocess,tempfile,wave
from pathlib import Path
import numpy as np
from qa import WORK,ROOT,JAR,SERVER_JAR,digest

RATE=48000
NAMES=('personalOff','outside','forest','cliff','wool','wood','stone','hall','hallFull','hallOld','hallOldFull','cave','tunnel','dive',
       'outsideOld','forestOld','cliffOld','woolOld','woodOld','stoneOld','caveOld','tunnelOld','diveOld')

def decay(data,low,high):
    # Smoothed rectangular passband. Keep guard samples at both ends and
    # fit the decay *after* the initial tap and the strongest early returns.
    fft=np.fft.rfft(np.pad(data,(RATE//4,RATE//4)))
    hz=np.fft.rfftfreq((len(fft)-1)*2,d=1/RATE)
    edge=np.clip(np.minimum((hz-low)/(.25*low),(high-hz)/(.20*high)),0,1)
    window=np.sin(edge*(math.pi/2))**2
    band=np.fft.irfft(fft*window)[RATE//4:][:len(data)]
    # A dark room can lose the entire HF tail before the old fixed gate
    # opens. Do not fit the much longer quantization residue of its bass.
    # 1/12 LSB squared, integrated over this particular bandpass.
    noise=np.mean(window**2)/12
    step=RATE//40
    frames=(band[:len(band)//step*step].reshape(-1,step)**2).mean(axis=1)
    # Tone starts in frame 5. Start 250 ms later where possible, moving
    # back at most 100 ms to obtain 35 dB headroom for a T20 estimate.
    start=15
    while start>11 and frames[start]<noise*10**3.5:start-=1
    if frames[start]<noise*10**3.5:return None
    end=start+1
    while end<len(frames) and frames[end]>noise*4:end+=1
    power=band[start*step:end*step]**2
    total=np.cumsum(power[::-1])[::-1]
    if total[0]<100:return None
    db=10*np.log10(np.maximum(total/total[0],1e-12))
    take=np.flatnonzero((db>=-25)&(db<=-5))
    if len(take)<RATE//20:return None
    slope=np.polyfit(take/RATE,db[take],1)[0]
    return round(-60/slope,3) if slope<0 else None

def run(prefix):
    src=WORK/(prefix+'quality.json')
    quality=json.loads(src.read_text())
    assert quality['sha256']==digest(JAR) and quality['serverSha256']==digest(SERVER_JAR) and quality['result']=='pass'
    previous=json.loads((ROOT/'tools/dsp/hall-reference.json').read_text())
    for key,entry in previous['profiles'].items():
        quality['samples'][key]={'voices':{'0':{'room':dict(directGain=1,directHz=1650,**entry['room'])}}}
    target=WORK/(prefix+'taps')
    target.mkdir(exist_ok=True)
    cp=os.pathsep.join([str(JAR),str(JAR.with_name(JAR.stem+'-gametest.jar')),
        (ROOT/'client/build/test-runtime.txt').read_text().strip()])
    result=dict(sha256=quality['sha256'],serverSha256=quality['serverSha256'],result='pass',sampleRate=RATE,source=src.name,
        description='3-second synthetic filtered noise burst, recorded room parameters, identical input, mono before spatialization',
        estimate='Reverse integrated energy 150-250 ms after onset, stopping above the 16-bit quantization floor. Extrapolated from -5 to -25 dB with at least 35 dB initial headroom. No external impulse responses.',
        samples={})
    with tempfile.TemporaryDirectory(dir=WORK) as tmp:
        combined=Path(tmp)/'rooms.json'
        combined.write_text(json.dumps(quality))
        subprocess.run(['java','-cp',cp,'dev.limao.cloudvinyl.client.RoomLab',str(combined),tmp],check=True)
        for name in NAMES:
            tap=(Path(tmp)/(name+'.tap')).read_bytes()
            data=np.frombuffer(tap,dtype='<i2').astype(float)
            impulse=np.fromfile(Path(tmp)/(name+'.ir'),dtype='<i2').astype(float)
            assert len(data)==len(impulse)==RATE*3 and abs(data).max()<32767
            profile=quality['samples'][name]['voices']['0']['room']
            if name=='personalOff':
                dry=data
                assert not np.count_nonzero(impulse[1:])
            elif not name.startswith('dive'):
                assert impulse[0]==29000
            out=target/(name+'.wav')
            with wave.open(str(out),'wb') as audio:
                audio.setparams((1,2,RATE,len(data),'NONE','not compressed'))
                audio.writeframes(tap)
            reflections=np.flatnonzero(abs(impulse[40:])>=3)+40
            first=round(float(reflections[0])/48,3) if len(reflections) else None
            direct=np.sum(dry**2)
            difference=np.sum((data-dry)**2)
            db=round(10*math.log10(difference/direct),3) if difference else None
            row=result['samples'][name]=dict(space=profile['space'] if name!='personalOff' else 'BYPASS',
                sha256=digest(out),firstReturnMs=first,deltaDb=db,
                lowSeconds=decay(data,110,325),midSeconds=decay(data,430,1250),
                highSeconds=decay(data,3000,6400),peak=int(abs(data).max()))
            if name in previous['profiles']:
                assert row['sha256']==previous['profiles'][name]['wavSha256'],name
            if name.startswith('hall'):
                row['lateEnergy']=int(np.sum(data[round(.365*RATE):round(.705*RATE)]**2))
            print(name,{k:v for k,v in row.items() if k!='sha256'})
    samples=result['samples']
    hall=samples['hall']
    def compare(a,b):
        factor=a['lateEnergy']/b['lateEnergy']
        assert factor>4 and abs(a['peak']-b['peak'])<=1
        return dict(energyRatio=round(factor,4),db=round(10*math.log10(factor),3))
    result['comparison']=dict(previousJar=previous['jarSha256'],windowMs=[240,580],
        synthetic65=compare(hall,samples['hallOld']),synthetic100=compare(samples['hallFull'],samples['hallOldFull']),
        inGame65=compare(quality['output']['hall'],previous['hallOutput65']))
    print('Hall',result['comparison'])
    assert 12<=hall['firstReturnMs']<=29
    assert samples['outside']['midSeconds'] is None and 1.5<hall['midSeconds']<2.4
    assert hall['lowSeconds']>hall['midSeconds']>hall['highSeconds']
    assert samples['cave']['midSeconds']>hall['midSeconds']>samples['stone']['midSeconds']
    assert samples['wool']['deltaDb']<samples['wood']['deltaDb']<samples['stone']['deltaDb']
    (WORK/(prefix+'lab.json')).write_text(json.dumps(result,indent=2)+'\n')

if __name__=='__main__':
    ap=argparse.ArgumentParser()
    ap.add_argument('--prefix',required=True)
    run(ap.parse_args().prefix)
