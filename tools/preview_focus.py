"""Check per-client preview isolation in the native mixer, with synthetic audio and vanilla effects."""
from collections import Counter
import json, math, re, shutil, time
from qa import SERVER_JAR, Instance, JAR, WORK, digest, fresh
from multiplayer import options,profile
from mix_levels import measure

def run(o):
    name=o.prefix+'solo'
    folder=fresh(name)
    shutil.copyfile(o.eula_file,folder/'eula.txt')
    assert 'eula=true' in (folder/'eula.txt').read_text().splitlines()
    ops=[profile('VinylTest',2)]
    if o.owner:ops.append(profile(o.owner,4))
    (folder/'ops.json').write_text(json.dumps(ops)+'\n')
    wave=fresh(name+'client')/'mix.wav'
    fresh(name+'peer')
    data=dict(instance=name,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),checks=[],gains={},requests={},clocks={},output={})
    def ok(s):
        print('PASS',s,flush=True)
        data['checks'].append(s)
    base=['--fixture','--stage','duo']
    with Instance(name,'server',*base,port=o.port).ready() as s, \
            Instance(name+'client','client',*base,'--capture-noise','--connect','--height','960',port=o.port) as a, \
            Instance(name+'peer','client',*base,'--loader','0.19.3','--api','0.154.0','--connect','--user','GuestTest',port=o.port) as b:
        a.ready(True)
        b.ready(True)
        assert all(op in json.loads((folder/'ops.json').read_text()) for op in ops)
        for c in (b,a):c.do('focus','clear','mouse 6 6')
        s.console('tp VinylTest 0.5 -60 -1.5 0 0')
        s.console('tp GuestTest 1.5 -60 0.5 0 26')
        s.do('setup')
        def req(c):
            return dict(Counter(re.findall(r'CV_TEST HTTP (\S+) \d+ id=',c.read())))
        def levels(tag,world=1,preview=None,ambient=None,weather=None,c=a,n=3):
            expected={'world':[world]*n}
            if not n:expected={}
            if preview!=None:expected['preview']=[preview]
            deadline=time.monotonic()+8
            def matches(v):
                # Vanilla randomly picks a sound variant on play. Read its actual base gain.
                for key,slider in [('AMBIENT',ambient),('WEATHER',weather)]:
                    if slider is None:continue
                    weight=v.get('base'+key,[])
                    if len(weight)!=1 or weight[0]<=0:return False
                    expected[key]=[weight[0]*slider]
                return all(len(v.get(k,[]))==len(expected.get(k,[])) and all(
                    math.isclose(x,y,abs_tol=.0001) for x,y in zip(expected.get(k,[]),v.get(k,[])))
                    for k in set(expected)|{'world','preview','AMBIENT','WEATHER'})
            while True:
                msg=c.do('levels')
                raw=json.loads(re.search(r'levels=({[^\n]*})',msg)[1])
                if matches(raw):break
                if time.monotonic()>deadline:raise AssertionError((tag,expected,raw))
                time.sleep(.2)
            if preview:
                assert all(x==0 for x in raw.get('other',[])),raw
            data['gains'][tag]=raw
            data['requests'][tag]=req(c)
        def output(tag):
            time.sleep(.35)
            start=wave.stat().st_size
            time.sleep(2.5)
            data['output'][tag]=measure(wave,(start,wave.stat().st_size))
            print(tag,data['output'][tag])
        def clocks(tag):
            seq=a.do('clocks')
            entries={pipe:dict(id=int(song),pos=int(pos),epoch=int(stamp),bytes=int(count))
                for song,pos,stamp,count,pipe in re.findall(
                    r'clock id=(\d+) pos=(\d+) epoch=(\d+) bytes=(\d+) pipe=(\d+) start=\d+ state=playing',seq)}
            assert len(entries)==3,(seq,entries)
            data['clocks'][tag]=entries
        def begin():
            a.do('tap preview')
            a.check('preview','正在试听.*playing=true failed=false',timeout=10)
        def pick(who,id):
            who.do('field 0 '+str(id),'tap search')
            who.check('songs',f'selection={id}')
        s.do('bank 2:1 3:1 5:2')
        for who in (a,b):
            who.check('mix','tracked=3 ready=3 channels=3 feeds=2 windows=2 pool=2 failed=0',timeout=10)
        a.do('loop AMBIENT 0.4','command cloudvinyl')
        a.check('songs','selection=900001')
        levels('before',ambient=.4)
        clocks('before')
        output('before')
        begin()
        levels('solo',0,.65,0)
        output('solo')
        levels('peer',c=b)
        assert data['requests']['before']['/signal/900001']==1 and data['requests']['solo']['/signal/900001']==2
        assert data['requests']['peer']['/signal/900001']==1
        assert data['output']['before']['rms']>2*data['output']['solo']['rms'] and data['output']['solo']['minSectionRms']>1
        ok('only the preview has nonzero gain on the first client, even for the same song, with no effect on the second')
        a.do('loop WEATHER 0.28','loop AMBIENT 0.15','records 0.5','wait .45')
        levels('liveChanges',0,.325,0,0)
        a.shot('preview-focus')
        clocks('during')
        a.do('tap preview')
        a.check('preview','已暂停')
        levels('paused',.5,None,.15,.28)
        output('restored')
        clocks('after')
        assert data['output']['restored']['rms']>data['output']['solo']['rms']*2
        for p,first in data['clocks']['before'].items():
            middle=data['clocks']['during'][p]
            last=data['clocks']['after'][p]
            assert first['pos']<middle['pos']<last['pos'] and first['bytes']<middle['bytes']<last['bytes']
            assert abs(last['epoch']-first['epoch']-last['pos']+first['pos'])<250
        ok('new native effect, existing loop and live category changes stay masked until pause, all three world pipes advance in place')
        begin()
        levels('resumed',0,.325,0,0)
        a.do('tap mute')
        levels('silentPreview',.5,0,.15,.28)
        a.do('tap mute','scrub bar.progress 0.18')
        levels('seek',0,.325,0,0)
        a.do('tap stop')
        levels('stopped',.5,None,.15,.28)
        assert all(data['requests'][k]==data['requests']['solo'] for k in ('liveChanges','paused','resumed','silentPreview','seek','stopped'))
        ok('mute, unmute, seek and stop restore live settings without reconnecting or fetching another grant')
        a.do('loop AMBIENT -1','loop WEATHER -1','records 1')
        begin()
        levels('newPreview',0,.65)
        a.do('directional true','wait .8')
        levels('deviceReload',0,.65)
        a.do('tap settings','tap done','close')
        levels('closed')
        assert data['requests']['newPreview']==data['requests']['deviceReload']==data['requests']['closed']
        ok('directional audio reload preserves isolation, returning through settings and closing the shop releases it')
        a.do('command cloudvinyl')
        a.check('songs','selection=900001')
        pick(a,900022)
        a.do('tap preview')
        a.check('screen','playing=true buffer=true')
        levels('buffering')
        a.do('tap preview')
        a.check('preview','已取消试听')
        levels('cancelled')
        pick(a,900011)
        a.do('tap playSelected')
        a.check('preview','音源暂不可用.*failed=true')
        levels('failure')
        pick(a,900009)
        a.do('tap playSelected')
        a.check('preview','正在试听授权片段')
        levels('clip',0,.65)
        a.do('scrub bar.progress 0.91')
        a.check('preview','试听结束',timeout=6)
        levels('ended')
        ok('a pending grant, cancellation, failed HTTP request and natural end all leave the background audible')
        a.do('close')
        b.do('focus','clear','sneakuse')
        b.check('screen','ShopScreen')
        b.check('buttons','filter')
        b.do('tap filter','tap filter.RECORD')
        b.check('songs','songs=10 .*selection=900001')
        b.do('tap preview')
        b.check('preview','正在试听')
        levels('bench',0,.65,c=b)
        levels('otherPlayer')
        b.shot('bench-filter')
        b.do('close')
        levels('benchClosed',c=b)
        a.do('focus','command cloudvinyl')
        a.check('filtered','filtered=OFF keep=true raw=12')
        begin()
        levels('beforeLoss',0,.65)
        a.do('wait 1.2','stopaudio')
        a.check('preview','声音意外停止.*failed=true')
        levels('afterLoss')
        begin()
        levels('retry',0,.65)
        assert data['requests']['beforeLoss']==data['requests']['retry']
        a.do('close')
        levels('afterRetry')
        assert 'CV_TEST HTTP' not in s.read()
        ok('guest engraver preview is isolated locally, no server audio, mixer loss and retry release and reacquire the correct stream')
        s.do('bank 2:0 3:0 5:0')
        for who in (a,b):
            who.check('screen','active=0 mixed=0')
            who.do('clear','leave')
    data['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(data,indent=2,ensure_ascii=False)+'\n')
    wave.unlink()

if __name__=='__main__':run(options())
