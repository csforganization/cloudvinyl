"""Actual 26.2 integrated server, pause menu, native channels and offline mixer output."""
from pathlib import Path
from qa import SERVER_JAR, JAR, WORK, Instance, digest, fresh
from multiplayer import extra_operators, options
from mix_levels import measure
from collections import Counter
import json, shutil, re, time

def make_world(name,o):
    folder=fresh(name)
    seed=fresh(name+'seed')
    shutil.copyfile(o.eula_file,seed/'eula.txt')
    assert 'eula=true' in (seed/'eula.txt').read_text().splitlines()
    (seed/'ops.json').write_text(json.dumps(extra_operators(o.owner))+'\n')
    # Generate a clean disposable world. The stand-alone process exits before the client starts.
    with Instance(name+'seed','server',port=o.port) as gen:
        gen.ready()
    shutil.copytree(seed/'world',folder/'saves/pause')
    return folder

def snapshot(c,expected,voices):
    text=c.check('clocks','paused='+str(expected).lower()+' integrated=true frozen='+str(expected).lower()+
        ' tracked='+str(voices)+' voices=',timeout=12)
    rows={}
    for m in re.finditer(r'clock id=(\d+) pos=(\d+) epoch=(\d+) bytes=(\d+) pipe=(\d+) start=(\d+) state=(\w+) sample=(\d+)',text):
        sid,pos,epoch,count,pipe,start,state,offset=m.groups()
        rows[sid]=dict(pos=int(pos),epoch=int(epoch),bytes=int(count),pipe=pipe,start=int(start),state=state,sample=int(offset))
    assert len(rows)==voices,text
    return rows

