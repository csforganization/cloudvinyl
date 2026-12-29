"""Verify real timed unsealing, access control, Jade and server restart."""
import json,re,shutil
from pathlib import Path
from qa import Instance,WORK,digest,fresh,JAR,SERVER_JAR
from artifacts import PROBE
from multiplayer import options,profile

def run(o):
    name=o.prefix+'unseal'
    d=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,d/'eula.txt')
    user='VinylTest'
    player=profile(user,2)
    stranger=profile('OtherOwner',2)
    channel='9aa7b011-344c-4b99-92c5-7dbc7f7e89e8'
    checks=[]
    report=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),checks=checks,jobs=[])
    def ok(text):
        checks.append(text)
        print('PASS',text,flush=True)
    def server():return Instance(name,'server','--fixture','--stage','duo',port=o.port).ready()
    def client(key):
        fresh(name+key)
        return Instance(name+key,'client','--fixture','--stage','duo','--user',user,'--connect','--jade',port=o.port)
    def pose():
        a.ready(True)
        a.do('focus','clear','slot 8')
        s.console('tp VinylTest 1.5 -60 .1 0 26')
    def put(item):
        s.console('item replace entity VinylTest hotbar.0 with '+item)
        a.do('slot 0','wait .35')
    def disc(who,premium=True):
        mark='channel:"'+channel+'",role:"master",owner:"'+who['uuid']+'",name:"'+who['name']+'",loop:1b'
        return ('cloudvinyl:record[cloudvinyl:disc={song:{id:900001L,title:"月色",artist:"测试",duration_ms:90000},collector:'+
            ('1b' if premium else '0b')+',stamp:{'+mark+'}},minecraft:item_model="cloudvinyl:'+
            ('collector' if premium else 'record')+'_master",minecraft:custom_data={proof:42}]')
    def job():
        row=s.check('tray 1','WORKING count=1 .*user=VinylTest')
        ticks=int(re.search('total=([0-9]+)',row)[1])
        assert 300<=ticks<=600 and ticks%20==0
        report['jobs'].append(ticks)
    def finish():
        s.console('tick sprint 620t')
        s.check('tray 1','READY count=1',timeout=34)
        a.check('jade','解印完成.*右键取回')
    def take():
        a.do('slot 8','use 1','use 1','wait .4')
        s.check('tray 1','EMPTY count=0')
    def verify(premium):
        row=s.check('stamps VinylTest',r'discs=1\b')
        assert re.search('slot=0 id=900001 edition='+str(premium).lower()+r' owner= loop=false code=\s*$',row,re.M),row
        s.console('data get entity VinylTest Inventory')
        saved=[t for t in s.read().splitlines() if 'proof' in t and '900001' in t][-1]
        assert '42' in saved and '月色' in saved and '90000' in saved and '_master' not in saved,saved
    with server() as s,client('a') as a:
        pose()
        s.do("display silent")
        s.console('gamerule send_command_feedback false\ntime set noon\nweather clear\nsetblock 1 -60 2 cloudvinyl:unsealer[facing=north]')
        a.check('jade','解印台.*支持典藏版与接收盘')
        a.shot('idle')
        put(disc(stranger))
        a.do('use 1','wait .4')
        s.check('tray 1','EMPTY count=0')
        s.check('stamps VinylTest','owner=OtherOwner loop=true code=9AA7B011')
        put(disc(player,False))
        a.do('use 1','wait .4')
        s.check('tray 1','EMPTY count=0')
        s.check('stamps VinylTest','edition=false owner=VinylTest loop=true')
        ok('Without OP, another owner and the default standard-edition policy both prevent unsealing')
        put(disc(player))
        a.do('use 1','use 1')
        job()
        s.check('stamps VinylTest','discs=0')
        a.check('jade','解印中.*月色')
        a.shot('working')
        s.console('save-all flush')
    s.log.replace(WORK/(name+'-before.log'))
    with server() as s,client('b') as a:
        pose()
        finish()
        a.shot('ready')
        take()
        verify(True)
        ok('Real restart completes the owner job exactly once with title, edition and third-party data intact')
        a.do('slot 0','use 1','wait .3')
        s.check('tray 1','EMPTY count=0')
        s.console('op VinylTest')
        a.do('command cloudvinyl','wait .4','clear','request allowStandardUnsealer 0')
        a.check('config','"allowStandardUnsealer":true')
        a.check('jade','支持标准版、典藏版与接收盘')
        put(disc(stranger,False))
        a.do('use 1')
        job()
        finish()
        take()
        verify(False)
        ok('An OP can clear a different owner after explicitly enabling standard records')
        put('cloudvinyl:blank_record[cloudvinyl:receiver="'+channel+'",minecraft:jukebox_playable="cloudvinyl:stream",minecraft:item_model="cloudvinyl:receiver"]')
        a.do('use 1')
        job()
        a.check('jade','解印中.*接收盘')
        finish()
        a.check('jade','解印完成.*空白唱片')
        take()
        s.check('stamps VinylTest','blank slot=0 count=1 code= playable=false')
        ok('Receiver becomes a single plain blank with no tuning and no jukebox component')
    (WORK/(name+'.json')).write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
if __name__=='__main__':run(options())
