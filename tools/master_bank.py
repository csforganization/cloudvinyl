"""A full 32-disc tuning job, a rejected extra disc, and two listeners at different ranges."""
import json, re, shutil, time
from pathlib import Path
from artifacts import PROBE
from ceiling import heads, spread
from multiplayer import options, profile
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from renditions import http

def run(o):
    name=o.prefix+'fullband'
    world=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,world/'eula.txt')
    (world/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    args=['--fixture','--stage','duo']
    result=dict(instance=name,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
                checks=[],observations={},listeners={})
    def client(suffix,username):
        fresh(name+suffix)
        return Instance(name+suffix,'client',*args,'--connect','--user',username,'--directional',port=o.port)
    def ok(text):
        result['checks'].append(text)
        print('PASS',text,flush=True)
    def tray(phase,count):
        return server.check('tray 0',rf'tray 0 {phase} count={count}\b',timeout=37 if phase=='READY' else 6)
    def silent(c):
        return c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0 failed=0',timeout=8)
    with Instance(name,'server',*args,port=o.port).ready() as server,client('a','VinylTest') as a,client('b','GuestTest') as b:
        for c in (a,b):
            c.ready(True)
            c.do('focus','clear','mouse 6 6')
        for cmd in ('time set noon','weather clear','gamerule advance_time false','gamerule send_command_feedback false',
                    'tp VinylTest .5 -60 .5 0 25','tp GuestTest 74.5 -60 .5 90 0',
                    'setblock 0 -60 2 cloudvinyl:channel_station[facing=north]'):
            server.console(cmd)
        tray('EMPTY',0)
        a.do('slot 0','wait .3')
        for count in range(1,33):
            server.do('stock VinylTest 0 1 c 55000')
            a.do('wait .16','sneakuse 0')
            tray('LOADED',count)
        server.do('stock VinylTest 0 1 c 55000')
        a.do('wait .16','sneakuse 0')
        a.check('notice','已放满 32 件')
        tray('LOADED',32)
        before=server.check('stamps VinylTest',r'discs=1\b')
        assert 'slot=0 id=900001' in before and 'role=' not in before
        a.do('slot 8','wait .25','use 0')
        run=tray('WORKING',32)
        total=result['durationTicks']=int(re.search(r'total=(\d+)',run)[1])
        assert 300<=total<=600 and total%20==0
        for i in range(1,5):
            server.do('stock VinylTest '+str(i)+' 2 c')
        tray('READY',32)
        a.do('use 0')
        a.check('notice','请再腾出 1 格背包空间')
        tray('READY',32)
        assert 'role=' not in server.check('stamps VinylTest',r'discs=5\b')
        for i in range(1,5):
            server.do('stock VinylTest '+str(i)+' 0')
        a.do('use 0')
        tray('EMPTY',0)
        out=server.check('stamps VinylTest',r'discs=33\b')
        result['inventory']=out
        ids=re.findall(r'code=([A-F0-9]{8}) role=(MASTER|FOLLOWER)',out)
        assert len(ids)==32 and len({i for i,r in ids})==1
        assert [role for _,role in ids]==['MASTER']+['FOLLOWER']*31
        assert 'slot=0 id=900001 edition=true owner= loop=false code=\n' in out
        assert 'slot=1 id=900001 edition=true owner= loop=false code='+ids[0][0]+' role=MASTER' in out
        ok('Full real tuning job, 33rd disc rejected, no partial release, single master in the first free slot')
        positions=[x for x in range(-16,16) if x!=0]
        # Vanilla commands move the actual newly returned follower stacks to
        # a row of idle jukeboxes. Keep the extra unmarked disc in slot 0.
        commands=['fill -16 -60 2 15 -60 2 jukebox']
        for slot,x in enumerate(positions,2):
            label='hotbar.'+str(slot) if slot<9 else 'inventory.'+str(slot-9)
            commands.extend([f'item replace block {x} -60 2 container.0 from entity VinylTest {label}',
                             f'item replace entity VinylTest {label} with air'])
        server.console('\n'.join(commands))
        server.check('stamps VinylTest',r'discs=2\b')
        def row(label,playing):
            state='true' if playing else 'false'
            text=server.check('boxes 0 '+' '.join(map(str,positions)),f'deck=15 disc=900001 playing={state}')
            assert text.count('role=FOLLOWER')==31 and text.count('code='+ids[0][0])==31+int(playing)
            required='deck=0 disc=900001 playing=true' if playing else 'deck=0 disc=empty playing=false'
            assert required in text and text.count('playing='+state)==32
            ticks=list(map(int,re.findall(r'ticks=(\d+)',text)))
            assert len(ticks)==32 and len(set(ticks))==1 and (ticks[0]>0 if playing else ticks[0]==0)
            result['observations'][label]=text
        row('waiting',False)
        for c in (a,b):
            silent(c)
            assert not http(c)
        ok('31 preloaded followers, both clients idle, zero song requests')
        a.do('slot 1','wait .3','use 0')
        row('started',True)
        for c,tag,tracked,active in [(a,'near',32,7),(b,'far',5,5)]:
            reading=c.check('mix',f'tracked={tracked} ready={active} channels={active} feeds=1 windows=1 pool=1 failed=0',timeout=16)
            c.do('wait .8','audio')
            audio=c.read().split('CV_TEST DO audio')[-1]
            assert audio.count('relative=0 directional=true hrtf=true hrtfStatus=1')==active
            samples=[]
            for _ in range(6):
                h=heads(c)
                assert len(h)==active and spread(h)<1
                if tag=='far':assert set(map(int,h))==set(range(11,16))
                samples.append(h)
                time.sleep(.18)
            result['listeners'][tag]=dict(mix=reading,heads=samples,spreadMs=max(map(spread,samples)),requests=http(c))
            assert http(c)=={'/api/v3/song/detail':1,'/api/song/enhance/player/url':1,'/signal/900001':1}
        row('active',True)
        ok('All 32 clocks agree, one local signal per listener, far listener hears five followers outside master radius')
        a.do('use 0')
        row('stopped',False)
        for c,tag in ((a,'near'),(b,'far')):
            silent(c)
            assert http(c)==result['listeners'][tag]['requests']
        assert 'CV_TEST HTTP' not in server.read()
        ok('Withdrawing the master stops all 31 followers and releases both client audio pools')
    result['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')

if __name__=='__main__':run(options())
