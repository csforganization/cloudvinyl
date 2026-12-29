"""Measure field tails and render identical, synthetic noise taps for the offline guide."""
import argparse,base64,hashlib,io,json,math,os,subprocess,tempfile,wave
from pathlib import Path
import numpy as np
from qa import WORK,ROOT,JAR,SERVER_JAR,digest

RATE=48000
NAMES=('personalOff','outside','forest','cliff','wool','wood','stone','hall','hallFull','hallOld','hallOldFull','cave','tunnel','dive',
       'outsideOld','forestOld','cliffOld','woolOld','woodOld','stoneOld','caveOld','tunnelOld','diveOld')

# The 1.0.3 release reproduces all 11 pre-split WAV hashes. These are
# measured first-return sample indices from its separate impulse runs.
REFERENCE_CLIENT='50999402052579a61c0072bf7504a2685ba06556ed97525fc704aea70b331aaa'
DRY_PCM='00b76541130a596eb6943109e4aceb3828aa322b7f30cceefc32e3ecde9726ec'
RETURNS={'outsideOld':58,'forestOld':58,'cliffOld':58,'woolOld':718,'woodOld':718,'stoneOld':718,
         'hallOld':1344,'hallOldFull':1344,'caveOld':2304,'tunnelOld':335,'diveOld':40}

def wav_bytes(tap):
    assert len(tap)==2*RATE*3
    out=io.BytesIO()
    with wave.open(out,'wb') as audio:
        audio.setparams((1,2,RATE,3*RATE,'NONE','not compressed'))
        audio.writeframes(tap)
    return out.getvalue()

def first_return(impulse):
    reflections=np.flatnonzero(abs(impulse[40:])>=3)+40
    return int(reflections[0]) if len(reflections) else None

def render(client,classpath,combined,folder):
    cp=os.pathsep.join([str(client),*classpath])
    subprocess.run(['java','-cp',cp,'dev.limao.cloudvinyl.client.RoomLab',str(combined),str(folder)],check=True)

def history(profiles,reference_client,classpath,combined,folder):
    assert set(profiles)==set(RETURNS)=={k for k in NAMES if 'Old' in k}
    if reference_client:
        if digest(reference_client)!=REFERENCE_CLIENT:
            raise ValueError('Expected the 1.0.3 release client with SHA-256 '+REFERENCE_CLIENT)
        folder.mkdir()
        render(reference_client,classpath,combined,folder)
        assert digest(folder/'personalOff.tap')==DRY_PCM,'Reference noise burst changed'
        clips={k:wav_bytes((folder/(k+'.tap')).read_bytes()) for k in profiles}
        for name,frame in RETURNS.items():
            impulse=np.fromfile(folder/(name+'.ir'),dtype='<i2').astype(float)
            assert len(impulse)==RATE*3 and first_return(impulse)==frame,name
    else:
        # room_demo.packed omits the trailing zero bits. Recover the exact
        # archived WAV, including its header, without running page scripts.
        archive=ROOT/'docs/环境试听.html'
        if not archive.is_file():
            raise FileNotFoundError('Restore docs/环境试听.html or supply --reference-client')
        page=archive.read_text(encoding='utf8')
        rows,_=json.JSONDecoder().raw_decode(page,page.index('const rows=')+len('const rows='))
        clips={}
        for row in rows:
            k=row['key']
            if k not in profiles:continue
            assert k not in clips and 0<=row['silence']<=4*RATE*3,k
            packed=row['wav']+'A'*row['silence']
            clips[k]=base64.b64decode(packed+'='*(-len(packed)%4),validate=True)
    for k,profile in profiles.items():
        if k not in clips or hashlib.sha256(clips[k]).hexdigest()!=profile['wavSha256']:
            raise ValueError('Missing or incorrect historical WAV: '+k)
    return clips

def replay(name,archived,current,first):
    # Premultiplying wet into individual returns changes float rounding.
    # Never substitute the current engine's samples for the historical WAV.
    # Verify both pointwise error and total energy against the checked archive.
    difference=current-archived
    maximum=int(abs(difference).max())
    energy=int(np.sum(archived**2))
    delta=int(np.sum(current**2))-energy
    assert first==RETURNS[name] and maximum<=1,(name,first,maximum)
    assert abs(delta)*32768<=energy,(name,delta,energy)
    return dict(changedSamples=int(np.count_nonzero(difference)),maxDeltaLsb=maximum,
                energyDeltaPpm=round(delta*1e6/energy,6))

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

