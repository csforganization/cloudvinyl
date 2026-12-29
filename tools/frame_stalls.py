"""Hold the render thread longer than four PCM buffers and measure actual mixer output."""
from collections import Counter
from pathlib import Path
import json,os,re,shutil,time
from multiplayer import options,profile
from mix_levels import measure
from renditions import until
from qa import SERVER_JAR, JAR,WORK,Instance,digest,fresh

def run(opt):
    name=opt.prefix+'frames'
    d=fresh(name)
    if opt.eula_file:
        assert 'eula=true' in Path(opt.eula_file).read_text().splitlines()
        shutil.copyfile(opt.eula_file,d/'eula.txt')
    else:
        assert os.getenv('CV_ACCEPT_EULA')=='true'
    ops=[profile('VinylTest',2)]
    if opt.owner:ops.append(profile(opt.owner,4))
    (d/'ops.json').write_text(json.dumps(ops,indent=2)+'\n')
    client=name+'client'
    wave=fresh(client)/'mix.wav'
    common=['--fixture','--stage','duo']
    data={'sha256':digest(JAR),'serverSha256':digest(SERVER_JAR),'instance':name,'stallMs':1750,'scenarios':[]}
    with Instance(name,'server',*common,port=opt.port).ready() as s, \
            Instance(client,'client',*common,'--connect','--capture-noise',port=opt.port) as c:
        c.ready(True)
        s.console('tp VinylTest 0.5 -60 -1.5 0 0')
        c.do('focus','clear','mouse 10 10')
        s.do('bank 0:1 1:1 2:1 3:1 4:2 5:3')
        def requests():
            return dict(Counter(re.findall(r'CV_TEST HTTP (\S+) \d+ id=',c.read())))
        def sample(hrtf):
            state=c.do('mix')
            c.do('audio')
            time.sleep(.23)
            line=c.read().split('CV_TEST DO audio')[-1]
            assert 'tracked=6 ready=6 channels=6 feeds=3 windows=3 pool=3 failed=0' in state,state
            assert line.count('openal playing=true distance=64.0')==6,line
            assert line.count('relative=0 directional='+str(hrtf).lower()+' hrtf='+str(hrtf).lower())==6,line
            positions={key:int(value) for key,value in re.findall(r'sound pos=BlockPos\{(.+?)\} elapsed=(\d+)',line)}
            assert len(positions)==6
            playing=until(c,lambda data:len(data['voices'])==6 and all('cursor' in v and v['bytes']>0 for v in data['voices'].values()))
            cursors={x:row['cursor'] for x,row in playing['voices'].items()}
            return {'state':state,'positions':positions,'requests':requests(),'cursors':cursors}
        c.check('mix','tracked=6 ready=6 channels=6 feeds=3 windows=3',timeout=15)
        for hrtf in (False,True):
            if hrtf:
                c.do('command cloudvinyl')
                c.check('songs','selection=900001')
                c.do('tap preview')
                c.check('screen','playing=true buffer=false')
                c.do('directional true')
                c.check('screen','active=6 .*playing=true buffer=false')
            c.do('wait 1.8')
            before=sample(hrtf)
            prior=before['requests']
            assert prior['/api/song/enhance/player/url']==3+int(hrtf)
            assert sum(v for k,v in prior.items() if k.startswith('/signal/'))==3+int(hrtf)
            first=wave.stat().st_size
            stamp=time.monotonic()
            c.do('longframe','wait 1.5','mix')
            trace=measure(wave,(first,wave.stat().st_size))
            if hrtf:
                c.check('preview','正在试听.*playing=true failed=false')
            after=sample(hrtf)
            elapsed=round((time.monotonic()-stamp)*1000)
            assert prior==after['requests'],(prior,after)
            for key,old in before['positions'].items():
                assert abs(after['positions'][key]-old-elapsed)<1100,(before,after,elapsed)
            data['scenarios'].append(dict(directional=hrtf,preview=hrtf,before=before,after=after,output=trace))
            print('Mixer continuity',trace,'same cursors',before['cursors']==after['cursors'])
            print('PASS 6 positioned voices, 3 distinct tracks, directional',hrtf,'without reconnect')
        c.do('close')
        s.do('bank 0:0 1:0 2:0 3:0 4:0 5:0')
        c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0 failed=0')
        assert 'CV_TEST HTTP' not in s.read()
    wave.unlink()
    assert all(row['before']['cursors']==row['after']['cursors'] and row['output']['minSectionRms']>1
               for row in data['scenarios']), 'PCM queue drained during a long frame'
    data['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(data,indent=2,ensure_ascii=False)+'\n')
    print('PASS',name)

if __name__=='__main__':run(options())
