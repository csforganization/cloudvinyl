"""Two independent players, live channel ownership and destructive jukebox removal."""
import json, shutil, uuid
from pathlib import Path
from artifacts import PROBE
from multiplayer import options, profile
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from renditions import http


def run(o):
    name=o.prefix+'rxlock'
    root=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,root/'eula.txt')
    (root/'ops.json').write_text('[]\n')
    base=['--fixture','--stage','duo']
    result=dict(instance=name,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
                checks=[],observations={},jade={},models={})
    channel=str(uuid.UUID('21f3fc47-a539-4b07-abac-076412345678'))
    code=channel[:8].upper()
    blank='cloudvinyl:blank_record[cloudvinyl:receiver="'+channel+'",minecraft:jukebox_playable="cloudvinyl:stream",minecraft:item_model="cloudvinyl:receiver"]'
    def ok(text):
        result['checks'].append(text)
        print('PASS',text,flush=True)
    def client(tag,player):
        fresh(name+tag)
        return Instance(name+tag,'client',*base,'--user',player,'--connect','--jade','--height','960',port=o.port)
    def master(x,i,title,player=None,collector=True):
        mark='channel:"'+channel+'",role:"master"'
        if player: mark+=',owner:"'+profile(player,0)['uuid']+'",name:"'+player+'",loop:1b'
        record='cloudvinyl:record[cloudvinyl:disc={song:{id:'+str(900000+i)+'L,title:"'+title+'",artist:"测试信号",duration_ms:120000},collector:'+('1b' if collector else '0b')+',stamp:{'+mark+'}}]'
        s.console(f'item replace block {x} -60 2 container.0 with '+record)
        s.check(f'boxes {x}',f'disc={900000+i} playing=true')
    def receiver(x):
        s.console(f'item replace block {x} -60 2 container.0 with '+blank)
    def state(key,who='',playing=True):
        match='disc=blank playing='+str(playing).lower()+'.*role=RECEIVER locked='+str(bool(who)).lower()+' owner='+who
        result['observations'][key]=s.check('boxes 1',match)
    def jade(key,owner,song='',c=None):
        viewer=a if c is None else c
        match=('随主控绑定.*'+owner+'.*接收盘.*直接拆机将销毁绑定唱片.*' if owner else '接收盘.*')+(song or '等待主控播放')
        row=viewer.check('jade','box=1 .*'+match,timeout=10).split(' hit=')[0]
        assert ('随主控绑定' in row)==bool(owner) and ('直接拆机' in row)==bool(owner),row
        model=viewer.check('cabinet 1','mark_link')
        assert ('mark_lock' in model)==bool(owner) and 'mark_loop' not in model,model
        result['models'][key]=model
        result['jade'][key]=row
        viewer.shot('lock-'+key)
    def refuse(c,owner):
        c.do('use 1')
        c.check('notice',owner+'.*只有绑定者和 OP')
        state('denied'+owner,owner)
    def drops(x,label):
        result['observations'][label]=s.check(f'floor {x}','discs=0 blanks=0')
    with Instance(name,'server',*base,port=o.port).ready() as s,client('a','VinylTest') as a,client('b','GuestTest') as b:
        for c in (a,b):
            c.ready(True)
            c.do('focus','clear','mouse 5 5','slot 8')
        for cmd in ('time set noon','weather clear','gamerule advance_time false','gamerule send_command_feedback false',
                    'tp VinylTest 1.5 -60 .1 0 25','tp GuestTest -.5 -60 .1 0 25'):
            s.console(cmd)
        s.do('display silent')
        s.console('fill -2 -60 2 4 -60 2 jukebox')
        receiver(1)
        state('idle','',False)
        jade('idle','')
        master(0,1,'甲站 · 典藏','VinylTest')
        state('first','VinylTest')
        a.check('mix','tracked=2 ready=2 channels=2',timeout=12)
        jade('first','VinylTest','甲站')
        refuse(b,'VinylTest')
        s.console('setblock 1 -61 2 hopper')
        b.do('attack 1')
        b.check('notice','直接拆机将销毁绑定唱片')
        state('hopper','VinylTest')
        s.console('setblock 1 -61 2 stone')
        ok('The receiver mirrors the owner, shows a lock and removal warning. Other players and a hopper cannot extract it')
        s.console('item replace entity VinylTest hotbar.0 with '+blank+' 15\ngive VinylTest stone 2240')
        a.do('use 1')
        s.check('boxes 1','disc=empty')
        row=s.check('stamps VinylTest','blank slot=0 count=16 code='+code+' playable=true')
        assert 'discs=0' in row and row.count('blank slot=')==1
        result['observations']['merged']=row
        s.console('clear VinylTest minecraft:stone')
        a.do('slot 0','wait .25','use 1','slot 8')
        state('return','VinylTest')
        s.check('stamps VinylTest','blank slot=0 count=15 code='+code)
        ok('Owner withdrawal merged the unmodified receiver into a stack of 15 in a full inventory. Reinsertion locked it again')
        master(2,2,'乙站 · 标准','GuestTest',False)
        state('second','GuestTest')
        a.check('mix','tracked=2 ready=2 channels=2',timeout=12)
        jade('second','GuestTest','乙站')
        refuse(a,'GuestTest')
        s.check('boxes 0','playing=false.*owner=VinylTest')
        s.console('tp GuestTest 250.5 -60 .1 0 25')
        b.check('mix','tracked=0 ready=0',timeout=10)
        b.do('wait .8')
        s.console('tp VinylTest -.5 -60 .1 0 25\ntp GuestTest 1.5 -60 .1 0 25')
        jade('rejoin','GuestTest','乙站',b)
        b.do('use 1')
        s.check('boxes 1','disc=empty')
        s.check('stamps GuestTest','blank slot=0 count=1 code='+code)
        b.do('slot 0','wait .25','use 1','slot 8')
        state('back','GuestTest')
        ok('A bound standard master replaced the collector owner immediately. The first owner was refused and new owner could retrieve after rejoining')
        s.console('tp VinylTest 1.5 -60 .1 0 25\ntp GuestTest -.5 -60 .1 0 25')
        s.console('op VinylTest')
        a.do('use 1')
        s.check('boxes 1','disc=empty')
        s.check('stamps VinylTest','blank slot=0 count=16 code='+code)
        a.do('slot 0','wait .25','use 1','slot 8')
        s.console('deop VinylTest')
        master(3,3,'自由播放')
        state('free')
        jade('free','','自由播放')
        b.do('use 1')
        s.check('boxes 1','disc=empty')
        result['observations']['freeDrop']=s.check('floor 1','discs=0 blanks=1')
        ok('OP could withdraw during playback. Switching to an unbound master restored vanilla ejection for everyone')
        s.console('kill @e[type=item]')
        receiver(1)
        a.do('use 3')
        state('stop','',False)
        jade('stop','')
        s.console('kill @e[type=item]')
        master(-1,1,'甲站 · 再播','VinylTest')
        state('relock','VinylTest')
        receiver(-2)
        s.check('boxes -2','locked=true owner=VinylTest')
        s.do('blastbox -2')
        s.check('boxes -2','missing')
        drops(-2,'explodedReceiver')
        state('afterExplosion','VinylTest')
        s.console('gamemode creative GuestTest')
        b.do('wait .45','attack 1')
        s.check('boxes 1','missing')
        drops(1,'brokenReceiver')
        s.console('setblock 1 -60 2 jukebox')
        receiver(1)
        state('restoredReceiver','VinylTest')
        b.do('wait .5','attack -1')
        s.check('boxes -1','missing')
        drops(-1,'brokenMaster')
        state('masterRemoved','',False)
        jade('after-break','')
        s.do('blastbox 0')
        s.check('boxes 0','missing')
        drops(0,'explodedMaster')
        for c in (a,b):c.check('mix','tracked=0 ready=0 channels=0',timeout=7)
        ok('Explosion and non-owner creative mining removed cabinets without dropping locked receivers or masters. Destroying the master unlocked remaining receivers')
        # A real survival attack uses the player's mining/loot code as well as block removal.
        # Use a fast axe and Haste to finish in a single mouse-down in the disposable world.
        s.console('gamemode survival GuestTest\nitem replace entity GuestTest hotbar.8 with minecraft:netherite_axe\n'
                  'effect give GuestTest haste 90 100 true\ntp GuestTest -.5 -60 -.5 0 25')
        b.do('slot 8','wait .6')
        s.console('setblock 0 -60 2 jukebox')
        master(0,1,'甲站 · 拆机','VinylTest')
        state('lastOwner','VinylTest')
        b.do('attack 1')
        s.check('boxes 1','missing')
        result['observations']['survivalReceiver']=s.check('floor 1','cabinets=1 discs=0 blanks=0')
        s.console('kill @e[type=item]')
        b.do('wait .6','attack 0')
        s.check('boxes 0','missing')
        result['observations']['survivalMaster']=s.check('floor 0','cabinets=1 discs=0 blanks=0')
        s.console('kill @e[type=item]\nsetblock 0 -60 2 jukebox')
        receiver(0)
        s.check('boxes 0','playing=false.*locked=false')
        b.do('wait .65','attack 0')
        s.check('boxes 0','missing')
        result['observations']['survivalIdle']=s.check('floor 0','cabinets=1 discs=0 blanks=1')
        ok('Non-owner survival mining drops exactly one cabinet and no locked disc. Idle receiver control drops one cabinet and one receiver')
        assert 'CV_TEST HTTP' not in s.read()
        result['requests']=[http(c) for c in (a,b)]
    result['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')


if __name__=='__main__':run(options())
