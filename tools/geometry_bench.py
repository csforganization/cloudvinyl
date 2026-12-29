"""Optional hardware comparison and a deterministic Java voxel/scheduling benchmark."""
import argparse,json,os,platform,subprocess,tempfile
from pathlib import Path
from qa import ROOT,WORK,JAR,digest
from artifacts import PROBE
if __name__=='__main__':
    ap=argparse.ArgumentParser()
    ap.add_argument('--gpu',action='store_true',help='compare first-hit CPU/OpenCL, requires a GPU and libOpenCL')
    ap.add_argument('--prefix',required=True)
    args=ap.parse_args()
    report=dict(sha256=digest(JAR),testSha256=digest(PROBE),result='pass',system=platform.system()+' '+platform.machine(),
        method='Packed 64x32x64 synthetic volume. First-hit rays only. GPU wall time includes returning cell indices to host. Scheduler uses thread CPU time without Minecraft or PCM.')
    with tempfile.TemporaryDirectory(dir=WORK) as tmp:
        if args.gpu:
            exe=Path(tmp)/'compare'
            subprocess.run(['cc','-O3','-march=native','-ffp-contract=off',ROOT/'tools/dsp/voxel_compare.c','-lOpenCL','-o',exe],check=True)
            report['hardware']=json.loads(subprocess.check_output([exe],cwd=tmp))
        cp=os.pathsep.join((str(JAR),str(PROBE),(ROOT/'client/build/test-runtime.txt').read_text().strip()))
        report['java']=json.loads(subprocess.check_output(['java','-Xmx160M','-cp',cp,'dev.limao.cloudvinyl.client.GeometryBenchmark']))
    assert len(report['java']['scheduler'])==8
    print(json.dumps(report,indent=2))
    (WORK/(args.prefix+'geometry.json')).write_text(json.dumps(report,indent=2)+'\n')
