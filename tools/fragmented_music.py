"""Use the same OP import screen twice, first with a cut M4A then with its intact counterpart."""
import json
from pathlib import Path
import shutil
import subprocess

from artifacts import PROBE
from multiplayer import options, profile
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh


def run(o):
    name=o.prefix+'fragmented'
    world=fresh(name)
    client=fresh(name+'a')
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,world/'eula.txt')
    (world/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
    sample=client/'分片测试.m4a'
    broken=client/'片段缺失.m4a'
    subprocess.run(['ffmpeg','-loglevel','error','-nostdin','-f','lavfi','-i',
        'anoisesrc=duration=12:sample_rate=48000:amplitude=0.03:seed=7683','-ac','2','-threads','1',
        '-c:a','aac','-movflags','+empty_moov+default_base_moof+global_sidx','-frag_duration','1000000',
        '-f','mp4',str(sample)],check=True)
    data=sample.read_bytes()
    last=data.rfind(b'moof')-4
    assert 0<data.index(b'sidx')<data.index(b'moof')<last
    broken.write_bytes(data[:last])
    report=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),checks=[])
    args=['--fixture','--stage','duo']
    config=world/'config/cloudvinyl/server.json'
    with Instance(name,'server',*args,port=o.port).ready() as s,Instance(name+'a','client',*args,
            '--user','VinylTest','--connect','--height','960',port=o.port).ready(True) as a:
        s.do('display silent','setup')
        a.do('focus','clear','mouse 4 4','slot 8','command cloudvinyl')
        a.check('screen','ShopScreen.*op=true')
        a.do('tap tab.CUSTOM','wait .25','tap addCustom')
        a.check('screen','CustomMusicScreen')
        a.do('field 0 '+broken.name,'field 1 分片测试','field 2 云胶实验室','tap inspect')
        a.check('customState','ready=false busy=false uploading=false error=不能完整解码此 M4A',timeout=20)
        controls=a.do('buttons')
        assert 'preview' not in controls and 'publish' not in controls,controls
        a.shot('incomplete')
        report['checks'].append('Cut on a complete fragment boundary. Error shown and both preview and upload disabled.')
        a.do('field 0 '+sample.name,'tap inspect')
        a.check('customState','ready=true busy=false uploading=false error= progress=',timeout=20)
        a.shot('inspected')
        a.do('tap preview')
        a.check('screen','playing=true buffer=false',timeout=12)
        a.check('levels',r'"preview":\[',timeout=10)
        assert not json.loads(config.read_text())['custom']
        a.do('tap publish')
        a.check('screen','ShopScreen',timeout=20)
        row,=json.loads(config.read_text())['custom'].values()
        assert row['title']=='分片测试' and 11950<=row['durationMs']<=12050
        ref=row['audio']
        assert ref['format']=='M4A' and digest(sample)==ref['sha256']
        assert digest(config.parent/'audio'/(ref['sha256']+'.audio'))==digest(sample)
        report['checks'].append('Intact M4A succeeded in the same dialog, reached OpenAL and uploaded unchanged on confirmation.')
        report['format']=ref['format']
        report['durationMs']=row['durationMs']
    (WORK/(name+'.json')).write_text(json.dumps(report,indent=2)+'\n')
    for line in report['checks']:
        print('PASS',line,flush=True)


if __name__=='__main__':
    run(options())
