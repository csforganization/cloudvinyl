"""Measure actual stereo output of two game clients using only local synthetic noise."""
import json,os,re,shutil,struct,time
import numpy as np
from multiplayer import options,profile
from qa import SERVER_JAR, JAR,WORK,Instance,digest,fresh

def run(opt):
    name=opt.prefix+'acoustics'
    directory=fresh(name)
    if opt.eula_file:
        assert 'eula=true' in open(opt.eula_file).read().splitlines()
        shutil.copyfile(opt.eula_file,directory/'eula.txt')
    else: assert os.getenv('CV_ACCEPT_EULA')=='true'
    ops=[profile('VinylTest',2)]
    if opt.owner: ops.append(profile(opt.owner,4))
    (directory/'ops.json').write_text(json.dumps(ops,indent=2)+'\n')
    common=['--fixture','--stage','duo']
    def client(user,*extra):
        ident=opt.prefix+'ears'+user
        fresh(ident)
        flags=['--directional'] if opt.directional else []
        return Instance(ident,'client',*common,'--capture-noise','--connect','--user',user,*flags,*extra,port=opt.port)
    def sample_path(listener):
        return listener.d/'mix.wav'
    segments={}
    with Instance(name,'server',*common,port=opt.port) as server:
        server.ready()
        assert all(op in json.loads((directory/'ops.json').read_text()) for op in ops)
        with client('VinylTest','--loader','0.19.3','--api','0.154.0') as a, client('GuestTest') as b:
            for c in (a,b):
                c.ready(True)
                assert 'Wave File Writer' in c.read() and sample_path(c).is_file()
                c.do('clear')
            def position(who,x,z,yaw=0):
                server.console(f'tp {who} {x} -60 {z} {yaw} 0')
            def section(label,audio=True):
                time.sleep(.65)
                for c in (a,b):
                    count=int(c==a or audio)
                    c.check('screen',f'active={count} ',timeout=10)
                    c.do('audio')
                time.sleep(.55)
                starts=[sample_path(c).stat().st_size for c in (a,b)]
                time.sleep(2.1)
                ends=[sample_path(c).stat().st_size for c in (a,b)]
                segments[label]=list(zip(starts,ends))
                print(label,segments[label],flush=True)
                if label=='near':
                    flag=str(opt.directional).lower()
                    for c in (a,b):
                        c.wait('relative=0 directional='+flag+' hrtf='+flag+r' hrtfStatus='+str(int(opt.directional)),timeout=2)
            position('VinylTest',0.5,-1.5)
            position('GuestTest',110.5,2.5)
            server.do('play')
            section('outside',False)
            position('GuestTest',0.5,-1.5)
            section('near')
            position('GuestTest',0.5,-29.5)
            section('middle')
            position('GuestTest',0.5,-53.5)
            section('far')
            position('GuestTest',-7.5,2.5)
            section('left')
            position('GuestTest',-7.5,2.5,180)
            section('turned')
            position('GuestTest',8.5,2.5)
            section('right')
            b.do('records 0')
            section('muted',False)
            b.do('records 1')
            b.check('screen','active=1 mixed=[1-9]',timeout=12)
            section('unmuted')
            server.do('eject')
            for c in (a,b): c.check('screen','active=0 ')
            time.sleep(1)
            starts=[sample_path(c).stat().st_size for c in (a,b)]
            time.sleep(1.4)
            segments['ejected']=list(zip(starts,[sample_path(c).stat().st_size for c in (a,b)]))
        assert 'CV_TEST HTTP' not in server.read()
    data={'sha256':digest(JAR),'serverSha256':digest(SERVER_JAR),'instance':name,'source':'local synthetic pink noise via loopback HTTP',
          'device':'OpenAL Soft Wave File Writer','sampleRate':48000,'units':'signed 16-bit stereo PCM RMS',
          'directionalAudio':opt.directional,'alcHrtfStatus':int(opt.directional),'sourceRelative':False,
          'listeners':{'reference':'0.19.3 / 0.154.0','moving':'0.20.1 / 0.161.2'},'windows':{}}
    def load(c,span):
        with sample_path(c).open('rb') as fh:
            header=fh.read(128)
            assert header[:4]==b'RIFF' and header[8:12]==b'WAVE'
            fmt=header.index(b'fmt ')+8
            assert struct.unpack_from('<HI',header,fmt+2)==(2,48000) and struct.unpack_from('<H',header,fmt+14)[0]==16
            offset=header.index(b'data')+8
            start,end=span
            count=(end-start)//4
            assert count>48000
            fh.seek(start-((start-offset)%4))
            return np.frombuffer(fh.read(4*count),dtype='<i2').astype(np.float64).reshape(-1,2)
    def rms(values):
        return np.sqrt(np.mean(values**2,axis=0)).round(3).tolist()
    def offset(x,y):
        n=max(len(x),len(y))
        size=1<<((n*2).bit_length())
        corr=np.fft.irfft(np.fft.rfft(x,size)*np.fft.rfft(y,size).conj(),size)
        peak=int(np.argmax(corr))
        shift=peak-size if peak>size//2 else peak
        return round(1000*abs(shift)/48000,1),round(float(corr[peak]/np.sqrt((x@x)*(y@y))),4)
    for label,(sa,sb) in segments.items():
        x,y=load(a,sa),load(b,sb)
        row={'reference':rms(x),'moving':rms(y)}
        if label in ('near','middle','far'):
            row['relativeRms']=round(float(np.mean(row['moving'])/np.mean(row['reference'])),3)
            row['signalLagMs'],row['correlation']=offset(x[:,0],y[:,0])
        data['windows'][label]=row
        print(label,row,flush=True)
    d=data['windows']
    assert 0.70<d['near']['relativeRms']<1.3 and 0.32<d['middle']['relativeRms']<0.75 and .04<d['far']['relativeRms']<.26
    for label in ('near','middle','far'):
        assert d[label]['correlation']>.45 and d[label]['signalLagMs']<750
    left,right=d['left']['moving'],d['right']['moving']
    assert left[0]>left[1]*1.5 and right[1]>right[0]*1.5
    turned=d['turned']['moving']
    assert turned[1]>turned[0]*1.5
    for label in ('outside','muted','ejected'):
        assert max(d[label]['moving'])<1
    assert max(d['muted']['reference'])>4 and max(d['unmuted']['moving'])>4 and max(d['ejected']['reference'])<1
    data['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(data,indent=2)+'\n')
    for c in (a,b): sample_path(c).unlink()
    print('PASS',name)

if __name__=='__main__':run(options())
