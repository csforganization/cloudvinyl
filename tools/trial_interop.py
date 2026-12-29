"""Test each half of a rolling upgrade with a saved copy of the previous universal build."""
import argparse,re
import json
import shutil
import time
from pathlib import Path
from multiplayer import profile
from qa import Instance, JAR, SERVER_JAR, WORK, ROOT, digest, fresh
from renditions import http

def run(o):
    previous=json.loads((ROOT/'tools/dsp/hall-reference.json').read_text())['jarSha256']
    assert digest(o.trial_jar)==previous and digest(JAR)!=previous
    name=o.prefix+'trial'
    data=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),previous=previous,
        method='Independent old client and old server trials. Two loopback signals, normal and collector editions.',
        checks=[],pairs={})
    assert 'eula=true' in o.eula_file.read_text().splitlines()
    ops=[profile('VinylTest',2)]
    if o.owner:ops.append(profile(o.owner,4))
    trial=['--trial-jar',str(o.trial_jar.resolve())]
    flags=['--fixture','--stage','duo']
    for old in ['client','server']:
        server=name+old
        client=server+'ear'
        d=fresh(server)
        fresh(client)
        shutil.copyfile(o.eula_file,d/'eula.txt')
        (d/'ops.json').write_text(json.dumps(ops)+'\n')
        with Instance(server,'server',*flags,*(trial if old=='server' else []),port=o.port).ready() as s, \
                Instance(client,'client',*flags,*(trial if old=='client' else []),'--connect',port=o.port) as c:
            c.wait(r'CV_TEST screen (?:DisconnectedScreen world=false|none world=true) loaded=true',timeout=120)
            if 'DisconnectedScreen world=false' in c.read():
                absent=sorted(re.findall(r'Registry entry \((cloudvinyl:\w+)\) is missing from local registry \((minecraft:\w+)\)',c.read()))
                required=sorted([('cloudvinyl:'+block,'minecraft:'+registry)
                    for block in ['binder','channel_station','unsealer','spotlight'] for registry in ['item','block']]+[('cloudvinyl:station','minecraft:block_entity_type'),
                    ('cloudvinyl:spotlight','minecraft:block_entity_type'),('cloudvinyl:spotlight_channel','minecraft:data_component_type'),
                    ('cloudvinyl:receiver','minecraft:data_component_type')])
                assert old=='client' and absent==required,(old,absent)
                assert not http(c)
                data['pairs'][old]=dict(instance=server,compatibility='rejected',missing=absent)
                data['checks'].append('old client rejected before entering the world due to twelve new registry entries')
                continue
            c.ready(True)
            c.do('focus','clear')
            c.check('screen','op=true')
            s.do('stand','bank 2:1 3:2:c')
            query='tracked=2 ready=2 channels=2 feeds=2 windows=2 pool=2 failed=0'
            c.check('mix',query,timeout=20)
            def read():
                return json.loads(c.do('pulseinfo').split('pulse=',1)[1].splitlines()[0])['voices']
            start=read()
            requests=http(c)
            assert requests['/signal/900001']==requests['/signal/900002']==1
            time.sleep(5.8)
            c.check('mix',query)
            end=read()
            assert http(c)==requests and len(end)==2
            for key,row in start.items():
                assert row['cursor']==end[key]['cursor'] and end[key]['sync']>row['sync']
                assert end[key]['pos']>row['pos']+5000 and end[key]['bytes']>row['bytes']
            c.do('audio','wait .4')
            assert c.read().split('CV_TEST DO audio')[-1].count('openal playing=true distance=64.0')==2
            s.do('bank 2:0')
            c.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0')
            s.do('bank 3:0')
            c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0')
            assert 'CV_TEST HTTP' not in s.read()
            data['pairs'][old]=dict(instance=server,compatibility='joined',requests=requests,start=start,end=end)
            data['checks'].append('universal '+old+': join, OP status, two positioned sounds, heartbeat, two independent stops')
    data['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(data,indent=2)+'\n')
    print('PASS',data['checks'])

if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('--prefix',required=True)
    p.add_argument('--eula-file',type=Path,required=True)
    p.add_argument('--trial-jar',type=Path,required=True)
    p.add_argument('--port',type=int,default=25862)
    p.add_argument('--owner')
    run(p.parse_args())
