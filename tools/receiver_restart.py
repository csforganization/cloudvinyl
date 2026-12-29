"""An unloaded old master must not reclaim its channel after a real restart."""
import json, re, shutil, time, uuid
from pathlib import Path
from artifacts import PROBE
from multiplayer import options, profile
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from renditions import http


def run(o):
    name=o.prefix+'handoff'
    root=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,root/'eula.txt')
    (root/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    args=['--fixture','--stage','duo']
    result=dict(instance=name,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
                checks=[],observations={})
    def server(): return Instance(name,'server',*args,port=o.port).ready()
    def client(tag):
        fresh(name+tag)
        return Instance(name+tag,'client',*args,'--connect',port=o.port).ready(True)
    def ok(text):
        print('PASS',text,flush=True)
        result['checks'].append(text)
    dim='execute in minecraft:the_nether run '
    def load(active,label):
        marker='CV_LOAD_'+label
        s.console(dim+'forceload '+('add' if active else 'remove')+' 448 448')
        for _ in range(60):
            s.console(dim+'execute '+('if' if active else 'unless')+' loaded 448 128 448 run say '+marker)
            if marker in s.read():return
        raise AssertionError(label)
    def show(label,count,song=0):
        info=s.check('boxes 0 1 2 3',r'deck=0 disc=blank playing='+('true' if count else 'false'))
        assert info.count('role=RECEIVER')==2 and info.count('playing=true')==count,info
        receivers=[line for line in info.splitlines() if 'role=RECEIVER' in line]
        assert all(('locked=true owner=VinylTest' if 'playing=true' in line else 'locked=false owner=') in line
                   for line in receivers),info
        if song==2:
            assert 'deck=1 disc=blank playing=false' in info and 'deck=2 disc=900002 playing=true' in info
            assert len(set(re.findall(r'playing=true ticks=(\d+)',info)))==1
        result['observations'][label]=info
        pattern=f'tracked={count} ready={count} channels={count} feeds={int(count>0)} windows={int(count>0)} pool={int(count>0)} failed=0'
        if count: pattern+=rf' counts=\{{{900000+song}={count}\}}'
        result['observations'][label+'Mix']=a.check('mix',pattern,timeout=12)
    def assert_old_stopped(tag):
        for x in (448,449):
            marker=f'CV_QUIET_{tag}_{x}'
            pos=f'{x} 128 448'
            for _ in range(20):
                s.console(dim+f'execute if data block {pos} RecordItem unless data block {pos} ticks_since_song_started run say '+marker)
                if marker in s.read():break
            else:
                s.console(dim+'data get block '+pos)
                raise AssertionError(s.read()[-800:])
    def song(i,n):
        channel=uuid.UUID(int=(18<<64)+i)
        owner=profile('VinylTest',2)['uuid']
        return 'cloudvinyl:record[cloudvinyl:disc={song:{id:'+str(900000+n)+'L,title:"Source",artist:"Fixture",duration_ms:120000},collector:1b,'+\
            'stamp:{channel:"'+str(channel)+'",role:"master",owner:"'+owner+'",name:"VinylTest",loop:1b}}]'
    with server() as s,client('a') as a:
        s.console('tp VinylTest 1.5 -60 .5 0 25')
        s.console('fill 0 -60 2 3 -60 2 jukebox')
        for i in (0,1):
            channel=uuid.UUID(int=(18<<64)+i+1)
            s.console(f'item replace block {i} -60 2 container.0 with cloudvinyl:blank_record[cloudvinyl:receiver="{channel}",minecraft:jukebox_playable="cloudvinyl:stream"]')
        show('waiting',0)
        load(True,'start')
        for i in (0,1):
            s.console(dim+f'setblock {448+i} 128 448 jukebox')
            s.console(dim+f'item replace block {448+i} 128 448 container.0 with '+song(i+1,1))
        show('remote',2,1)
        load(False,'unload')
        show('unloaded',0)
        ok('Two loaded receivers stop while the two original looping Nether masters are unloaded')
        for i in (0,1):
            s.console(f'item replace block {2+i} -60 2 container.0 with '+song(i+1,2))
        a.check('mix','tracked=4 ready=4 .*counts=\\{900002=4\\}',timeout=12)
        a.do('use 3')
        show('oneStopped',2,2)
        s.console('save-all flush')
        assert 'CV_TEST HTTP' not in s.read()
        ok('New masters took over both channels. Only one replacement is still playing at save time')
    s.log.replace(WORK/(name+'-first.log'))
    with server() as s,client('b') as a:
        show('restart',2,2)
        load(True,'afterRestart')
        assert_old_stopped('first')
        show('stale',2,2)
        ok('Both stale masters stay inserted and silent after loading, with and without a live replacement')
        a.do('use 2')
        show('end',0)
        load(False,'again')
        load(True,'final')
        assert_old_stopped('final')
        show('rechecked',0)
        result['requests']=http(a)
        assert not http(a).get('/signal/900001') and http(a).get('/signal/900002')==1
        assert 'CV_TEST HTTP' not in s.read()
        ok('Ejecting the last replacement and reloading the originals never resurrects an earlier song')
    result['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')


if __name__=='__main__':run(options())
