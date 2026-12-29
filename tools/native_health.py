"""Run separate JVMs with and without permission to load the bundled processor."""
import argparse, json, os, platform, subprocess, tempfile
from pathlib import Path
from zipfile import ZipFile
from qa import ROOT, JAR, WORK, digest
from build_native import LIBS, TARGETS, filename, inspect

def main():
    ap=argparse.ArgumentParser()
    ap.add_argument('--prefix',required=True)
    prefix=ap.parse_args().prefix
    assert platform.system()=='Linux' and platform.machine()=='x86_64'
    result=dict(sha256=digest(JAR),libraries={},checks={},platform=platform.system()+' '+platform.machine())
    relative='dev/limao/cloudvinyl/natives/'
    with ZipFile(JAR) as jar:
        for key in TARGETS:
            lib=LIBS/filename(key)
            assert jar.read(relative+lib.name)==lib.read_bytes()
            result['libraries'][key]=inspect(key,lib)
    WORK.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=WORK) as tmp:
        d=Path(tmp)
        subprocess.run(['javac','--release','25','-cp',JAR,'-d',d,ROOT/'tools/dsp/NativeHealth.java'],check=True)
        shadow=d/relative/'linux-x86_64.so'
        shadow.parent.mkdir(parents=True)
        # Classpath resource shadowing only in this isolated VM. Neither
        # the production JAR nor the system-wide native path is modified.
        for mode in ('off','hardware','denied','unwritable','corrupt'):
            flags=[]
            if mode=='denied':flags+=['--illegal-native-access=deny']
            if mode=='unwritable':flags+=['-Djava.io.tmpdir='+str(d/'absent')]
            if mode=='corrupt':shadow.write_bytes(b'not a shared library')
            proc=subprocess.run(['java','-Xcheck:jni',*flags,'-cp',str(d)+os.pathsep+str(JAR),
                'dev.limao.cloudvinyl.client.NativeHealth',mode],cwd=d,check=True,capture_output=True,text=True)
            ok,backend=proc.stdout.strip().split()
            assert ok=='PASS'
            warnings=proc.stderr.count('原生混响不可用')
            assert warnings==int(mode not in ('off','hardware')),proc.stderr
            assert 'WARNING in native method' not in proc.stderr
            if mode in ('off','unwritable','corrupt'):assert 'java.lang.System::load' not in proc.stderr
            result['checks'][mode]=dict(backend=backend,warnings=warnings,identicalSamples=96000)
            print('PASS',mode,backend,warnings)
    result['result']='pass'
    (WORK/(prefix+'health.json')).write_text(json.dumps(result,indent=2)+'\n')
if __name__=='__main__':main()
