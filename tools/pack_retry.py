"""Run CloudVinyl recovery with the local pack's mods, a fresh game directory and synthetic audio only."""
from pathlib import Path
import json,re,shutil,time
from artifacts import PROBE
from ceiling import heads,spread
from multiplayer import options,profile
from qa import Instance,JAR,SERVER_JAR,WORK,digest,fresh
from renditions import http,signals

o=options()
name=o.prefix+'packretry'
root,ear=fresh(name),fresh(name+'ear')
assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
shutil.copyfile(o.eula_file,root/'eula.txt')
(root/'ops.json').write_text(json.dumps([profile('VinylTest',2)])+'\n')
sample=signals(root)
for f in sample.iterdir(): (ear/f.name).hardlink_to(f)
out=dict(instance=name,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),checks=[],snapshots={},fixture='isolated modpack, synthetic audio via loopback')
args=['--fixture','--stage','duo','--pack']
def ok(text):
    print('PASS',text,flush=True)
    out['checks'].append(text)
def fault(song,mode): (ear/f'fault-{900000+song}-{mode}').touch()
def band(song,xs,mixed=False):
    def spec(x):
        role='master' if x==0 else 'follow'
        edition='s' if mixed and x%2 else 'c'
        return f'{x}:-60:2:{song}:{edition}:{song}:120000:{role}'
    s.do('array '+' '.join(map(spec,xs)))
def clear(xs):
    s.do('array '+' '.join(f'{x}:-60:2' for x in xs))
    c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0 failed=0')
def observe(label,n,feeds=1):
    state=c.check('mix',f'tracked={n} ready=7 channels=7 feeds={feeds} windows={feeds} pool=1 failed=0',timeout=14)
    time.sleep(.7)
    rows=[heads(c) for _ in range(3)]
    assert all(len(r)==7 for r in rows)
    skew=max(map(spread,rows))
    assert skew<1 and min(v['sample']*1000/v['rate'] for v in rows[0].values())>1000,(label,skew,rows)
    out['snapshots'][label]=dict(heads=rows,maxSpreadMs=skew,mix=state,requests=http(c))
    return {x:v['cursor'] for x,v in rows[-1].items()}
with Instance(name,'server',*args,port=o.port).ready() as s,Instance(ear.name,'client',*args,'--connect','--directional',port=o.port) as c:
    c.ready()
    for _ in range(3):
        if 'AnnouncementScreen' not in c.do('screen'):break
        c.do('wait 7','click 320 292','wait .5')
    c.ready(True)
    out['packMods']=len(list((ear/'mods').glob('*.jar')))-2
    out['mods']=dict(re.findall(r'- (jade|dynamic_fps|zstdnet|sounds|meshelium|sodium|fabric-api|modmenu) (\S+)',c.read()))
    c.do('focus','clear','wait .6','slot 2')
    for _ in range(3):
        if 'MesheliumPopupScreen' not in c.do('screen'):break
        c.do('press 256','wait .7')
    c.check('window','focused=true .*paused=false screen=none',timeout=12)
    # Keep animals in the disposable flat world from nudging the player off the master.
    s.console('gamerule spawn_mobs false\nkill @e[type=!minecraft:player,x=0,y=-60,z=0,distance=..80]')
    for cmd in ('gamerule send_command_feedback false','time set noon','weather clear','tp VinylTest .5 -60 .5 0 36'):s.console(cmd)
    time.sleep(2)
    fault(1,'media')
    bank=range(-15,17)
    band(1,bank)
    before=observe('full',32)
    assert http(c)['/signal/900001']==2
    c.shot('retry-pack')
    ok('Full pack, 32 tuned discs recover via one media retry and share one decoder')
    c.do('losevoice 900001 empty')
    c.wait('CV_TEST empty native voice')
    time.sleep(.7)
    after=observe('zero',32)
    assert len(set(before.values())&set(after.values()))==6 and http(c)['/signal/900001']==2
    ok('One local channel rebuild, no second retry or neighbouring channel loss')
    clear(bank)
    xs=range(-3,4)
    fault(26,'highgrant')
    band(26,xs,True)
    observe('mix',7,2)
    assert http(c)['/signal/900026/low.m4a']==1 and http(c)['/signal/900026/high.mp3']==1
    ok('Standard and collector voices recover independently with only one request per file')
    clear(xs)
    s.console('tp VinylTest .5 -60 .5 0 36')
    band(11,xs)
    out['jade']=c.check('jade',r'jade box=0 .*503.*秒后自动重试',timeout=8)
    time.sleep(1.25)
    c.check('jade',r'jade box=0 .*503.*秒后自动重试',timeout=3)
    c.shot('retry-pack-jade',.12)
    s.do('array 0:-60:2')
    c.check('mix','tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0 failed=0')
    initial=http(c)
    time.sleep(2.5)
    assert initial==http(c) and 'CV_TEST HTTP' not in s.read()
    out['requests']=initial
    ok('Jade exposes the actual fault, ejecting the master cancels retries')
    clear(xs)
    c.do('clear','leave')
    c.check('session','connected=false .*audio=0 preview=false')
    s.wait('VinylTest left the game',timeout=15)
    c.do('wait 2','retirebaritone')
    ok('Disconnected, no audio or preview retained, isolated pack workers shut down')
out['result']='pass'
(WORK/(name+'.json')).write_text(json.dumps(out,ensure_ascii=False,indent=2)+'\n')
