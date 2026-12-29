"""Migrate real 1.0.3 song roles, an unfinished tray and an active master into the receiver release."""
import argparse, json, re, shutil, time
from pathlib import Path
from artifacts import PROBE
from multiplayer import profile
from qa import JAR, SERVER_JAR, WORK, Instance, digest, fresh
from renditions import http


def run(o):
    name=o.prefix+'migration'
    root=fresh(name)
    assert 'eula=true' in o.eula_file.read_text().splitlines()
    shutil.copyfile(o.eula_file,root/'eula.txt')
    owner=profile('VinylTest',2)
    (root/'ops.json').write_text(json.dumps([owner])+'\n')
    old={side:o.previous.resolve()/f'CloudVinyl-{side}-1.0.3+mc26.2.jar' for side in ['Client','Server']}
    result=dict(instance=name,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
                previous={k:digest(v) for k,v in old.items()},checks=[],observations={})
    def ok(text):
        result['checks'].append(text)
        print('PASS',text,flush=True)
    flags=['--fixture','--stage','duo']
    def server(previous=False):
        extra=['--trial-jar',str(old['Server'])] if previous else []
        return Instance(name,'server',*flags,*extra,port=o.port).ready()
    def client(tag,previous=False):
        fresh(name+tag)
        extra=['--trial-jar',str(old['Client'])] if previous else []
        return Instance(name+tag,'client',*flags,*extra,'--connect',port=o.port)
    def decks(key,n):
        row=s.check('boxes 0 2 3','deck=2 disc=900001 playing=true')
        assert row.count('playing=true')==n and len(set(re.findall('playing=true ticks=(\\d+)',row)))==1,row
        assert 'owner=VinylTest code='+code+' role=MASTER' in row and 'code='+code+' role=FOLLOWER' in row,row
        result['observations'][key]=row
    channel='1f04ac1d-72ea-4784-a5a0-aba6f2aab43c'
    code=channel[:8].upper()
    def insert(x,master):
        mark='channel:"'+channel+'",role:"'+('master' if master else 'follower')+'"'
        if master: mark+=',owner:"'+owner['uuid']+'",name:"VinylTest",loop:1b'
        s.console(f'item replace block {x} -60 2 container.0 with cloudvinyl:record[cloudvinyl:disc='+
            '{song:{id:900001L,title:"A",artist:"Test",duration_ms:120000},collector:1b,stamp:{'+mark+'}}]')
    with server(True) as s,client('old',True) as a:
        a.ready(True)
        a.do('focus','clear')
        s.console('tp VinylTest 1.5 -60 .1 0 25\nfill 0 -60 2 3 -60 2 jukebox\nsetblock 1 -60 2 cloudvinyl:channel_station[facing=north]')
        s.do('stock VinylTest 0 2 c')
        a.do('slot 0','wait .3','sneakuse 1')
        result['observations']['oldTray']=s.check('tray 1','LOADED count=1 .*user=VinylTest')
        insert(2,False)
        insert(0,True)
        result['observations']['oldMix']=a.check('mix','tracked=2 ready=2 channels=2 feeds=1',timeout=14)
        s.console('save-all flush')
        assert not 'CV_TEST HTTP' in s.read()
        ok('Saved 1.0.3 with one unfinished tray, one bound looping master and an active follower')
    s.log.replace(WORK/(name+'-old.log'))
    (root/'mods'/old['Server'].name).unlink()
    with server() as s,client('prior',True) as old_client:
        old_client.wait('CV_TEST screen DisconnectedScreen world=false loaded=true',timeout=90)
        missing=re.findall(r'Registry entry \((cloudvinyl:\w+)\) is missing from local registry \((minecraft:\w+)\)',old_client.read())
        required=[('cloudvinyl:'+item,'minecraft:'+kind)
                  for item in ('spotlight','unsealer') for kind in ('block','item')]
        required.extend([('cloudvinyl:spotlight','minecraft:block_entity_type'),
                         ('cloudvinyl:spotlight_channel','minecraft:data_component_type'),
                         ('cloudvinyl:receiver','minecraft:data_component_type')])
        assert sorted(missing)==sorted(required) and not http(old_client),missing
        result['observations']['missing']=missing
        ok('Fabric refuses the old client at registry sync because it lacks the seven receiver, spotlight and unsealer entries')
        with client('upgraded') as a:
            a.ready(True)
            a.do('focus','clear','slot 8')
            s.check('tray 1','LOADED count=1 .*user=VinylTest')
            a.check('config','"allowBlankTuner":true')
            a.check('mix','tracked=2 ready=2 channels=2 feeds=1',timeout=15)
            decks('upgraded',2)
            a.do('sneakuse 1')
            s.check('tray 1','EMPTY count=0')
            s.check('stamps VinylTest','id=900002 edition=true')
            ok('Both roles, the channel, owner, active loop, input and default policy survived the upgrade')
            s.console('item replace block 3 -60 2 container.0 with cloudvinyl:blank_record[cloudvinyl:receiver="'+channel+'",minecraft:jukebox_playable="cloudvinyl:stream"]')
            a.check('mix','tracked=3 ready=3 channels=3 feeds=1',timeout=9)
            decks('expanded',3)
            assert 'role=RECEIVER locked=true owner=VinylTest' in result['observations']['expanded']
            result['requests']=http(a)
            assert http(a)['/signal/900001']==1
            ok('New receiver joins the migrated master in phase with its lock and no second media request')
            s.console('save-all flush')
    s.log.replace(WORK/(name+'-new.log'))
    with server() as s,client('again') as a:
        a.ready(True)
        a.do('focus','clear','slot 8')
        a.check('mix','tracked=3 ready=3 channels=3 feeds=1',timeout=15)
        decks('restarted',3)
        a.do('use 0')
        a.check('mix','tracked=0 ready=0 channels=0',timeout=6)
        result['observations']['stopped']=s.check('boxes 0 2 3','role=RECEIVER locked=false')
        assert 'playing=true' not in result['observations']['stopped']
        ok('A second restart preserved the live token. Owner ejection stopped the original follower and released the receiver')
    result['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')


if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('--prefix',required=True)
    p.add_argument('--port',type=int,default=25919)
    p.add_argument('--previous',type=Path,required=True)
    p.add_argument('--eula-file',type=Path,required=True)
    run(p.parse_args())
