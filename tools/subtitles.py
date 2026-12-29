"""Probe vanilla SubtitleOverlay in a client attached to a real loopback server."""
import json, re, shutil, time
from collections import Counter
from qa import SERVER_JAR, JAR, WORK, Instance, digest, fresh
from multiplayer import options, profile

def run(o):
    name=o.prefix+'subs'
    root=fresh(name)
    fresh(name+'client')
    shutil.copyfile(o.eula_file,root/'eula.txt')
    assert 'eula=true' in (root/'eula.txt').read_text().splitlines()
    ops=[profile('VinylTest',2)]
    if o.owner:ops.append(profile(o.owner,4))
    (root/'ops.json').write_text(json.dumps(ops,ensure_ascii=False,indent=2)+'\n')
    args=['--fixture','--stage','duo']
    checks=[]
    snapshots={}
    def ok(text):print('PASS',text,flush=True);checks.append(text)
    with Instance(name,'server',*args,port=o.port) as s:
        s.ready()
        with Instance(name+'client','client',*args,'--connect','--height','960',port=o.port) as c:
            c.ready(True)
            def active(n):
                return c.check('screen','active='+str(n)+(' mixed=[1-9]' if n else ' mixed=0'),timeout=12)
            def expect(n,shown=True,content='',key=None):
                flag=str(shown).lower()
                target=r'captions enabled='+flag+' listening='+flag+' rows='+str(n)+' visible='+str(n)
                text=c.check('captions',r'(?s)'+content+r'.*'+target,timeout=7)
                if key:snapshots[key]=text
                return text
            def counts():
                return dict(Counter(re.findall(r'CV_TEST HTTP /signal/(\d+) 200',c.read())))
            def stand(x,yaw=0):
                s.console('tp VinylTest '+str(x)+' -60 1.5 '+str(yaw)+' 0')
                time.sleep(.45)
            c.do('focus','clear','mouse 10 10')
            s.console('gamerule send_command_feedback false')
            s.console('time set day')
            s.console('weather clear')
            stand(-.5)
            s.do('bank 0:1 6:1')
            active(2)
            expect(0,False)
            assert counts()=={'900001':1}
            c.do('soundoptions','togglecaptions','wait 0.3','mouse 10 10')
            c.shot('vanilla-captions',9)
            c.do('close')
            a='唱片机播放：松林夜航 · 青苔电台'
            b='唱片机播放：琥珀色车站 · WINDMILL'
            expect(1,True,a+r' instances=2 range=64\.0 closest=-2\.5 arrow=>','sameSong')
            ok('the actual vanilla option enables subtitles mid-track; one native caption row, two source positions')
            c.do('lifetime 0.5')
            time.sleep(3.6)
            expect(1,True,a+r' instances=2 range=64\.0 closest=-2\.5 arrow=>')
            stand(-.5,180)
            expect(1,True,a+r'.*closest=-2\.5 arrow=<','rotated')
            stand(1.5)
            expect(1,True,a+r'.*closest=3\.5 arrow=<','switched')
            s.do('bank 6:0')
            active(1)
            expect(1,True,a+r' instances=1 range=64\.0 closest=-2\.5 arrow=>','partialEject')
            ok('short notification lifetime, rotation and closest position update; removing a nearer copy transfers the arrow')
            c.do('lifetime 10')
            s.do('bank 6:2')
            active(2)
            both=expect(2,True,b,'differentSongs')
            assert a in both and 'closest=3.5 arrow=<' in both and 'closest=-2.5 arrow=>' in both
            time.sleep(2.8)
            c.shot('captions-stereo')
            c.do('chime')
            s.do('bank 0:0')
            active(1)
            other=expect(1,True,b,'otherSounds')
            assert 'vanilla=' in other and 'other=0' not in other,other
            assert a not in other
            c.shot('captions-vanilla',.2)
            ok('mixed songs get distinct rows; other vanilla captions survive CloudVinyl cleanup at 10x lifetime')
            c.do('subtitles false')
            expect(0,False)
            c.do('subtitles true')
            expect(1,True,b)
            c.do('pausegame')
            c.check('screen','PauseScreen')
            one=c.check('clocks',r'paused=false integrated=false frozen=false tracked=1 voices=1')
            time.sleep(1.1)
            two=c.do('clocks')
            c.do('clear')
            assert 'state=playing' in one and 'state=playing' in two
            assert int(re.search(r'pos=(\d+)',two)[1])-int(re.search(r'pos=(\d+)',one)[1])>=850
            assert counts()=={'900001':1,'900002':1}
            ok('multiplayer Esc leaves the native channel playing; toggling subtitles sends no new requests')
            c.do('command cloudvinyl')
            c.check('songs','selection=900001')
            c.do('tap preview')
            c.check('screen','playing=true buffer=false',timeout=10)
            expect(2,True,r'正在试听：松林夜航 · 青苔电台 instances=1 range=Infinity closest=1\.5 arrow=-','preview')
            c.do('tap preview')
            expect(1,True,b)
            c.do('close')
            ok('the private preview has its own non-directional caption which clears immediately on pause')
            c.do('records 0')
            active(0)
            expect(1,True,b)
            s.do('bank 6:0')
            expect(0)
            prior=counts()
            c.do('scale 4')
            s.do('longtitle')
            long=expect(1,True,r'雾岛.*… · 松鼠.*…','muted')
            assert int(re.search(r'width=(\d+)',long)[1])<=160,long
            active(0)
            c.shot('captions-compact')
            s.console('item replace entity VinylTest weapon.mainhand from block 0 -60 2 container.0')
            msg=c.check('captionWidth',r'selected=雾岛.*… width=[1-9]',timeout=5)
            width,raw,limit=map(int,re.search(r'width=(\d+) raw=(\d+) limit=(\d+)',msg).groups())
            assert 140<width<=limit<raw and raw>800,msg
            snapshots['hotbar']=msg
            c.shot('captions-item',.15)
            s.console('clear VinylTest cloudvinyl:record')
            ok('160 character title fits the compact HUD, with original stack name intact')
            assert counts()==prior and '/signal/900003' not in c.read()
            c.do('menu','tap listen','close')
            expect(0)
            c.do('menu','tap listen','close')
            expect(1)
            s.do('eject')
            expect(0)
            assert counts()==prior
            ok('muted records keep captions with zero extra streams; compact long titles fit and the listen toggle suppresses them')
            c.do('scale 2','records 1','lifetime 1')
            stand(1.5)
            s.console('kill @e[type=minecraft:item,x=1,y=-60,z=2,distance=..10]')
            s.console('clear VinylTest cloudvinyl:record')
            s.do('display')
            active(2)
            expect(2,True,b)
            s.console('tp VinylTest 1.5 -60 -1.5 0 16')
            time.sleep(3.5)
            c.shot('captions-booth')
            s.console('tp VinylTest 80.5 -60 1.5')
            active(0)
            expect(0)
            stand(1.5)
            active(2)
            expect(2)
            before=counts()
            # The generated caves below the roof vary with the world seed. Use the flat bedrock roof.
            s.console('execute in minecraft:the_nether run tp VinylTest 0.5 128 0.5')
            active(0)
            expect(0)
            s.console('execute in minecraft:overworld run tp VinylTest 1.5 -60 1.5')
            active(2)
            expect(2)
            s.do('roundtrip')
            c.do('wait 2.3')
            active(2)
            expect(2,True,a,'fastReturn')
            assert counts()==before,(before,counts())
            ok('a same-tick dimension round trip receives full descriptors while reusing both open responses')
            c.do('leave')
            c.check('screen','TitleScreen')
            c.check('captions',r'rows=0 visible=0')
            ok('leaving 64 blocks, dimension transfer and disconnect all retire the correct native rows')
            assert 'CV_TEST HTTP' not in s.read()
            requests=counts()
            assert sum(requests.values())==c.read().count('CV_TEST HTTP /api/song/enhance/player/url 200')
    report=dict(instance=name,checks=checks,samples=snapshots,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),requests=requests,result='pass')
    (WORK/(name+'.json')).write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
    print('PASS',name)

if __name__=='__main__':run(options())
