"""Check stamp persistence through two real server saves and a simulated-distance unload.
All worlds, user profiles and source data are fixtures local to the test directory.
"""
import json,re,shutil,time
from qa import JAR,SERVER_JAR,WORK,Instance,digest,fresh
from multiplayer import extra_operators, options

def run(o):
    name=o.prefix+'jobrestore'
    d=fresh(name)
    shutil.copyfile(o.eula_file,d/'eula.txt')
    assert 'eula=true' in (d/'eula.txt').read_text().splitlines()
    (d/'ops.json').write_text(json.dumps(extra_operators(o.owner))+'\n')
    policy=d/'config/cloudvinyl/server.json'
    policy.parent.mkdir(parents=True)
    policy.write_text(json.dumps({'allowStandardTuner':True})+'\n')
    report=dict(instance=name,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),checks=[],trays={},decks={})
    def passcheck(message):
        print('PASS',message,flush=True)
        report['checks'].append(message)
    base=('--fixture','--stage','duo')
    def server():
        return Instance(name,'server',*base,port=o.port).ready()
    def client(suffix):
        fresh(name+suffix)
        return Instance(name+suffix,'client',*base,'--connect','--user','VinylTest','--jade',port=o.port)
    def tray(x,phase,count,key):
        row=s.check('tray '+str(x),fr'tray {x} {phase} count={count} .*user=VinylTest',timeout=38)
        report['trays'][key]=row
        return row
    def pose(x=1):
        s.console(f'tp VinylTest {x+.5} -60 0.1 0 26')
        a.do('wait .4')
    def hand(slot):
        a.do('slot '+str(slot),'wait .25')
    def stock(n):
        return s.check('stamps VinylTest',fr'discs={n}\b')
    def decks(key):
        row=s.check('boxes 0 2',r'deck=2 disc=900001 playing=true',timeout=7)
        ticks=list(map(int,re.findall(r'ticks=(\d+)',row)))
        assert len(ticks)==2 and ticks[0]==ticks[1] and 'playing=false' not in row,row
        assert row.count('code='+code)==2 and row.count('loop=true owner=VinylTest')==1,row
        report['decks'][key]=row
        return ticks[0]
    with server() as s,client('a') as a:
        a.ready(True)
        a.do('focus','clear')
        for cmd in ('time set noon','weather clear','gamerule advance_time false','gamerule send_command_feedback false'):
            s.console(cmd)
        pose()
        s.do('display silent')
        s.console('setblock 0 -60 2 cloudvinyl:binder[facing=north]')
        s.console('setblock 1 -60 2 cloudvinyl:channel_station[facing=north]')
        s.do('stock VinylTest 0 1 c 14000','stock VinylTest 1 1 s 14000','stock VinylTest 2 1 c 14000')
        hand(0)
        a.do('sneakuse 0')
        hand(1)
        a.do('sneakuse 1')
        first=tray(0,'WORKING',1,'before')
        assert 'loop=true' in first and int(re.search(r'remaining=(\d+)',first)[1])>100
        tray(1,'LOADED',1,'loaded')
        stock(1)
        s.console('save-all flush')
    s.log.replace(WORK/(name+'-before.log'))
    with server() as s,client('b') as a:
        a.ready(True)
        a.do('focus','clear')
        pose()
        tray(1,'LOADED',1,'restored')
        assert 'loop=true' in tray(0,'READY',1,'finished')
        hand(6)
        a.do('use 0')
        row=stock(2)
        assert 'slot=0 id=900001 edition=true owner=VinylTest loop=true' in row,row
        passcheck('Real restart preserves both a running engraving and an unfinished one-disc group')
        hand(0)
        a.do('sneakuse 1')
        hand(6)
        a.do('use 1')
        tray(1,'WORKING',2,'mixed')
        stock(1)
        # No other players, no chunk tickets and the test server keeps ticking.
        # execute if loaded tests the actual chunk without reloading it.
        s.console('tp VinylTest 512.5 -60 512.5')
        marker='CV_JOB_CHUNK_UNLOADED'
        for i in range(40):
            s.console('execute unless loaded 1 -60 2 run say '+marker)
            if marker in s.read():break
            time.sleep(.6)
        assert marker in s.read(), 'station chunk did not unload'
        pose()
        end=tray(1,'READY',2,'returned')
        code=re.search(r'code=([A-F0-9]{8})',end)[1]
        a.do('use 1','use 1')
        row=stock(3)
        assert row.count('code='+code)==2 and 'edition=true owner=VinylTest loop=true code='+code in row,row
        assert 'edition=false owner= loop=false code='+code in row,row
        assert 'edition=false owner= loop=false code='+code+' role=MASTER' in row,row
        assert 'edition=true owner=VinylTest loop=true code='+code+' role=FOLLOWER' in row,row
        report['mixedInventory']=row
        passcheck('A real chunk unload and return keep both editions, owner and exactly one shared code')
        s.console('setblock 0 -60 2 jukebox')
        for x,label in ((0,'edition=true owner=VinylTest loop=true'),(2,'edition=false owner= loop=false')):
            n=int(re.search('slot=(\\d+) id=900001 '+label+' code='+code,row)[1])
            hand(n)
            a.do('use '+str(x))
            if x==0:
                # This bound disc has a personal loop but was loaded second.
                report['decks']['waiting']=s.check('boxes 0','playing=false ticks=0 .*role=FOLLOWER')
                a.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0')
                a.do('wait .8')
                assert 'CV_TEST HTTP ' not in a.read()
            else: s.check('boxes 2','playing=true .*role=MASTER')
        decks('initial')
        a.check('mix','tracked=2 ready=2 channels=2',timeout=15)
        stock(1)
        s.console('save-all flush')
    s.log.replace(WORK/(name+'-playing.log'))
    # Changing access to the table must not revoke an existing channel.
    policy.write_text(json.dumps({'allowStandardTuner':False})+'\n')
    def late_client():
        # Advance past a full period even on a fast machine. Neither
        # jukebox has a chunk ticket while this test player is absent.
        s.console('tick sprint 600t')
        s.wait('Sprint completed with',timeout=35)
        return client('c')
    with server() as s,late_client() as a:
        a.ready(True)
        a.do('focus','clear')
        pose(0)
        # The *standard* disc was first in the saved tray. Its expired,
        # non-repeating clock must win over the collector's personal loop.
        row=s.check('boxes 0 2','deck=2 disc=900001 playing=false ticks=0 .*role=MASTER')
        assert row.count('playing=false ticks=0')==2 and row.count('code='+code)==2 and 'role=FOLLOWER' in row,row
        report['decks']['expired']=row
        a.check('mix','tracked=0 ready=0 channels=0')
        assert 'CV_TEST HTTP ' not in a.read()
        s.do('blastbox 0')
        assert 'code='+code in s.do('boxes 0')
        hand(7)
        a.do('use 2')
        s.check('boxes 2','disc=empty')
        s.console('tp VinylTest 2.5 -59 2.5')
        row=stock(2)
        slot=int(re.search(r'slot=(\d+) id=900001 edition=false owner= loop=false code='+code+' role=MASTER',row)[1])
        pose()
        hand(slot)
        a.do('use 2')
        before=decks('afterRestart')
        a.check('mix','tracked=2 ready=2 channels=2',timeout=15)
        assert before!=decks('active')
        passcheck('Expired standard master stays stopped after restart. Re-inserting it wakes the bound collector in sync')
        row=s.check('boxes 0 2','deck=2 disc=900001 playing=false ticks=0',timeout=20)
        assert row.count('playing=false ticks=0')==2
        report['decks']['finished']=row
        a.check('mix','tracked=0 ready=0 channels=0',timeout=7)
        hand(7)
        a.do('use 0')
        s.check('boxes 0','disc=empty')
        assert 'owner=VinylTest loop=true code='+code+' role=FOLLOWER' in stock(2)
        passcheck('Follower loop cannot extend the master. Its owner retrieves the original bound disc with loop intact')
        assert 'CV_TEST HTTP' not in s.read()
    report['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
if __name__=='__main__':run(options())
