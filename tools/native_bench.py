"""Compare the actual client DSP with its shipped SIMD kernels and a scalar comparator. Linux x86-64 only."""
import argparse,json,os,platform,shutil,statistics,subprocess,tempfile
from pathlib import Path
from qa import ROOT,JAR,WORK,digest

def main():
    p=argparse.ArgumentParser()
    p.add_argument('--prefix',required=True)
    p.add_argument('--jar',type=Path,default=JAR)
    p.add_argument('--repeats',type=int,default=3)
    args=p.parse_args()
    flags=Path('/proc/cpuinfo').read_text() if platform.system()=='Linux' else ''
    if platform.machine()!='x86_64' or ' avx2 ' not in flags:
        p.error('The optional SIMD experiment requires a Linux x86-64 development machine with AVX2')
    assert args.repeats>0
    jdk=Path(shutil.which('javac')).resolve().parents[1]
    cxx=os.environ.get('CXX','g++')
    source=ROOT/'tools/dsp'
    jar=args.jar.resolve()
    cpu=next(l.split(':',1)[1].strip() for l in flags.splitlines() if l.startswith('model name'))
    opts=['-std=c++20','-O3','-ffp-contract=off','-fno-tree-vectorize','-fno-tree-slp-vectorize','-fPIC','-shared']
    def read(*cmd):
        return subprocess.check_output(cmd,text=True).strip()
    def command(*cmd):
        subprocess.run(cmd,check=True)
    records=[]
    WORK.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=WORK) as tmp:
        lib=Path(tmp)/'comparison.so'
        command(cxx,*opts,'-I'+str(jdk/'include'),'-I'+str(jdk/'include/linux'),source/'room.cpp','-o',lib)
        command(jdk/'bin/javac','--release','25','-cp',jar,'-d',tmp,source/'NativeComparison.java')
        for _ in range(args.repeats):
            raw=read(jdk/'bin/java','--enable-native-access=ALL-UNNAMED','-Xmx200M','-cp',
                     str(jar)+os.pathsep+tmp,'dev.limao.cloudvinyl.client.NativeComparison',lib)
            info=json.loads(raw)
            records.append(info['runs'])
            print('measured',len(records),'of',args.repeats,flush=True)
    result=dict(sha256=digest(jar),platform=platform.system()+' '+platform.machine(),cpu=cpu,
                shipped=['sse2','avx2'],scalarCompiler=read(cxx,'--version').splitlines()[0],scalarFlags=opts,jdk=read(jdk/'bin/java','--version').splitlines()[0],
                method='one sixth second PCM buffers, calling-thread CPU time including copy and JNI. Synthetic noise. Rotating order, median across JVMs.',
                repeats=args.repeats,iterations=info['iterations'],warmup=info['warmup'],runs=[])
    for group in zip(*records,strict=True):
        sample={k:group[0][k] for k in ['hz','voices','moving']}
        sample['checked']=sum(row['checked'] for row in group)
        for method in ('java','scalar','sse2','avx2'):
            part=[row[method] for row in group]
            sample[method]={k:statistics.median(row[k] for row in part) for k in ['medianMs','p95Ms','oneCorePercent']}
            sample[method].update(maxError=max(r['maxError'] for r in part),different=sum(r['different'] for r in part),
                                  trialsMs=[r['medianMs'] for r in part])
            sample[method]['speedup']=round(sample['java']['medianMs']/sample[method]['medianMs'],3)
        result['runs'].append(sample)
        print(sample['hz'],sample['voices'],sample['moving'],*(f"{m} {sample[m]['medianMs']:.3f}ms x{sample[m]['speedup']} err={sample[m]['maxError']}" for m in ('java','scalar','sse2','avx2')),flush=True)
    result['result']='pass' if all(r[m]['maxError']==0 for r in result['runs'] for m in ('scalar','sse2','avx2')) else 'mismatch'
    (WORK/(args.prefix+'native.json')).write_text(json.dumps(result,indent=2)+'\n')
    assert result['result']=='pass'
if __name__=='__main__':main()
