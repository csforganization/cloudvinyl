"""Shared process control for disposable, loopback-only Minecraft integration checks."""
import hashlib, os, re, sys, subprocess, time
from pathlib import Path
from control import request
from artifacts import ROOT,JAR,SERVER_JAR
WORK=ROOT/'.work'

def digest(f):
    return hashlib.sha256(f.read_bytes()).hexdigest()

def fresh(prefix):
    if not re.fullmatch('[a-zA-Z0-9_-]+',prefix): raise ValueError('Invalid test name')
    (WORK/prefix).mkdir(parents=True,exist_ok=False)
    return WORK/prefix

class Instance:
    def __init__(self,name,kind,*args,port=None):
        self.name=name
        # Large packs may still be stitching resource atlases after three minutes on software GL.
        self.startup_timeout = 420 if '--pack' in args else 180
        self.kind=kind
        self.trial=Path(args[args.index('--trial-jar')+1]) if '--trial-jar' in args else None
        self.d=WORK/name
        self.log=WORK/(name+'.log')
        options=[] if port is None else ['--port',str(port)]
        with self.log.open('w') as output:
            self.proc=subprocess.Popen([sys.executable,str(ROOT/'tools/launch.py'),kind,name,*args,*options],
                                       cwd=ROOT,stdin=subprocess.PIPE,stdout=output,stderr=subprocess.STDOUT,text=True)
    def read(self):
        return self.log.read_text(errors='replace')
    def wait(self,pattern,timeout=180):
        end=time.monotonic()+timeout
        while time.monotonic()<end:
            if re.search(pattern,self.read()): return self
            if self.proc.poll()!=None: break
            time.sleep(.20)
        raise RuntimeError(self.name+' waiting for '+pattern+'\n'+self.read()[-1400:])
    def ready(self,world=False):
        if self.kind=='server':
            self.wait(r'Done \(', timeout=self.startup_timeout)
        else:
            self.wait(r'CV_TEST screen none world=true loaded=true' if world else r'CV_TEST screen \S+ world=false loaded=true', timeout=self.startup_timeout)
            self.check('overlay','overlay=null',timeout=45)
        active,other=(SERVER_JAR,JAR) if self.kind=='server' else (JAR,SERVER_JAR)
        if self.trial is not None:
            assert not (self.d/'mods'/active.name).exists()
            active=self.trial
        assert digest(self.d/'mods'/active.name)==digest(active)
        assert not (self.d/'mods'/other.name).exists(), 'mixed distribution'
        return self
    def do(self,*cmds):
        for cmd in cmds:
            msg=request(self.name,cmd,seconds=15)
        return msg
    def continue_pack_announcements(self):
        """Read MossyLib notices before a pack's first world connection."""
        for _ in range(3):
            screen = self.do('screen').partition(' ')[0]
            if screen.partition('@')[0] != 'state=net.lopymine.mossylib.announcement.AnnouncementScreen':
                return
            # MossyLib starts its timer on pointer movement between rendered
            # frames. Inventory Particles requests up to ten seconds.
            self.do('focus', 'mouse 8 8', 'wait .5', 'mouse 40 40', 'wait 12')
            current = self.do('screen')
            if current.partition(' ')[0] != screen:
                continue
            size = re.search(r'\bsize=(\d+)x(\d+)\b', current)
            assert size, current
            width, height = map(int, size.groups())
            # Continue is centred 20 GUI pixels above the panel's lower edge.
            self.do(f'click {width//2} {height-int(height/4.5)-20}', 'wait .5')
    def check(self,command,expected,timeout=5):
        end=time.monotonic()+timeout
        while True:
            msg=self.do(command)
            if re.search(expected,msg): return msg
            if time.monotonic()>end: raise AssertionError(self.name+' missing '+expected+' in '+msg)
            time.sleep(.25)
    def console(self,command):
        assert self.kind=='server'
        self.proc.stdin.write(command+'\n');self.proc.stdin.flush()
        time.sleep(.20)
    def shot(self,filename,delay=.55):
        time.sleep(delay)
        self.do('shot '+filename)
        self.wait('CV_TEST shot .*'+re.escape(filename)+r'\.png',timeout=12)
    def close(self):
        if self.proc.poll()==None:
            try:
                if self.kind=='server': self.console('stop')
                else: self.do('quit')
                self.proc.wait(timeout=100)
            except Exception:
                if self.proc.poll()==None:
                    self.proc.terminate()
                    self.proc.wait(timeout=30)
                raise
        assert self.proc.returncode==0, self.read()[-800:]
        text=self.read()
        for error in ('CV_FAIL','Failed to close texture cloudvinyl:', 'JEI 典藏列表更新失败',
                      'failed to load plugin: cloudvinyl:collection'):
            assert error not in text, self.name+': '+error
    def __enter__(self):
        return self
    def __exit__(self,*_):
        self.close()
