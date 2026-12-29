"""Pack copy only. Exercise the real tray and a 96-receiver array using test noise."""
import json, re, shutil, time
from pathlib import Path
from artifacts import PROBE
from multiplayer import options, profile
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from renditions import http


def run(o):
    name=o.prefix+'rxpack'
    root,ear=fresh(name),fresh(name+'ear')
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,root/'eula.txt')
    who=profile('VinylTest',2)
    (root/'ops.json').write_text(json.dumps([who])+'\n')
    args=['--stage','duo','--pack','--fixture']
    data=dict(instance=name,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
              views={},checks=[],network={},profiles={})
    def ok(message):
        print('PASS',message,flush=True)
        data['checks'].append(message)
    def action(id,right=False):
        c.check('buttons',r'\b'+re.escape(id)+r'\b')
        c.do(('righttap ' if right else 'tap ')+id)
    def network(key,n):
        s.console('cloudvinyl network')
        until=time.monotonic()+5
        while True:
            rows=re.findall('云胶同步 · (\\d+) 台唱片机 · (\\d+) 名范围内玩家',s.read())
            if rows and rows[-1]==(str(n),str(int(n>0))):break
            if time.monotonic()>until:raise AssertionError((key,n,rows))
            s.console('cloudvinyl network')
        data['network'][key]=dict(active=int(rows[-1][0]),listeners=int(rows[-1][1]),requests=http(c))
    def view(key,pattern):
        row=c.check('jade','box=1 .*'+pattern,timeout=10)
        data['views'][key]=row.split(' hit=')[0]
        c.shot('pack-'+key)
    with Instance(name,'server',*args,port=o.port).ready() as s,Instance(ear.name,'client',*args,'--connect','--directional',port=o.port) as c:
        c.ready()
        for _ in range(3):
            if 'AnnouncementScreen' not in c.do('screen'):break
            c.do('wait 7','click 320 292','wait .5')
        c.ready(True)
        try:
            data['packMods']=len(list((ear/'mods').glob('*.jar')))-2
            data['mods']=dict(re.findall(r'- (jade|dynamic_fps|zstdnet|sounds|meshelium|sodium|fabric-api|modmenu|jei|ftbquests) (\S+)',c.read()))
            c.do('focus','clear','wait .7','slot 8')
            for _ in range(3):
                if 'MesheliumPopupScreen' not in c.do('screen'):break
                c.do('press 256','wait .7')
            c.check('window','focused=true .*paused=false screen=none',timeout=15)
            for cmd in ['gamerule send_command_feedback false','time set noon','weather clear','tp VinylTest 1.5 -60 .1 0 25']:
                s.console(cmd)
            s.do('display silent','stock VinylTest 0 1 c','stock VinylTest 1 16 b','stock VinylTest 2 2 c')
            s.console('setblock 1 -60 2 cloudvinyl:channel_station[facing=north]')
            c.do('wait 1','use 1')
            c.check('screen','TunerScreen')
            action('load.0')
            action('load.1',True)
            action('load.2')
            panel=json.loads(c.check('tuner','"title":"琥珀色车站"').split('tuner=',1)[1].splitlines()[0])
            assert [d['role'] for d in panel['slots']]==['MASTER']+['RECEIVER']*16+['MASTER']
            c.do('mouse 8 8')
            c.shot('pack-tuner')
            action('take')
            c.check('tuner','"phase":"EMPTY"')
            c.do('close')
            s.check('stamps VinylTest','blank slot=1 count=16 code= playable=false')
            ok('In the pack, a real tray accepted two songs and 16 blanks, previewed the roles, and returned the entire batch')
            group='3e70db71-8e53-416f-bab2-12c25a99cbf3'
            poses=[(x,z) for x in range(-10,14) for z in range(2,6) if z!=2 or x not in (0,2)]+[(0,6),(1,6)]
            blank='cloudvinyl:blank_record[cloudvinyl:receiver="'+group+'",minecraft:jukebox_playable="cloudvinyl:stream",minecraft:item_model="cloudvinyl:receiver"]'
            s.console('fill -10 -60 2 13 -60 5 jukebox\nfill 0 -60 6 1 -60 6 jukebox')
            s.console('\n'.join(f'item replace block {x} -60 {z} container.0 with '+blank for x,z in poses))
            data['receivers']=len(poses)
            view('idle','接收盘.*等待主控播放')
            network('waiting',0)
            assert not http(c)
            ok('96 receiver positions produced no requests before a master played')
            for x,i,label in [(0,1,'first'),(2,2,'second')]:
                mark='channel:"'+group+'",role:"master"'
                if i==1:mark+=',owner:"'+who['uuid']+'",name:"VinylTest",loop:1b'
                item='cloudvinyl:record[cloudvinyl:disc={song:{id:'+str(900000+i)+'L,title:"大厅 '+str(i)+'",artist:"合成信号",duration_ms:120000},collector:1b,stamp:{'+mark+'}}]'
                s.console(f'item replace block {x} -60 2 container.0 with '+item)
                data['profiles'][label]=c.check('mix',rf'tracked=32 ready=7 channels=7 feeds=1 windows=1 pool=1 failed=0 counts=\{{{900000+i}=7\}}',timeout=18)
                view(label,'随主控绑定.*直接拆机.*大厅 1' if i==1 else '接收盘.*大厅 2')
                assert ('随主控绑定' in data['views'][label])==(i==1)
                network(label,97)
                assert http(c)['/signal/90000'+str(i)]==1
            ok('97 active sources, 32 tracked, seven audible, one shared feed per track. Swapping masters cleared the lock')
            c.do('use 2')
            c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0 failed=0',timeout=8)
            view('stopped','接收盘.*等待主控播放')
            network('stopped',0)
            assert http(c)=={'/api/v3/song/detail':2,'/api/song/enhance/player/url':2,'/signal/900001':1,'/signal/900002':1}
            assert 'CV_TEST HTTP' not in s.read()
            ok('After stopping the replacement all positions went idle. Neither song was requested twice')
        finally:
            c.do('clear','leave')
            c.check('session','connected=false .*audio=0 preview=false')
            c.do('wait 2','retirebaritone')
    data['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(data,ensure_ascii=False,indent=2)+'\n')


if __name__=='__main__':run(options())
