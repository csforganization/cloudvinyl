"""Real controlled-channel operation across dimensions, chunk unloads and process restarts."""
import json, re, shutil, time, uuid
from pathlib import Path
from artifacts import PROBE
from multiplayer import options, profile
from qa import JAR, SERVER_JAR, WORK, Instance, digest, fresh
from renditions import http

def run(o):
    name=o.prefix+'remote'
    world=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,world/'eula.txt')
    (world/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    args=['--fixture','--stage','duo']
    result=dict(instance=name,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
        checks=[],observations={},requests={})
    def server():
        return Instance(name,'server',*args,port=o.port).ready()
    def client(tag):
        fresh(name+tag)
        a=Instance(name+tag,'client',*args,'--connect','--jade',port=o.port).ready(True)
        a.do('focus','clear')
        return a
    def check(msg):
        result['checks'].append(msg)
        print('PASS',msg,flush=True)
    remote='execute in minecraft:the_nether run '
    pos='448 128 448'
    def load(enabled,tag):
        cmd='add' if enabled else 'remove'
        marker='CV_MASTER_'+tag.upper()
        s.console(remote+'forceload '+cmd+' 448 448')
        for _ in range(60):
            s.console(remote+'execute '+('if' if enabled else 'unless')+' loaded '+pos+' run say '+marker)
            if marker in s.read():return
            time.sleep(.2)
        raise AssertionError('Master chunk state '+tag)
    def observe(label,running):
        on='true' if running else 'false'
        text=s.check('boxes 0 2 4',r'deck=2 disc=900001 playing='+on,timeout=5)
        ticks=[int(t) for t in re.findall(r'ticks=(\d+)',text)]
        assert len(ticks)==3 and ticks[0]==ticks[1] and ticks[2]==0 and text.count('role=FOLLOWER')==3,text
        assert text.count('playing=true')==(2 if running else 0),text
        result['observations'][label]=text
        expected='tracked=2 ready=2 channels=2 feeds=1 windows=1 pool=1' if running else 'tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0'
        a.check('mix',expected+' failed=0',timeout=12)
        return ticks[0]
    def clock(label):
        # Read the distant block using a stock command bracketed by local measurements.
        for _ in range(4):
            first=observe(label+'A',True)
            start=len(s.read())
            s.console(remote+'data get block '+pos+' ticks_since_song_started')
            after=observe(label+'B',True)
            middle=re.search(r'448, 128, 448 has the following block data: (\d+)L',s.read()[start:])
            assert middle,s.read()[-900:]
            if first<=int(middle[1])<=after:
                result['observations'][label]=[first,int(middle[1]),after]
                return
        raise AssertionError('Master not between listener samples')
    with server() as s, client('a') as a:
        s.console('tp VinylTest .5 -60 .5 0 25')
        s.do('array 0:-60:2:1:c:91:28000:follow 2:-60:2:1:c:91:28000:follow 4:-60:2:1:c:92:28000:follow')
        observe('waiting',False)
        assert not http(a)
        load(True,'begin')
        s.console(remote+'setblock '+pos+' jukebox')
        channel=uuid.UUID(int=(18<<64)+91)
        owner=profile('VinylTest',2)['uuid']
        disc='cloudvinyl:record[cloudvinyl:disc={song:{id:900001L,title:"Remote",artist:"CloudVinyl",duration_ms:28000},collector:1b,'+\
            'stamp:{channel:"'+str(channel)+'",role:"master",owner:"'+owner+'",name:"VinylTest",loop:1b}}]'
        s.console(remote+'item replace block '+pos+' container.0 with '+disc)
        clock('joined')
        check('Two overworld followers start from one Nether master. A second same-song channel remains silent')
        result['requests']['joined']=http(a)
        assert http(a).get('/signal/900001')==1
        load(False,'gone')
        observe('unloaded',False)
        check('Unloading only the master chunk stops both nearby sources; all three inserted items remain')
        assert http(a)==result['requests']['joined']
        load(True,'return')
        clock('reloaded')
        result['requests']['reloaded']=http(a)
        assert http(a).get('/signal/900001')<=2
        check('Reloaded master resumes both followers without a manual ejection')
        s.console('save-all flush')
        assert 'CV_TEST HTTP' not in s.read()
    s.log.replace(WORK/(name+'-first.log'))
    with server() as s, client('b') as a:
        clock('restart')
        result['requests']['restart']=http(a)
        assert http(a).get('/signal/900001')==1
        check('A real restart keeps the looping master in the Nether and the same two followers in the overworld')
        load(False,'stop')
        observe('stopped',False)
        assert http(a)==result['requests']['restart'] and 'CV_TEST HTTP' not in s.read()
    result['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')

if __name__=='__main__':run(options())