def run(o):
    name=o.prefix+'pause'
    folder=make_world(name,o)
    wave=folder/'mix.wav'
    checks=[]
    result=dict(instance=name,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),checks=checks)
    def ok(text): checks.append(text); print('PASS',text,flush=True)
    def sample(duration=2.4):
        a=wave.stat().st_size
        time.sleep(duration)
        return measure(wave,(a,wave.stat().st_size))
    with Instance(name,'client','--fixture','--stage','duo','--capture-noise','--singleplayer') as c:
        c.ready(True)
        c.do('focus','clear','single stand','wait 1')
        def clocks(expected, voices=1): return snapshot(c,expected,voices)
        def active(n):
            c.check('screen','active='+str(n)+(' mixed=[1-9]' if n else ' mixed=0'),timeout=12)
        def trigger():
            c.do('pausegame')
            c.check('screen','PauseScreen')
            time.sleep(.25)
        c.do('single slow')
        c.wait(r'CV_TEST HTTP /signal/900022 200')
        trigger()
        first=clocks(True)
        result['bufferingPause']=dict(begin=first,wave=sample(3.2),end=clocks(True))
        c.do('clear')
        active(1)
        result['bufferingPause']['resume']=clocks(False)
        result['bufferingPause']['after']=sample()
        row=result['bufferingPause']
        if not o.basic:
            assert row['wave']['peak']<=1 and row['after']['minSectionRms']>1,row
            assert row['end']['900022']['state']=='none' and row['resume']['900022']['pos']<1500,row
            ok('audio ready during a genuine pause stays off, starts at the frozen offset without a second request')
        c.do('single break')
        active(0)
        c.do('single play','single play 2')
        active(2)
        result['playing']=sample()
        initial=clocks(False,2)
        if not o.basic:c.check('refillcount','refillThreads=1')
        trigger()
        frozen=clocks(True,2)
        c.shot('singleplayer-paused')
        quiet=sample()
        middle=clocks(True,2)
        # Wait beyond the 15-second world heartbeat timeout and the decoder lookahead.
        time.sleep(13.1)
        end=clocks(True,2)
        if not o.basic:c.check('refillcount','refillThreads=0')
        c.do('clear')
        active(2)
        resumed=clocks(False,2)
        after=sample()
        time.sleep(3.2)
        checked=clocks(False,2)
        if not o.basic:c.check('refillcount','refillThreads=1')
        result['playingPause']=dict(before=initial,begin=frozen,wave=quiet,middle=middle,end=end,resume=resumed,after=after,checked=checked)
        if not o.basic:
            result['refillThreads']=[1,0,1]
            assert quiet['peak']<=1 and result['playing']['minSectionRms']>1 and after['minSectionRms']>1
            for sid,first in frozen.items():
                assert first['state']=='paused' and resumed[sid]['state']=='playing'
                for field in ('pos','bytes','pipe','sample','state'):
                    assert first[field]==middle[sid][field]==end[sid][field],(field,result['playingPause'])
                assert first['pipe']==resumed[sid]['pipe']==checked[sid]['pipe']
                assert 0<=resumed[sid]['pos']-first['pos']<900
                assert abs(checked[sid]['pos']-resumed[sid]['pos']-checked[sid]['epoch']+resumed[sid]['epoch'])<160
            ok('two channels freeze at the exact OpenAL sample for >15s, resume without a new cursor or a clock correction')
        for i in range(3):
            trigger()
            a=clocks(True,2)
            time.sleep(.52)
            b=clocks(True,2)
            c.do('clear')
            active(2)
            d=clocks(False,2)
            if not o.basic:
                for sid in a:
                    assert a[sid]['pos']==b[sid]['pos'] and a[sid]['sample']==b[sid]['sample']
                    assert a[sid]['pipe']==d[sid]['pipe']==initial[sid]['pipe']
        if not o.basic:ok('three consecutive short pause and return cycles keep both existing channels')
        trigger()
        before=clocks(True,2)
        c.do('reloadsound','wait 1.1')
        loaded=clocks(True,2)
        quiet=sample()
        c.do('clear')
        active(2)
        time.sleep(.3)
        continued=clocks(False,2)
        result['devicePause']=dict(begin=before,during=loaded,wave=quiet,after=continued)
        if not o.basic:
            assert quiet['peak']<=1
            for sid in before:
                assert before[sid]['pos']==loaded[sid]['pos']
                assert 0<=continued[sid]['pos']-before[sid]['pos']<1200
                assert continued[sid]['state']=='playing'
            ok('audio engine reload cannot start channels in the pause menu and keeps the saved playback position')
        counts=Counter(re.findall(r'CV_TEST HTTP /signal/(\d+) 200',c.read()))
        result['requests']=dict(counts)
        if not o.basic:
            assert counts=={'900022':1,'900001':1,'900002':1},counts
            assert c.read().count('CV_TEST HTTP /api/song/enhance/player/url 200')==3
            ok('one authorization and one synthetic stream per song across all pauses')
        c.do('single break','single break 2')
        active(0)
        if not o.basic:
            (folder/'fault-900003-media').touch()
            c.do('single array 0:-60:2:3:c:66:90000:master 1:-60:2:3:c:66:90000:follow')
            c.check('mix','tracked=2 ready=0 channels=0 feeds=0 windows=0 pool=0 failed=2')
            trigger()
            c.check('clocks','paused=true integrated=true frozen=true tracked=2 voices=0')
            held=sample(2.5)
            assert held['peak']<=1 and c.read().count('CV_TEST HTTP /signal/900003 ')==1
            c.do('clear')
            active(2)
            restart=c.do('clocks')
            starts=list(map(int,re.findall(r'clock id=900003 pos=(\d+)',restart)))
            assert len(starts)==2 and min(starts)>=1000 and max(starts)<2500,starts
            assert c.read().count('CV_TEST HTTP /signal/900003 ')==2
            result['retryPause']=dict(wave=held,restartPositions=starts,attempts=2)
            ok('paused integrated server freezes the retry deadline, both tuned speakers recover at game time')
            c.do('single array 0:-60:2 1:-60:2')
            c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0 failed=0')
        trigger()
        clocks(True,0)
        c.do('savequit')
        c.check('screen','TitleScreen')
    result['result']='baseline' if o.basic else 'pass'
    (WORK/(name+'.json')).write_text(json.dumps(result,indent=2,ensure_ascii=False)+'\n')
    wave.unlink()
    print('PASS',name)

if __name__=='__main__':run(options())
