"""Replay in-game path profiles through the release client's real short-page DSP."""
import argparse
import json
import os
import platform
import statistics
import subprocess
import tempfile
from pathlib import Path
from qa import ROOT, WORK, JAR, SERVER_JAR, digest

def serialize(room):
    params=[room[k] for k in ('space','wet','decaySec','cutoffHz','toneHz','immersion','warmth')]
    params.extend(room['pattern'][k] for k in ('a','b','c','d','e','pre','g1','g2','g3','g4','g5','tail'))
    params.extend((room['directGain'],room['directHz']))
    return ','.join(map(str,params))

def run(prefix,repeats,packaged):
    assert repeats>0
    client,host=digest(JAR),digest(SERVER_JAR)
    profiles={}
    inputs={}
    for name,suffix,scenes in [
        ('paths-hrtf','hrtfpaths',['open','over','closed','east','west']),
        ('paths','paths',['open','closed','solid','east','west','corner','blockedCorner'])]:
        path=ROOT/'docs/evidence'/(name+'.json') if packaged else WORK/(prefix+suffix+'.json')
        rows=json.loads(path.read_text())
        assert rows['result']=='pass' and rows['sha256']==client and rows['serverSha256']==host
        inputs[name]=digest(path)
        for key in scenes:
            entry=rows['readings'][key]
            voice=entry['voices']['0'] if 'voices' in entry else entry
            assert voice['dsp'] and voice['collector'] and (voice['room']['wet']>0 or voice['room']['directGain']<1)
            profiles[name+'/'+key]=serialize(voice['room'])
    trials=[]
    WORK.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=WORK) as tmp:
        source=ROOT/'tools/dsp/PathComparison.java'
        subprocess.run(['javac','--release','25','-cp',JAR,'-d',tmp,source],check=True)
        for i in range(repeats):
            process=subprocess.check_output(['java','--enable-native-access=ALL-UNNAMED','-Xmx160M',
                '-cp',str(JAR)+os.pathsep+tmp,'dev.limao.cloudvinyl.client.PathComparison',*profiles.values()])
            result=json.loads(process)
            trials.append(result.pop('runs'))
            if not i:metadata=result
            assert result==metadata
            print('PCM comparison',i+1,'of',repeats,flush=True)
    report=dict(sha256=client,serverSha256=host,system=platform.system()+' '+platform.machine(),
        **metadata,inputs=inputs,order=list(profiles),repeats=repeats,result='pass',runs=[],
        method='Independent JVMs. Measured in-game profiles, seeded noise, RoomEffect processing and PCM copy. '
               'Thread CPU time per batch of voices. Median across trials. Heap allocations exclude direct buffers. '
               'Moving test changes profile every two pages with staggered voice offsets. All samples compared including warmup.')
    for group in zip(*trials,strict=True):
        row={k:v for k,v in group[0].items() if k not in ('java','native')}
        assert all(all(r[k]==v for k,v in row.items()) for r in group)
        row['checked']*=repeats
        for key in ('java','native'):
            row[key]={k:statistics.median(r[key][k] for r in group) for k in group[0][key]}
            row[key]['trials']=[r[key]['oneCorePercent'] for r in group]
            assert 0<row[key]['p95Us']<=row[key]['p99Us']<row['frames']*1e6/report['hz']
        row['speedup']=round(row['java']['oneCorePercent']/row['native']['oneCorePercent'],3)
        report['runs'].append(row)
        print(row)
    assert len(report['runs'])==5
    (WORK/(prefix+'pathbench.json')).write_text(json.dumps(report,indent=2)+'\n')

if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('--prefix',required=True)
    p.add_argument('--packaged',action='store_true',help='take measured room profiles from the source archive')
    p.add_argument('--repeats',type=int,default=3)
    a=p.parse_args()
    run(a.prefix,a.repeats,a.packaged)
