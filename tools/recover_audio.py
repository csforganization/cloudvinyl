"""Dedicated server, Dynamic FPS, duplicate and mixed playback after real native channel loss."""
from collections import Counter
import json,re,shutil,time
from qa import SERVER_JAR, JAR, WORK, Instance, digest, fresh
from multiplayer import options,profile
from mix_levels import measure

def run(o):
    name=o.prefix+'repair'
    root=fresh(name)
    shutil.copyfile(o.eula_file,root/'eula.txt')
    assert 'eula=true' in (root/'eula.txt').read_text().splitlines()
    ops=[profile('VinylTest',2)]
    if o.owner:ops.append(profile(o.owner,4))
    (root/'ops.json').write_text(json.dumps(ops,indent=2)+'\n')
    folder=fresh(name+'client')
    wave=folder/'mix.wav'
    result=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),instance=name,checks=[],states={})
    def ok(text):
        result['checks'].append(text)
        print('PASS',text,flush=True)
    def sample():
        a=wave.stat().st_size
        time.sleep(2.4)
        return measure(wave,(a,wave.stat().st_size))
    base=['--fixture','--stage','duo']
    with Instance(name,'server',*base,port=o.port).ready() as server, \
            Instance(name+'client','client',*base,'--connect','--capture-noise','--dynamic-fps',port=o.port) as c:
        c.ready(True)
        c.do('focus','clear','wait 0.5','window true')
        server.do('stand')
        server.do('bank 2:1 3:1 4:2')
        def ready(n,groups):
            return c.check('mix',f'tracked={n} ready={n} channels={n} feeds={groups} windows={groups} pool={groups} failed=0',timeout=10)
        def snap(key,n=3,groups=2):
            state=ready(n,groups)
            raw=c.check('clocks',f'paused=false integrated=false frozen=false tracked={n} voices={n}')
            rows=[dict(id=int(sid),pos=int(pos),epoch=int(epoch),pipe=pipe,state=status) for sid,pos,epoch,pipe,status in re.findall(
                    r'clock id=(\d+) pos=(\d+) epoch=(\d+) bytes=\d+ pipe=(\d+) start=\d+ state=(\w+)',raw)]
            assert len(rows)==n and all(x['state']=='playing' for x in rows),(key,raw)
            result['states'][key]=dict(rows=rows,mix=state)
            return rows
        def pipes(rows):return {r['pipe'] for r in rows}
        def counts():return dict(Counter(re.findall(r'CV_TEST HTTP /signal/(\d+) 200',c.read())))
        ready(3,2)
        time.sleep(.6)
        first=snap('first')
        assert counts()=={'900001':1,'900002':1}
        c.do('pausegame')
        c.check('window','paused=false screen=PauseScreen')
        c.do('away')
        result['away']=c.check('window','focused=false .*paused=false screen=PauseScreen power=UNFOCUSED',timeout=8)
        time.sleep(1.8)
        bg=snap('background')
        result['backgroundWave']=sample()
        c.do('focus')
        c.check('window','focused=true .*paused=false screen=PauseScreen power=FOCUSED')
        time.sleep(1.15)
        fg=snap('foreground')
        c.do('clear')
        assert min(x['pos'] for x in fg)>max(x['pos'] for x in bg)>max(x['pos'] for x in first)
        assert result['backgroundWave']['minSectionRms']>1
        ok('multiplayer Esc and a real window switch keep all three positions advancing with Dynamic FPS')
        old=fg
        for i in range(3):
            c.do('losevoice 900001')
            time.sleep(1.15)
            rows=snap('loss'+str(i+1))
            assert len(pipes(rows)&pipes(old))==2
            assert min(r['pos'] for r in rows)>max(r['pos'] for r in old)
            duplicates=[r['pos'] for r in rows if r['id']==900001]
            assert len(duplicates)==2 and max(duplicates)-min(duplicates)<90,duplicates
            old=rows
        assert counts()=={'900001':1,'900002':1}
        ok('three consecutive losses in one duplicate, only one voice replaced per loss and no additional audio requests')
        c.do('stopaudio')
        time.sleep(1.3)
        after=snap('all')
        assert not pipes(after)&pipes(old)
        assert counts()=={'900001':1,'900002':1}
        result['recoveredWave']=sample()
        assert result['recoveredWave']['minSectionRms']>1
        ok('complete mixer loss restores the two copies and independent track using the two original streams')
        server.do('bank 2:0 3:0 4:0')
        ready(0,0)
        server.do('bank 3:1')
        ready(1,1)
        c.do('losevoice 900001')
        server.do('eject')
        ready(0,0)
        server.do('play')
        freshDisc=snap('reinsert',1,1)
        assert freshDisc[0]['pos']<2000
        result['reinsertWave']=sample()
        assert result['reinsertWave']['minSectionRms']>1
        assert counts()=={'900001':3,'900002':1}
        ok('dropping a voice and immediately ejecting does not suppress a new insertion in the same block')
        server.do('eject')
        ready(0,0)
        time.sleep(.4)
        result['silence']=sample()
        assert result['silence']['peak']<=1
        ready(0,0)
        assert not 'CV_TEST HTTP' in server.read()
        ok('all channels retire after ejection, no background attempt revives them or reaches the server')
        c.do('command cloudvinyl')
        c.check('songs','selection=900001')
        c.do('tap preview')
        c.check('preview','正在试听.*playing=true failed=false')
        time.sleep(1)
        c.do('stopaudio')
        c.check('preview','声音意外停止.*control=重试.*failed=true')
        stopped=int(re.search(r'elapsed=(\d+)',c.do('screen'))[1])
        assert stopped>950,stopped
        beforeRetry=counts()
        c.do('tap preview')
        c.check('preview','正在试听.*playing=true failed=false')
        resumed=int(re.search(r'elapsed=(\d+)',c.do('screen'))[1])
        assert stopped<=resumed<stopped+1200,(stopped,resumed)
        result['previewRetry']=dict(stopped=stopped,resumed=resumed,requestsBefore=beforeRetry,requestsAfter=counts())
        result['previewWave']=sample()
        assert result['previewWave']['minSectionRms']>1
        assert counts()==beforeRetry=={'900001':4,'900002':1}
        ok('manual preview retry after a forced mixer stop restores measured output at the saved offset without opening a new stream')
        result['requests']=counts()
        result['grants']=c.read().count('CV_TEST HTTP /api/song/enhance/player/url 200')
        assert result['grants']==5,result['grants']
        c.do('close','leave')
        c.check('screen','TitleScreen')
    result['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(result,indent=2,ensure_ascii=False)+'\n')
    wave.unlink()
    print('PASS',name)
if __name__=='__main__':run(options())
