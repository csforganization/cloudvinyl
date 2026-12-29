"""Measure the actual Fabric client JAR before world and renderer threads start."""
import argparse, csv, io, json, os, re, shutil, statistics, subprocess, tempfile
from hashlib import sha256
from pathlib import Path
from zipfile import ZipFile
from artifacts import ROOT, JAR

def fixture(path):
    subprocess.run(['ffmpeg','-loglevel','error','-nostdin','-f','lavfi','-i',
        'anoisesrc=duration=300:sample_rate=48000:amplitude=0.03:seed=2321',
        '-ac','2','-threads','1','-c:a','aac','-b:a','288k','-movflags','+empty_moov+default_base_moof+dash',
        '-frag_duration','500000','-f','mp4',str(path)],check=True)

def prepare(folder):
    classes=folder/'classes'
    mods=folder/'mods'
    mods.mkdir()
    cp=(ROOT/'client/build/test-runtime.txt').read_text().split(os.pathsep)
    src=ROOT/'tools/dsp'
    subprocess.run(['javac','-proc:none','-d',classes,'-cp',os.pathsep.join([str(ROOT/'client/build/classes/java/main'),
        str(ROOT/'server/build/classes/java/main'),*cp]),src/'MediaBenchmark.java',src/'MediaEntry.java'],check=True)
    with ZipFile(mods/'media-bench.jar','w') as jar:
        jar.writestr('fabric.mod.json',json.dumps(dict(schemaVersion=1,id='cloudvinyl_media_bench',version='1.0',
            environment='client',entrypoints={'preLaunch':['dev.limao.cloudvinyl.client.MediaEntry']})))
        for f in classes.rglob('*.class'): jar.write(f,f.relative_to(classes))
    api,=[Path(f) for f in cp if Path(f).name.startswith('fabric-api-0.')]
    shutil.copyfile(api,mods/api.name)
    game=Path(os.getenv('GRADLE_USER_HOME',Path.home()/'.gradle'))/'caches/fabric-loom/26.2/minecraft-client.jar'
    assert game.is_file()
    skip=('/net.fabricmc.fabric-api/','/jlayer/','/jaad/','/jflac-codec/','/minecraftMaven/',
          '/mixinextras-fabric/','/dev-launch-injector/','/junit/')
    paths=[e for e in cp if not any(s in e.replace('\\','/') for s in skip)]
    return ['java','-Xmx512m','-XX:ActiveProcessorCount=4','-Dfabric.gameJarPath='+str(game),
        '-Dcloudvinyl.mediaBench=true','-Djava.awt.headless=true','--enable-native-access=ALL-UNNAMED',
        '-cp',os.pathsep.join([*paths,str(game)])]

def run(folder,cmd,jar,warmup,runs,current,seek):
    shutil.copyfile(jar,folder/'mods/cloudvinyl.jar')
    env=dict(os.environ)
    if env.pop('CV_SAMPLE_M4A',None) and not seek:
        env['CV_SAMPLE_M4A']='local.m4a'
    args=cmd+[f'-Dwarmup={warmup}',f'-Druns={runs}',f'-Dseek={str(seek).lower()}',
        f'-Dcloudvinyl.checkBooks={str(current).lower()}','net.fabricmc.loader.impl.launch.knot.KnotClient',
        '--version','26.2','--gameDir',str(folder),'--accessToken','0','--username','VinylTest']
    proc=subprocess.run(args,cwd=folder,env=env,text=True,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=600)
    if proc.returncode or 'CV_MEDIA_DONE' not in proc.stdout:
        if 'CV_SAMPLE_M4A' not in env: print(proc.stdout[-2500:])
        raise RuntimeError('Fabric media benchmark did not complete')
    books=re.search(r'CV_AAC_BOOKS (\d+)',proc.stdout)
    lines=re.findall(r'^(?:source,iteration|generated,\d+|private,\d+),.*$',proc.stdout,re.MULTILINE)
    rows=list(csv.DictReader(io.StringIO('\n'.join(lines))))
    assert len(rows)==runs*(1 if seek else 6 if 'CV_SAMPLE_M4A' in env else 3)
    return rows,int(books[1]) if books else 0

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--prefix',default='audio6')
    p.add_argument('--baseline',type=Path,help='Optional local test5 client for comparison')
    p.add_argument('--warmup',type=int,default=2)
    p.add_argument('--runs',type=int,default=5)
    o=p.parse_args()
    assert re.fullmatch('[A-Za-z0-9_-]+',o.prefix) and 0<=o.warmup<20 and 1<=o.runs<=50
    work=ROOT/'.work'
    work.mkdir(exist_ok=True)
    out=work/(o.prefix+'media.json')
    if out.exists(): raise FileExistsError('Choose a fresh test prefix')
    report=dict(sha256=sha256(JAR.read_bytes()).hexdigest(),warmup=o.warmup,runs=o.runs,measurements={},checks=[])
    with tempfile.TemporaryDirectory(prefix='cloudvinyl-media-') as d:
        folder=Path(d)
        cmd=prepare(folder)
        fixture(folder/'fragmented.m4a')
        if os.getenv('CV_SAMPLE_M4A'):
            with open(os.environ['CV_SAMPLE_M4A'],'rb') as src,(folder/'local.m4a').open('xb') as dest:
                assert 32<=os.fstat(src.fileno()).st_size<=128*1024*1024
                shutil.copyfileobj(src,dest)
        hashes={}
        for key,path in [('baseline',o.baseline),('current',JAR)]:
            if not path: continue
            print('Running',key,flush=True)
            rows,books=run(folder,cmd,path,o.warmup,o.runs,key=='current',False)
            seeks,_=run(folder,cmd,path,o.warmup,o.runs,key=='current',True)
            rows+=seeks
            summary={}
            for r in rows:
                name=r['source']+'_'+r['operation']
                if name not in summary:
                    group=[s for s in rows if s['source']+'_'+s['operation']==name]
                    assert len(group)==o.runs
                    summary[name]={f:statistics.median(float(s[f]) for s in group)
                                   for f in ('cpu_ms','alloc_MiB','elapsed_ms')}
                    print(key,name,summary[name],flush=True)
                if r['generated_crc32']!='-':
                    assert r['source']=='generated'
                    assert hashes.setdefault(name,r['generated_crc32'])==r['generated_crc32']
            report['measurements'][key]=dict(sha256=sha256(path.read_bytes()).hexdigest(),books=books,
                                             runs=rows,summary=summary)
        assert set(hashes)=={'generated_preview','generated_mono'}
        report['checks'].append('Synthetic stereo and mono PCM checksums match across all measured decodes')
        report['checks'].append('The client JAR used the AAC table index under Fabric Loader')
    out.write_text(json.dumps(report,indent=2)+'\n')

if __name__=='__main__': main()