def run(prefix,reference_client=None,packaged=False):
    if not __debug__:raise RuntimeError('Room checks require Python assertions')
    src=ROOT/'docs/evidence/quality.json' if packaged else WORK/(prefix+'quality.json')
    quality=json.loads(src.read_text())
    assert quality['sha256']==digest(JAR) and quality['serverSha256']==digest(SERVER_JAR) and quality['result']=='pass'
    reference=ROOT/'tools/dsp/hall-reference.json'
    previous=json.loads(reference.read_text())
    for key,entry in previous['profiles'].items():
        quality['samples'][key]={'voices':{'0':{'room':dict(directGain=1,directHz=1650,**entry['room'])}}}
    target=WORK/(prefix+'taps')
    target.mkdir(parents=True,exist_ok=True)
    classpath=[str(JAR.with_name(JAR.stem+'-gametest.jar')),(ROOT/'client/build/test-runtime.txt').read_text().strip()]
    result=dict(sha256=quality['sha256'],serverSha256=quality['serverSha256'],result='pass',sampleRate=RATE,source=src.name,
        description='3-second synthetic filtered noise burst, recorded room parameters, identical input, mono before spatialization',
        estimate='Reverse integrated energy 150-250 ms after onset, stopping above the 16-bit quantization floor. Extrapolated from -5 to -25 dB with at least 35 dB initial headroom. No external impulse responses.',
        inputSha256=digest(src),
        history=dict(source='1.0.3 replay' if reference_client else 'archived WAVs in docs/环境试听.html',
            referenceSha256=digest(reference),dryPcmSha256=DRY_PCM,
            referenceClientSha256=REFERENCE_CLIENT if reference_client else None,
            method='Historical WAVs verified against hall-reference.json. Current client also replays the same profiles. '
                   'First return must match the historical impulse, sample error at most 1 LSB, relative energy error at most 1/32768.',
            replay={}),samples={})
    with tempfile.TemporaryDirectory(dir=WORK) as tmp:
        combined=Path(tmp)/'rooms.json'
        combined.write_text(json.dumps(quality))
        historical=history(previous['profiles'],reference_client,classpath,combined,Path(tmp)/'reference')
        render(JAR,classpath,combined,tmp)
        for name in NAMES:
            tap=(Path(tmp)/(name+'.tap')).read_bytes()
            data=np.frombuffer(tap,dtype='<i2').astype(float)
            impulse=np.fromfile(Path(tmp)/(name+'.ir'),dtype='<i2').astype(float)
            assert len(data)==len(impulse)==RATE*3 and abs(data).max()<32767
            profile=quality['samples'][name]['voices']['0']['room']
            if name=='personalOff':
                dry=data
                assert hashlib.sha256(tap).hexdigest()==DRY_PCM,'Noise burst must match the historical input'
                assert not np.count_nonzero(impulse[1:])
            elif not name.startswith('dive'):
                assert impulse[0]==29000
            out=target/(name+'.wav')
            frame=first_return(impulse)
            if name in historical:
                clip=historical[name]
                with wave.open(io.BytesIO(clip),'rb') as audio:
                    assert (audio.getnchannels(),audio.getsampwidth(),audio.getframerate(),audio.getnframes())==(1,2,RATE,RATE*3)
                    archived=np.frombuffer(audio.readframes(RATE*3),dtype='<i2').astype(float)
                result['history']['replay'][name]=dict(pcmSha256=hashlib.sha256(tap).hexdigest(),
                    **replay(name,archived,data,frame))
                data=archived
            else:
                clip=wav_bytes(tap)
            out.write_bytes(clip)
            first=round(frame/48,3) if frame is not None else None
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
    ap.add_argument('--reference-client',type=Path,help='recompute the archived references using the 1.0.3 release client')
    ap.add_argument('--packaged',action='store_true',help='read measured profiles from the source package')
    args=ap.parse_args()
    run(args.prefix,args.reference_client,args.packaged)
