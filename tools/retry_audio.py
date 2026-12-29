"""One-shot loopback failures through the production client, real jukeboxes, OpenAL and Jade."""
from pathlib import Path
import json,re,shutil,time
from artifacts import PROBE
from ceiling import heads,spread
from mix_levels import measure
from multiplayer import options,profile
from qa import Instance,JAR,SERVER_JAR,WORK,digest,fresh
from renditions import http,signals

def run(o):
    name=o.prefix+'retry'
    root,ear=fresh(name),fresh(name+'ear')
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,root/'eula.txt')
    (root/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    sample=signals(root)
    for f in sample.iterdir(): (ear/f.name).hardlink_to(f)
    wave=ear/'mix.wav'
    out=dict(instance=name,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
             checks=[],snapshots={},fixture='loopback HTTP, synthetic noise, OpenAL Soft Wave output')
    args=['--fixture','--stage','duo']
    def ok(text):
        print('PASS',text,flush=True)
        out['checks'].append(text)
    def fault(song,mode): (ear/f'fault-{900000+song}-{mode}').touch()
    def attempts(song,kind='signal'):
        pattern={'signal':'/signal/[^ ]+', 'grant':'/api/song/enhance/player/url','detail':'/api/v3/song/detail'}[kind]
        return [(int(s),int(t)) for s,t in re.findall('CV_TEST HTTP '+pattern+r' (\d+) id='+str(900000+song)+r' at=(\d+)',c.read())]
    def twice(song,kind='signal'):
        data=attempts(song,kind)
        assert [s for s,t in data]==[503,200] and 1000<=data[1][1]-data[0][1]<4000,data
        return data[1][1]-data[0][1]
    def band(song,xs,period=120000,loop=False,mixed=False):
        def spec(x):
            role=('masterloop' if loop else 'master') if x==0 else 'follow'
            edition='s' if mixed and x%2 else 'c'
            return f'{x}:-60:2:{song}:{edition}:{song}:{period}:{role}'
        s.do('array '+' '.join(map(spec,xs)))
    def mix(n,voices,feeds=1,failures=0):
        return c.check('mix',f'tracked={n} ready={voices} channels={voices} feeds={feeds} windows={feeds} pool=\\d+ failed={failures}\\b',timeout=12)
    def clear(xs):
        s.do('array '+' '.join(f'{x}:-60:2' for x in xs))
        c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0 failed=0')
    def report(label,n,feeds=1,min_ms=0):
        mixinfo=mix(n,min(n,7),feeds)
        time.sleep(.5)
        rows=[heads(c) for _ in range(3)]
        assert all(len(r)==min(n,7) for r in rows)
        skew=max(map(spread,rows))
        assert skew<1 and min(v['sample']*1000/v['rate'] for v in rows[0].values())>min_ms,(label,skew,rows)
        out['snapshots'][label]=dict(heads=rows,maxSpreadMs=skew,mix=mixinfo,requests=http(c))
        return {x:v['cursor'] for x,v in rows[-1].items()}
    with Instance(name,'server',*args,port=o.port).ready() as s, \
            Instance(ear.name,'client',*args,'--connect','--jade','--directional','--capture-noise',port=o.port).ready(True) as c:
        c.do('focus','clear','mouse 6 6')
        # Keep animals in the disposable flat world from nudging the player off the master.
        s.console('gamerule spawn_mobs false\nkill @e[type=!minecraft:player,x=0,y=-60,z=0,distance=..80]')
        s.console('tp VinylTest .5 -60 .5 0 36')
        fault(1,'media')
        band(1,range(-15,16))
        mix(31,0,0,31)
        band(1,[16])
        before=report('full',32,min_ms=1100)
        out['initialDelayMs']=twice(1)
        assert len(attempts(1,'grant'))==2 and len(attempts(1,'detail'))==1
        begin=wave.stat().st_size
        time.sleep(2.3)
        out['output']=measure(wave,(begin,wave.stat().st_size))
        assert out['output']['minSectionRms']>1
        ok('31 speakers plus a late 32nd, one 503, one retry, seven aligned audible voices at the live offset')
        c.do('losevoice 900001 empty')
        c.wait('CV_TEST empty native voice')
        time.sleep(1)
        after=report('zero',32,min_ms=4000)
        lost=int(re.search(r'CV_TEST empty native voice (\d+)',c.read())[1])
        assert set(before.values())-set(after.values())=={lost} and len(attempts(1))==2
        ok('Zero-byte channel loss replaces just that voice without any network request')
        clear(range(-15,17))
        xs=range(-3,4)
        for song,mode in [(2,'grant'),(3,'detail')]:
            fault(song,mode)
            band(song,xs)
            report(mode,7,min_ms=1100)
            out[mode+'DelayMs']=twice(song,mode)
            assert len(attempts(song))==1
            clear(xs)
        ok('Transient grant and metadata failures can both recover, with only one media transfer each')
        fault(4,'truncate')
        band(4,xs)
        first=report('beforeCut',7)
        c.wait('CV_TEST resume id=900004 start=',timeout=16)
        next_heads=report('afterCut',7,min_ms=4100)
        assert not set(first.values())&set(next_heads.values()) and len(attempts(4))==2
        out['rangeStart']=int(re.search(r'CV_TEST resume id=900004 start=(\d+)',c.read())[1])
        assert out['rangeStart']>0
        clear(xs)
        ok('An interrupted response resumes using one verified range request and rejoins the live master')
        fault(8,'splice')
        band(8,xs)
        first=report('seamlessStart',7)
        begin=wave.stat().st_size
        c.wait('CV_TEST resume id=900008 start=114688',timeout=13)
        # Wait beyond the last sample available before the injected cut.
        time.sleep(5.8)
        later=report('seamlessEnd',7,min_ms=9800)
        out['continuousOutput']=measure(wave,(begin,wave.stat().st_size))
        assert first==later and len(attempts(8))==2 and out['continuousOutput']['minSectionRms']>1
        clear(xs)
        ok('A known-length transfer resumes on the exact missing byte with no new voice or underrun')
        song,mode=26,'highgrant'
        fault(song,mode)
        band(song,xs,mixed=True)
        mix(7,4,1,3)
        low=heads(c)
        mixed=report(mode,7,2,min_ms=1200)
        assert len(low)==4 and all(mixed[k]==v['cursor'] for k,v in low.items())
        assert [x[0] for x in attempts(song,'grant')].count(503)==1 and len(attempts(song,'grant'))==3
        assert len(attempts(song))==2
        clear(xs)
        ok('Failed collector grant is evicted while four standard AAC speakers play continuously')
        fault(27,'media')
        band(27,xs,mixed=True)
        report('sameFile',7,min_ms=1200)
        twice(27)
        clear(xs)
        ok('Two editions resolved to one file share a single retry and decoder')
        s.console('tp VinylTest .5 -60 .5 0 36')
        band(11,xs)
        out['jade']=c.check('jade',r'jade box=0 .*503.*秒后自动重试',timeout=6)
        time.sleep(1.2)
        c.check('jade',r'jade box=0 .*503.*秒后自动重试',timeout=2)
        c.shot('retry-jade',.1)
        s.do('array 0:-60:2')
        mix(0,0,0)
        old=http(c)
        time.sleep(2.4)
        assert len(attempts(11))==2 and http(c)==old
        clear(xs)
        ok('Jade shows the error and countdown, ejecting only the master cancels all further retries')
        fault(12,'media')
        band(12,xs,period=2600,loop=True)
        mix(7,0,0,7)
        fault(12,'media')
        mix(7,7)
        time.sleep(3)
        mix(7,7)
        retries=out['acrossLoop']=attempts(12)
        assert [s for s,t in retries]==[503,503,200],retries
        assert retries[1][1]-retries[0][1]>=1000 and retries[2][1]-retries[1][1]>=2000
        c.do('use 0')
        mix(0,0,0)
        clear(xs)
        ok('A master loop during backoff does not trigger an early request or block the next attempt')
        fault(23,'timeout')
        band(23,xs)
        c.check('jade','连接超时.*秒后自动重试',timeout=15)
        report('headerTimeout',7,min_ms=10000)
        data=out['timeoutAttempts']=attempts(23)
        assert len(data)==2 and data[1][1]-data[0][1]>=9900,data
        clear(xs)
        ok('An actual HTTP read timeout recovers the whole group on its current timeline')
        s.do('bank 3:5:c')
        mix(1,1)
        clear([0])
        fault(5,'media')
        s.do('bank 3:5:c')
        mix(1,0,0,1)
        c.do('records 0')
        time.sleep(1.4)
        assert len(attempts(5))==2
        c.do('records 1')
        report('unmuted',1,min_ms=1200)
        assert len(attempts(5))==3
        clear([0])
        ok('New insertion gets a fresh play, muting holds pending recovery and unmuting resumes at the current time')
        fault(5,'media')
        band(5,xs)
        mix(7,0,0,7)
        s.console('tp VinylTest 90.5 -60 .5')
        mix(0,0,0)
        old=http(c)
        time.sleep(1.4)
        assert old==http(c)
        s.console('tp VinylTest .5 -60 .5 0 36')
        report('returnToRange',7,min_ms=1200)
        assert len(attempts(5))==5
        clear(xs)
        ok('Leaving the radius stops scheduled work, re-entering joins at the current time')
        for song in (9,30):
            band(song,xs)
            mix(7,0,0,7)
            old=http(c)
            time.sleep(1.45)
            assert old==http(c) and not attempts(song)
            clear(xs)
        ok('No media GET or repeated requests for a preview-only grant or exhausted incompatible profiles')
        fault(6,'media')
        band(6,xs)
        mix(7,0,0,7)
        s.console('stopsound VinylTest record cloudvinyl:stream')
        mix(0,0,0)
        time.sleep(1.5)
        assert len(attempts(6))==1
        clear(xs)
        ok('Explicit vanilla stop prevents a scheduled retry from reviving the group')
        fault(7,'media')
        band(7,xs)
        mix(7,0,0,7)
        c.do('leave')
        c.check('screen','TitleScreen')
        time.sleep(1.4)
        assert len(attempts(7))==1 and 'CV_TEST HTTP' not in s.read()
        ok('Disconnect cancels pending work and dedicated server never opens audio')
        out['requests']=http(c)
    out['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(out,ensure_ascii=False,indent=2)+'\n')
    wave.unlink()

if __name__=='__main__':run(options())
