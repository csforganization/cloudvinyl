"""Real vanilla jukebox bank. All data and audio come from this client's loopback fixture."""
from collections import Counter
from pathlib import Path
import json,os,re,shutil,time
from multiplayer import options,profile
from qa import SERVER_JAR, JAR,WORK,Instance,digest,fresh

def run(opt):
    name=opt.prefix+'bank'
    d=fresh(name)
    if opt.eula_file:
        assert 'eula=true' in Path(opt.eula_file).read_text().splitlines()
        shutil.copyfile(opt.eula_file,d/'eula.txt')
    else:assert os.getenv('CV_ACCEPT_EULA')=='true'
    ops=[profile('VinylTest',2)]
    if opt.owner:ops.append(profile(opt.owner,4))
    (d/'ops.json').write_text(json.dumps(ops,indent=2)+'\n')
    optclient=name+'client'
    fresh(optclient)
    common=['--fixture','--stage','duo']
    checks=[]
    samples={}
    def passed(msg):
        print('PASS',msg,flush=True)
        checks.append(msg)
    with Instance(name,'server',*common,port=opt.port).ready() as s, \
            Instance(optclient,'client',*common,'--connect',port=opt.port) as c:
        c.ready(True)
        assert all(op in json.loads((d/'ops.json').read_text()) for op in ops)
        def near():s.console('tp VinylTest 0.5 -60 -1.5 0 0')
        def bank(slots):s.do('bank '+' '.join(f'{i}:{k}' for i,k in slots.items()))
        def tally():
            lines=c.read()
            return Counter(re.findall(r'CV_TEST HTTP (\S+) \d+ id=',lines))
        def snapshot(label,tracked,channels,feeds,windows=None,failed=0):
            expected=f'mix tracked={tracked} ready={channels} channels={channels} feeds={feeds} windows='+(
                r'\d+' if windows is None else str(windows))+r' pool=\d+ failed='+str(failed)
            state=c.check('mix',expected,timeout=15).strip().split('mix tracked=')[-1]
            calls=tally()
            native=re.search(r'device=Sounds: \d+/\d+ \+ (\d+)/(\d+)',state)
            assert native and int(native[1])>=channels
            samples[label]={'state':'tracked='+state,'requests':dict(calls)}
            return calls
        def signals(calls):
            return {path.split('/')[-1]:n for path,n in calls.items() if path.startswith('/signal/')}
        def audio():
            c.do('audio')
            time.sleep(.2)
            return c.read().split('CV_TEST DO audio')[-1]
        def gains(text):
            return [float(x) for x in re.findall('song=900001 gain=([.0-9]+)',text)]
        def shielded(counts):
            assert counts['/api/song/enhance/player/url']==sum(signals(counts).values()),counts
        near()
        c.do('focus','clear','mouse 10 10')
        # Send real public-library UI queries to the isolated fixture, using production caches.
        c.do('localcatalog','command cloudvinyl')
        c.check('songs','selection=900001 access=FULL')
        for i in range(2):
            c.do('tap tab.PLAYLISTS')
            c.check('songs','playlists=1')
            c.do('tap tab.HOT')
            c.check('songs','selection=900001')
            for query in ('Test','900001','https://music.163.com/#/song?id=900001'):
                c.do('field 0 '+query,'tap search')
                c.check('songs','selection=900001 access=FULL')
        c.do('close')
        calls=snapshot('catalog',0,0,0,0)
        assert calls==Counter({'/api/v6/playlist/detail':1,'/api/personalized/playlist':1,
                               '/api/search/get/web':1,'/api/v3/song/detail':1}),calls
        passed('repeat charts, recommendations, keyword, ID and share links: four distinct metadata requests, no grant')
        bank({0:1,1:1,2:1,3:1})
        first=snapshot('fourDuplicates',4,4,1,1)
        assert signals(first)=={'900001':1} and first['/api/v3/song/detail']==1
        shielded(first)
        line=audio()
        assert line.count('openal playing=true distance=64.0')==4,line
        assert len(set(re.findall(r'location=(\[[^\]]+\])',line)))==4,line
        g=gains(line)
        assert g==[4.]*4 and line.count('rolloff=1.0 gain=1.0')==4,(line,g)
        samples['fourDuplicates']['gains']=g
        passed('four simultaneous ordinary and collector copies: one grant, one response, one decoder, four positions, vanilla per-source volume')
        time.sleep(8.4)
        bank({4:1,5:2,6:3})
        more=snapshot('mixed',7,7,3)
        assert signals(more)=={'900001':1,'900002':1,'900003':1},more
        shielded(more)
        line=audio()
        ages=list(map(int,re.findall(r'elapsed=(\d+) .*?song=900001',line)))
        assert len(ages)==5 and max(ages)-min(ages)>6000,(line,ages)
        assert line.count('openal playing=true distance=64.0')==7,line
        samples['mixed']['sameSongPlayheadsMs']=ages
        passed('one delayed copy plus two different songs: independent positions and times with three total media requests')
        c.do('directional true')
        assert snapshot('hrtf',7,7,3)==more
        line=audio()
        assert line.count('directional=true hrtf=true hrtfStatus=1')==7,line
        c.do('command cloudvinyl')
        c.check('songs','selection=900001')
        c.do('tap preview')
        c.check('screen','playing=true buffer=false')
        before=tally()
        assert signals(before)=={'900001':2,'900002':1,'900003':1},before
        assert 'preview channels=2' in audio()
        for at in (.66,.15,.72,.20):
            c.do('scrub bar.progress '+str(at))
            c.check('screen','playing=true buffer=false')
        c.do('tap preview')
        c.check('preview','已暂停')
        c.do('reloadsound','wait 0.6')
        c.check('preview','已暂停')
        assert snapshot('pausedWorld',7,7,3)==before
        reservation=c.do('reserve true')
        assert '8/8' in reservation,reservation
        c.do('tap preview')
        c.do('mix')
        c.check('screen','playing=true buffer=false')
        # Seven world sources compete with preview and one non-mod channel.
        time.sleep(.8)
        assert snapshot('plusPreview',7,6,3)==before
        samples['plusPreview']['heldByProbe']='reserved=true' in reservation
        assert 'cloudvinyl:stream' in samples['plusPreview']['state']
        c.do('reserve false')
        c.do('close')
        passed('seven channels follow HRTF; stereo preview, four seeks, pause, reload and resume add no repeats; one external stream plus preview leaves six world positions')
        c.do('records 0')
        snapshot('muted',7,0,0,0)
        c.do('wait 0.5','records 1')
        assert snapshot('unmuted',7,7,3)==before
        s.console('tp VinylTest 110.5 -60 0.5')
        snapshot('outside',0,0,0,0)
        near()
        assert snapshot('reentered',7,7,3)==before
        passed('short mute and crossing the 64-block radius stop output and resume the same serial without a reconnect')
        bank({0:0,1:0})
        assert snapshot('ejected',5,5,3)==before
        line=audio()
        assert len(gains(line))==3 and line.count('openal playing=true distance=64.0')==5,line
        bank({2:0,3:0,4:0})
        assert snapshot('lastCopyRemoved',2,2,2,2)==before
        assert 'pool=2 ' in samples['lastCopyRemoved']['state']
        passed('removing one copy never stops its siblings; removing the last frees just its own stream')
        bank({i:1 for i in range(7,19)})
        dense=snapshot('dense',14,7,3)
        assert signals(dense)=={'900001':3,'900002':1,'900003':1}
        assert 'counts={900001=5, 900002=1, 900003=1}' in samples['dense']['state']
        s.console('tp VinylTest -3 -60 9')
        c.do('wait 1.2')
        assert snapshot('denseMoved',14,7,3)==dense
        passed('14 boxes sharing three tracks: nearest seven channels retain each distinct track while moving; a new play gets a fresh grant')
        bank({i:0 for i in range(5,19)})
        snapshot('empty',0,0,0,0)
        assert 'pool=0 ' in samples['empty']['state']
        near()
        bank({**{i:i+1 for i in range(8)},**{i:1 for i in range(8,40)}})
        full=snapshot('forty',32,7,7,7)
        assert sum(signals(full).values())-sum(signals(dense).values())==7
        assert '900008' not in signals(full)
        s.console('tp VinylTest 23.5 -60 -1.5')
        c.do('wait 1.4')
        moved=snapshot('fortyMoved',32,7,7,7)
        assert signals(moved).get('900008')==1 and sum(signals(moved).values())==sum(signals(full).values())+1
        s.console('tp VinylTest -17.5 -60 -1.5')
        c.do('wait 1.4')
        back=snapshot('fortyBack',32,7,7,7)
        assert signals(back)==signals(moved)
        assert '900008=1' in samples['fortyMoved']['state'] and '900008=1' not in samples['fortyBack']['state']
        passed('40 boxes, eight unique songs: only 32 tracked, seven fetched, one new request on handoff, zero on return')
        bank({i:0 for i in range(40)})
        snapshot('emptyAfterForty',0,0,0,0)
        # The second row has never owned a channel. Ejecting every active
        # copy in a single tick must not close the shared response.
        near()
        bank({i:1 for i in (*range(7),*range(8,15))})
        front=snapshot('frontRow',14,7,1,1)
        assert sum(signals(front).values())==sum(signals(back).values())+1
        line=audio()
        assert line.count(' z=2} elapsed=')==7,line
        stat=s.do('audience').split('audience snapshot=')[-1].strip()
        assert ' count=14' in stat,stat
        c.do('wait 1.2')
        assert s.do('audience').split('audience snapshot=')[-1].strip()==stat
        bank({i:0 for i in range(7)})
        assert snapshot('backRow',7,7,1,1)==front
        line=audio()
        assert line.count(' z=5} elapsed=')==7,line
        starts=list(map(int,re.findall(r'elapsed=(\d+) .*?song=900001',line)))
        assert len(starts)==7 and min(starts)>1000,starts
        samples['backRow']['playheadsMs']=starts
        samples['frontRow']['stableListener']=True
        passed('14 identical discs: stationary listener selection reused, all seven audible positions replaced without reconnect or restart')
        c.do('gap')
        assert snapshot('afterClock',7,7,1,1)==front
        passed('simulated 16s clock gap silences seven channels; a real subsequent timing-only packet resumes all seven with no additional media request')
        bank({i:0 for i in range(8,15)})
        snapshot('emptyAfterRows',0,0,0,0)
        assert 'pool=0 ' in samples['emptyAfterRows']['state']
        bank({**{i:11 for i in range(20)},20:2})
        error=snapshot('failedGroup',21,1,1,1,20)
        assert signals(error)['900011']==1
        time.sleep(5.45)
        retry=snapshot('failedAfterHeartbeat',21,1,1,1,20)
        attempts=list(map(int,re.findall(r'CV_TEST HTTP /signal/900011 503 id=900011 at=(\d+)',c.read())))
        assert len(attempts)==3 and attempts[1]-attempts[0]>=1000 and attempts[2]-attempts[1]>=2000,attempts
        assert retry-error==Counter({'/signal/900011':2,'/api/song/enhance/player/url':2}),retry-error
        samples['failedAfterHeartbeat']['attemptsMs']=attempts
        passed('20 copies share one 503 per attempt, back off across a heartbeat and leave the unrelated song playing')
        bank({i:0 for i in range(21)})
        last=snapshot('stopped',0,0,0,0)
        assert 'pool=0 ' in samples['stopped']['state']
        shielded(last)
        assert 'CV_TEST HTTP' not in s.read()
        c.do('leave')
        s.wait('VinylTest left the game',timeout=15)
        snapshot('disconnected',0,0,0,0)
        passed('all listener and audio state released on final eject and disconnect; no server media requests')
    result=dict(instance=name,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),checks=checks,samples=samples,
                fixture='loopback HTTP, generated pink noise',result='pass')
    (WORK/(name+'.json')).write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')
    print('PASS',name,len(checks))

if __name__=='__main__':run(options())
