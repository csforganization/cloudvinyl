"""Build and expand a channel in survival. Two real listeners and synthetic loopback audio."""
import json, re, shutil, time
from pathlib import Path
from artifacts import PROBE
from ceiling import heads, spread
from multiplayer import options, profile
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from renditions import http


def run(o):
    name=o.prefix+'receivers'
    root=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,root/'eula.txt')
    (root/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    args=['--fixture','--stage','duo']
    result=dict(instance=name,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
                checks=[],jobs=[],observations={},listeners={},jade={})
    def client(tag,username):
        fresh(name+tag)
        return Instance(name+tag,'client',*args,'--user',username,'--connect','--directional','--jade',
                        '--height','960',port=o.port)
    def ok(text):
        result['checks'].append(text)
        print('PASS',text,flush=True)
    def use(slot,action='use',target=1):
        a.do('slot '+str(slot),'wait .23',action+' '+str(target))
    def tray(phase,n):
        return s.check('tray 1',rf'tray 1 {phase} count={n}\b',timeout=36 if phase=='READY' else 7)
    def inventory(n):
        return s.check('stamps VinylTest',rf'discs={n}\b')
    def wait_job(n):
        work=tray('WORKING',n)
        ticks=int(re.search(r'total=(\d+)',work)[1])
        assert 300<=ticks<=600 and ticks%20==0
        row=tray('READY',n)
        result['jobs'].append(dict(count=n,durationTicks=ticks,ready=row))
    def tune_state():
        return json.loads(a.do('tuner').split('tuner=',1)[1].splitlines()[0])
    def click(key,right=False):
        a.check('buttons',r'\b'+re.escape(key)+r'\b')
        a.do(('righttap ' if right else 'tap ')+key)
    def silent(c):
        return c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0 failed=0',timeout=9)
    def show(key,text):
        result['jade'][key]=a.check('jade','box=1 .*'+text,timeout=8).split(' hit=')[0]
        a.shot('receiver-'+key)
    def reading(key,c,n,song,voices):
        info=c.check('mix',rf'tracked={n} ready={voices} channels={voices} feeds=1 windows=1 pool=1 failed=0 counts=\{{{900000+song}={voices}\}}',timeout=13)
        time.sleep(.55)
        rows=[heads(c) for _ in range(4)]
        assert all(len(row)==voices and spread(row)<1 for row in rows),rows
        if c is b: assert all(set(map(int,row))==set(far) for row in rows)
        result['listeners'][key]=dict(mix=info,heads=rows,maxSpreadMs=max(map(spread,rows)),requests=http(c))
    def boxes(key,master=None,song=None):
        positions=installed+[-2,0,2,-1]
        state='false' if master is None else 'true'
        data=s.check('boxes '+' '.join(map(str,positions)),f'deck=1 disc=blank playing={state}')
        assert data.count('role=RECEIVER')==len(installed) and data.count('code='+code)>=len(installed)
        playing=re.findall(r'deck=(-?\d+) disc=(\w+) playing=true ticks=(\d+)',data)
        if master is None: assert not playing
        else:
            assert {int(x) for x,d,t in playing}=={master,*installed}
            assert len({t for x,d,t in playing})==1
            assert f'deck={master} disc={900000+song} playing=true' in data
        result['observations'][key]=data
        return data

    with Instance(name,'server',*args,port=o.port).ready() as s,client('a','VinylTest') as a,client('b','GuestTest') as b:
        for c in (a,b):
            c.ready(True)
            c.do('focus','clear','mouse 6 6')
        for cmd in ('time set noon','weather clear','gamerule advance_time false','gamerule send_command_feedback false',
                    'tp VinylTest 1.5 -60 .1 0 25','tp GuestTest 78.5 -60 .1 0 25'): s.console(cmd)
        s.do('display silent')
        s.console('setblock 1 -60 2 cloudvinyl:channel_station[facing=north]')
        s.do('stock VinylTest 0 1 c 120000','stock VinylTest 1 16 b','stock VinylTest 2 2 c 94000',
             'stock VinylTest 3 11 c 90000','stock VinylTest 4 3 c 68000')
        use(0,'sneakuse')
        tray('LOADED',1)
        use(1)
        tray('LOADED',17)
        use(8)
        wait_job(17)
        a.do('use')
        out=inventory(4)
        code=result['code']=re.search(r'slot=0 id=900001 .*code=([0-9A-F]{8}) role=MASTER',out)[1]
        assert 'blank slot=1 count=16 code='+code+' playable=true' in out
        a.do('inventory','wait .5','hoverdisc receiver')
        a.shot('receiver-item')
        a.do('close','mouse 6 6')
        ok('A plus 16 blanks returned one master and one stack of 16 actual receivers')
        use(2,'sneakuse')
        tray('LOADED',1)
        use(1,'sneakuse')
        assert 'code='+code in tray('LOADED',2)
        assert 'blank slot=1 count=15' in inventory(3)
        use(8)
        wait_job(2)
        a.do('use')
        out=inventory(4)
        assert 'blank slot=1 count=16 code='+code+' playable=true' in out
        assert re.search('slot=2 id=900002 .*code='+code+' role=MASTER',out),out
        ok('New song B first, one existing receiver last. Same channel retained and receiver stack merged')
        near=[1,*range(3,12)]
        far=list(range(76,82))
        s.console('fill -2 -60 2 11 -60 2 jukebox\nfill 76 -60 2 81 -60 2 jukebox')
        use(1,'use',1)
        assert 'blank slot=1 count=15 code='+code in inventory(4)
        installed=near[:-1]+far
        s.do('install '+' '.join(map(str,installed[1:])))
        assert 'blank slot=1 count=1 code='+code in inventory(4)
        boxes('idle')
        for c in (a,b):
            silent(c)
            assert not http(c)
        show('waiting','接收盘.*等待主控播放')
        ok('Manual survival insertion consumed one disc. Preinstalled receivers had no network activity')
        # Use the original master as the key, with a new station next to the array.
        s.console('setblock 0 -60 2 cloudvinyl:channel_station[facing=north]')
        use(8,'use',0)
        a.check('screen','TunerScreen')
        for i in (0,3,4): click('load.'+str(i))
        a.check('buttons',r'tray.2.*start')
        panel=result['extension']=tune_state()
        assert panel['code']==code and [v['role'] for v in panel['slots']]==['MASTER']*3
        assert [v['tuned'] for v in panel['slots']]==[True,False,False]
        a.shot('receiver-extend')
        click('start')
        a.check('tuner','"phase":"WORKING"')
        a.shot('receiver-working')
        s.check('tray 0','READY count=3',timeout=36)
        a.check('tuner','"phase":"READY"')
        click('finish')
        a.check('tuner','"phase":"EMPTY"')
        a.do('close')
        out=inventory(4)
        assert out.count('code='+code+' role=MASTER')==4 and 'blank slot=1 count=1' in out
        result['masters']=out
        s.console('setblock 0 -60 2 jukebox')
        ok('The existing master can add two new tracks via the panel without moving a receiver')
        use(0,'use',0)
        boxes('A',0,1)
        reading('nearA',a,10,1,7)
        reading('farA',b,6,1,6)
        show('playing-a','接收盘.*松林夜航')
        s.do('install '+str(near[-1]))
        installed=near+far
        boxes('late',0,1)
        reading('lateA',a,11,1,7)
        for c in (a,b):
            assert http(c)=={'/api/v3/song/detail':1,'/api/song/enhance/player/url':1,'/signal/900001':1},http(c)
        ok('Late receiver joined in phase. Both listeners obtained one grant and one signal each')
        use(2,'use',2)
        second=boxes('B',2,2)
        assert 'deck=0 disc=900001 playing=false ticks=0' in second
        reading('nearB',a,11,2,7)
        reading('farB',b,6,2,6)
        show('playing-b','接收盘.*琥珀色车站')
        for c in (a,b):
            assert http(c)=={'/api/v3/song/detail':2,'/api/song/enhance/player/url':2,'/signal/900001':1,'/signal/900002':1},http(c)
        use(8,'use',0)
        assert 'deck=0 disc=empty' in boxes('withoutA',2,2)
        ok('B took over all receivers, leaving A in place. Removing A did not interrupt B')
        use(3,'use',-1)
        boxes('failed',-1,11)
        for c in (a,b):
            c.check('mix',r'ready=0 channels=0 .*failed=[1-9]',timeout=8)
        a.check('jade','503.*自动重试',timeout=7)
        use(4,'use',-2)
        boxes('replaced',-2,3)
        failed=[http(c).get('/signal/900011') for c in (a,b)]
        reading('nearFinal',a,11,3,7)
        reading('farFinal',b,6,3,6)
        time.sleep(2.6)
        assert failed==[http(c).get('/signal/900011') for c in (a,b)] and all(failed)
        ok('Takeover cancelled stale 503 retries on both clients and restarted the array on a healthy song')
        use(8,'use',-2)
        boxes('stopped')
        for c in (a,b): silent(c)
        time.sleep(1)
        boxes('noFallback')
        assert 'CV_TEST HTTP' not in s.read()
        ok('Stopping the last master left the array idle and released both audio pools. No server audio traffic')
    result['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')


if __name__=='__main__':run(options())
