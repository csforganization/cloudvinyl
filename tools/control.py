"""Send a command to the CloudVinyl test-only in-game probe running locally."""
import sys, time, os, re
from pathlib import Path
root=Path(__file__).resolve().parents[1]/'.work'
def request(name,cmd,seconds=10):
    assert re.fullmatch('[A-Za-z0-9_-]+',name)
    p=root/name/'cv.request'
    log=root/(name+'.log')
    if cmd.startswith('wait '):
        time.sleep(float(cmd[5:]));return ''
    with log.open(errors="replace") as fh:
        fh.seek(0,2)
        q=p.with_suffix('.tmp')
        q.write_text(cmd)
        q.replace(p)
        buf=''
        end=time.monotonic()+seconds
        while time.monotonic()<end:
            buf+=fh.read()
            if 'CV_FAIL' in buf or 'CV_TEST DONE '+cmd in buf:break
            time.sleep(.05)
        if 'CV_FAIL' in buf or 'CV_TEST DONE '+cmd not in buf:
            print(buf[-2000:]);raise ValueError(name+': '+cmd)
        msg='\n'.join(l.split('CV_TEST ')[-1] for l in buf.splitlines() if 'CV_TEST ' in l and 'CV_TEST DO' not in l)
        if msg: print(name,msg,flush=True)
        time.sleep(.18 if cmd.startswith('shot') else .10)
        return msg
if __name__=='__main__':
    for cmd in sys.argv[2:]:request(sys.argv[1],cmd)
