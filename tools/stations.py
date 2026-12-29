"""Two clients, physical stations and real server permissions. No external media."""
from pathlib import Path
import json,re,shutil,time
from qa import JAR, SERVER_JAR, WORK, Instance, fresh, digest
from multiplayer import extra_operators, options
from renditions import http

def run(o):
    name=o.prefix+'stations'
    d=fresh(name)
    shutil.copyfile(o.eula_file,d/'eula.txt')
    assert 'eula=true' in (d/'eula.txt').read_text().splitlines()
    (d/'ops.json').write_text(json.dumps(extra_operators(o.owner))+'\n')
    record=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),instance=name,checks=[],readings={},jade={})
    def ok(msg):print('PASS',msg,flush=True);record['checks'].append(msg)
    base=['--fixture','--stage','duo']
    def client(tag,who):
        fresh(name+tag)
        return Instance(name+tag,'client',*base,'--user',who,'--jade','--menu','20.0.5','--connect','--height','960',port=o.port)
    def pose(x):
        s.console(f'tp VinylTest {x+.5} -60 .1 0 25')
    def jade(x,text,key):
        row=a.check('jade',rf'^jade (?:station|box)={x} .*text=.*'+text,timeout=6)
        record['jade'][key]=row.split(' hit=')[0]
        a.shot('station-'+key,.25)
    def tray(x,phase,n):
        return s.check('tray '+str(x),rf'tray {x} {phase} count={n}',timeout=36)
    def stamp(n):
        return s.check('stamps VinylTest',rf'discs={n}\b')
    def select(n):
        a.do('slot '+str(n),'wait .22')
    def rules(binder,tuner):
        f=d/'config/cloudvinyl/server.json'
        settings=json.loads(f.read_text())
        settings.update(allowStandardBinder=binder,allowStandardTuner=tuner)
        f.write_text(json.dumps(settings)+'\n')
        s.console('cloudvinyl reload')
        for c in (a,b):
            c.check('config',f'"allowStandardBinder":{str(binder).lower()},"allowStandardTuner":{str(tuner).lower()}')
    def sync():
        text=s.check('boxes 0 2','deck=2 disc=900001 playing=true')
        pos=list(map(int,re.findall('ticks=(\\d+)',text)))
        assert len(pos)==2 and pos[0]==pos[1],text
        return pos[0]
    with Instance(name,'server',*base,port=o.port).ready() as s,client('a','VinylTest') as a,client('b','GuestTest') as b:
        a.ready(True);b.ready(True)
        for c in (b,a): c.do('focus','clear','mouse 8 8')
        for cmd in ['time set noon','weather clear','gamerule advance_time false','gamerule send_command_feedback false',
            'tp GuestTest -1.5 -60 .5 -44 20','tp VinylTest 1.5 -60 .1 0 25']:s.console(cmd)
        s.do('display silent')
        s.console('setblock 1 -60 2 cloudvinyl:binder[facing=north]')
        s.do('stock VinylTest 0 1 c 11000','stock VinylTest 1 1 c 11000','stock VinylTest 2 2 s')
        select(0)
        jade(1,'右键绑定.*仅限典藏版唱片','binder-empty')
        select(2)
        for action in ('use','sneakuse'):
            a.do(action)
            a.check('notice','铭刻台仅允许典藏版唱片')
            tray(1,'EMPTY',0)
            assert 'slot=2 id=900002 edition=false' in stamp(3)
        select(0)
        a.do('sneakuse')
        first=tray(1,'WORKING',1)
        assert 'loop=true user=VinylTest' in first,first
        record['readings']['binding']=first
        jade(1,'绑定并开启循环','binder-working')
        a.shot('station-binder-moving',.21)
        s.console('tp GuestTest -.5 -60 .2 -44 20')
        b.do('use')
        b.check('notice','VinylTest')
        tray(1,'WORKING',1)
        assert 'slot=1 id=900001' in stamp(2)
        ok('Sneak-use locks one disc for 15–30 seconds and a second non-OP cannot collect it')
        a.do('menu','tap jadeSettings','wait .7','mouse 10 10')
        controls=a.check('jadeopts','channel_station@')
        assert 'binder@' in controls and 'jukebox@' in controls and 'engraver@' in controls
        a.shot('station-options')
        a.do('clear')
        tray(1,'READY',1)
        jade(1,'已完成','binder-ready')
        a.do('use','use')
        assert 'slot=0 id=900001 edition=true owner=VinylTest loop=true' in stamp(3)
        s.console('setblock 1 -60 2 cloudvinyl:channel_station[facing=north]')
        jade(1,'潜行右键逐张.*仅限典藏版唱片','tuner-empty')
        a.do('use')
        tray(1,'EMPTY',0)
        a.do('sneakuse')
        tray(1,'LOADED',1)
        select(2)
        a.do('sneakuse')
        a.check('notice','调谐台仅允许典藏版唱片')
        tray(1,'LOADED',1)
        assert 'slot=2 id=900002 edition=false' in stamp(2)
        rules(False,True)
        a.check('jade','支持标准版和典藏版唱片')
        a.do('sneakuse')
        a.check('notice','同一首歌')
        tray(1,'LOADED',1)
        select(5)
        a.do('use')
        a.check('notice','至少需要')
        a.do('sneakuse')
        tray(1,'EMPTY',0)
        assert 'owner=VinylTest loop=true' in stamp(3)
        ok('Empty-hand cancellation returns the exact input and a different song is refused')
        a.do('wait .6')
        for i in [0,1]:
            select(i)
            a.do('sneakuse')
        tray(1,'LOADED',2)
        jade(1,'已装入 2 张','tuner-loaded')
        select(5)
        a.do('use')
        row=tray(1,'WORKING',2)
        record['readings']['grouping']=row
        for line in (first,row):
            ticks=int(re.search(r'total=(\d+)',line)[1]);assert 300<=ticks<=600 and ticks%20==0
        jade(1,'编组中','tuner-working')
        a.shot('station-tuner-moving',.25)
        b.do('use')
        b.check('notice','VinylTest')
        s.console('save-all')
        assert 'slot=2 id=900002' in stamp(1)
        tray(1,'READY',2)
        jade(1,'已完成','tuner-ready')
        a.do('use','use')
        row=stamp(3)
        codes=re.findall('code=([A-F0-9]{8})',row)
        assert len(codes)==2 and len(set(codes))==1 and 'owner=VinylTest loop=true' in row
        assert 'slot=0 id=900001 edition=true owner=VinylTest loop=true code='+codes[0]+' role=MASTER' in row,row
        assert 'slot=1 id=900001 edition=true owner= loop=false code='+codes[0]+' role=FOLLOWER' in row,row
        record['readings']['output']=row
        a.do('inventory','wait .45','hoverdisc true MASTER')
        a.shot('station-master-item',.6)
        a.do('hoverdisc true FOLLOWER')
        a.shot('station-follower-item',.6)
        a.do('close','mouse 6 6')
        ok('Two same-song records return together, with independent binding, loop, and a shared channel')
        s.console('setblock 0 -61 2 hopper')
        pose(0)
        select(0)
        a.do('use 0')
        s.check('boxes 0','deck=0 disc=900001 playing=true')
        a.check('mix','tracked=1 ready=1 channels=1',timeout=12)
        jade(0,'已绑定.*循环播放.*同步频道.*主控','locked')
        row=a.check('cabinet 0',r'mark_')
        for kind in ('lock','loop','master'):assert 'cloudvinyl:block/mark_'+kind in row
        b.do('use 0')
        b.check('notice','只有绑定者')
        s.do('blastbox 0')
        s.console('gamemode creative GuestTest')
        b.do('attack 0')
        s.check('boxes 0','disc=900001 playing=true')
        ok('Non-owner, creative break, explosion and a hopper fail to remove the locked record')
        select(1)
        a.do('use 2')
        t=sync()
        assert t>12,t
        a.check('mix','tracked=2 ready=2 channels=2 feeds=1 windows=1 pool=1',timeout=8)
        b.check('mix','tracked=2 ready=2 channels=2 feeds=1 windows=1 pool=1',timeout=8)
        pose(2)
        jade(2,'同步频道.*跟随','linked')
        firstRequests=[http(c) for c in (a,b)]
        assert all(row=={'/api/v3/song/detail':1,'/api/song/enhance/player/url':1,'/signal/900001':1}
                   for row in firstRequests),firstRequests
        record['readings']['joinedTicks']=t
        row=a.check('cabinet 2',r'mark_link')
        assert 'mark_lock' not in row and 'mark_loop' not in row
        pose(0)
        switches=[]
        until=time.monotonic()+26
        while len(switches)<2 and time.monotonic()<until:
            time.sleep(.48)
            now=sync()
            if now<t:switches.append([t,now])
            t=now
        assert len(switches)==2
        for c in (a,b):c.check('mix','tracked=2 ready=2 channels=2 feeds=1 windows=1 pool=1',timeout=7)
        assert firstRequests==[http(c) for c in (a,b)],(firstRequests,[http(c) for c in (a,b)])
        record['readings']['loops']=switches
        record['requests']=firstRequests
        ok('Late join aligns, two repeat boundaries match, each client reuses one grant and one synthetic stream')
        s.console('op GuestTest')
        b.do('use 0')
        s.check('boxes 0 2',r'deck=0 disc=empty')
        s.check('stamps GuestTest','owner=VinylTest loop=true')
        stopped=s.check('boxes 2','disc=900001 playing=false ticks=0',timeout=1)
        assert 'role=FOLLOWER' in stopped
        record['readings']['withdrawal']=stopped
        for c in (a,b): c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0',timeout=3)
        pose(2)
        jade(2,'跟随.*等待主控播放','waiting')
        assert firstRequests==[http(c) for c in (a,b)]
        ok('OP withdrawal stops both clients immediately and leaves the follower inserted and waiting')
        pose(1)
        s.console('setblock 1 -60 2 cloudvinyl:binder[facing=north]')
        select(2)
        a.do('use')
        a.check('notice','铭刻台仅允许典藏版唱片')
        tray(1,'EMPTY',0)
        rules(True,False)
        a.check('jade','支持标准版和典藏版唱片')
        a.do('use')
        plain=tray(1,'WORKING',1)
        assert 'loop=false' in plain
        rules(False,False)
        tray(1,'READY',1)
        a.do('use')
        assert 'slot=0 id=900002 edition=false owner=VinylTest loop=false' in stamp(1)
        pose(0); select(0); a.do('use 0')
        s.check('boxes 0','disc=900002 playing=true')
        jade(0,'已绑定','standard')
        a.do('use 0')
        s.check('boxes 0','disc=empty')
        stamp(1)
        s.console('setblock 0 -60 2 air')
        s.check('boxes 0','missing')
        ok('Regular use binds a standard disc with loop off, owner retrieves it and the cabinet can be broken')
        assert 'CV_TEST HTTP' not in s.read()
    record['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(record,ensure_ascii=False,indent=2)+'\n')
if __name__=='__main__':run(options())
