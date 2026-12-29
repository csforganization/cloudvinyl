"""Optional Linux developer check for the real guest binaries. No guest JVM is implied."""
import argparse,json,os,shutil,subprocess,tempfile
from pathlib import Path
from zipfile import ZipFile
from qa import ROOT,WORK,JAR,digest
from build_native import TARGETS,headers,compile_obj,filename,call,build
DSP=ROOT/'tools/dsp'

def main():
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--prefix',required=True)
    ap.add_argument('--qemu-arm',type=Path)
    ap.add_argument('--qemu-x86',type=Path)
    ap.add_argument('--ld-arm',type=Path,help='Path to ld-linux-aarch64.so.1')
    ap.add_argument('--ld-x86',type=Path,help='Baseline i686 dynamic loader without AVX/BMI requirements')
    ap.add_argument('--wine',action='store_true',help='Use an isolated QA prefix inside .work')
    o=ap.parse_args()
    checks={}
    WORK.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=WORK) as tmp:
        d=Path(tmp)
        headers(d)
        call('javac','--release','25','-cp',JAR,'-d',d,DSP/'NativeVectors.java')
        with (d/'vectors.h').open('w') as data:
            subprocess.run(['java','-cp',str(d)+os.pathsep+str(JAR),'dev.limao.cloudvinyl.client.NativeVectors'],
                    check=True,stdout=data)
        winehome=WORK/'native-check-wine'
        env=dict(os.environ,HOME=str(winehome),WINEPREFIX=str(winehome/'prefix'),WINEDEBUG='-all',
                 WINEDLLOVERRIDES='mscoree,mshtml,winemenubuilder.exe,winedbg.exe=d')
        def guest(key,lib,baseline=False):
            obj=d/(key+'.obj')
            program=d/(key+'.exe')
            compile_obj(key,d,DSP/'cross.c',obj,['-DBASELINE'] if baseline else [])
            if key.startswith('windows'):
                # Use the linker's exact import library, including 32-bit
                # stdcall decoration. Run the DLL extracted from the JAR.
                stage=d/'staging'
                stage.mkdir(exist_ok=True)
                headers(stage)
                assert build(key,stage).read_bytes()==lib.read_bytes()
                implib=stage/(key+'.lib')
                call('lld-link','/nodefaultlib','/subsystem:console','/entry:start','/out:'+str(program),obj,implib)
                winehome.mkdir(exist_ok=True)
                cmd=['wine',str(program)]
                method='Wine'
            else:
                loader={'linux-x86_64':'/lib64/ld-linux-x86-64.so.2','linux-x86':'/lib/ld-linux.so.2'}.get(key)
                cmd=[]
                method='Linux'
                if loader is None:
                    loader=str(o.ld_arm.resolve())
                    cmd=[str(o.qemu_arm.resolve())]
                    method='QEMU AArch64 with Linux loader'
                if baseline:
                    if o.ld_x86:loader=str(o.ld_x86.resolve())
                    cmd=[str(o.qemu_x86.resolve()),'-cpu','core2duo']
                    method='QEMU i386 SSE2 without AVX'
                call('ld.lld','-pie','-e','_start','--dynamic-linker',loader,'-o',program,obj,lib)
                cmd.extend([loader,'--library-path',str(d),str(program)])
            result=subprocess.run(cmd,cwd=d,env=env if key.startswith('windows') else None,timeout=60)
            if result.returncode!=73:
                raise AssertionError(f'{key} failed, result {result.returncode} (expected explicit success code 73)')
            item=key+('-sse2' if baseline else '')
            checks[item]=dict(method=method,librarySha256=digest(lib),matchingSamples=65536)
            print('PASS',item,method,'65536 samples')
        with ZipFile(JAR) as jar:
            for key in TARGETS:
                if key.startswith('macos') or (key.startswith('windows') and not o.wine):continue
                if 'arm64' in key and not (o.qemu_arm and o.ld_arm):continue
                lib=d/filename(key)
                lib.write_bytes(jar.read('dev/limao/cloudvinyl/natives/'+lib.name))
                guest(key,lib)
                if key=='linux-x86' and o.qemu_x86:guest(key,lib,True)
    report=dict(result='pass',sha256=digest(JAR),checks=checks,
        method='Real libraries extracted from client JAR. Local JNI table stub, direct PCM comparison with Java 25. No guest Minecraft or Android runtime.')
    (WORK/(o.prefix+'cross.json')).write_text(json.dumps(report,indent=2)+'\n')
if __name__=='__main__':main()
