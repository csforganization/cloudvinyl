"""Repeatable production JAR verification on a loopback dedicated server with two clients.

Use a private Xvfb display. Run only in a fresh .work directory, offline UUIDs are
created from the test usernames. No copy of the user's accounts or saves is used.
"""
from qa import SERVER_JAR, ROOT, WORK, JAR, Instance, digest, fresh
import argparse, hashlib, json, os, re, shutil, time, uuid

def profile(name,level):
    raw=hashlib.md5(('OfflinePlayer:'+name).encode()).digest()
    return dict(uuid=str(uuid.UUID(bytes=raw,version=3)),name=name,level=level,bypassesPlayerLimit=False)

def extra_operators(owner):
    """Only add a named player to an isolated test world when --owner was supplied."""
    return [profile(owner, 4)] if owner else []

def options():
    p=argparse.ArgumentParser()
    p.add_argument('--prefix',required=True)
    p.add_argument('--port',default=25862,type=int)
    p.add_argument('--owner',help='optional additional offline OP for this isolated world')
    p.add_argument('--eula-file',help='existing EULA consent for the test environment')
    p.add_argument('--basic',action='store_true',help='unmodified dedicated server without optional mods or probes')
    p.add_argument('--directional',action='store_true',help='enable the vanilla directional audio option in spatial.py')
    p.add_argument('--local',action='store_true',help='read the generated test signal directly instead of via loopback HTTP')
    return p.parse_args()

def run(opt):
    if opt.eula_file:
        accepted=open(opt.eula_file).read()
        assert 'eula=true' in accepted.splitlines()
    else:
        assert os.getenv('CV_ACCEPT_EULA')=='true', 'Existing test EULA consent is required'
    name=opt.prefix+'ds'
    d=fresh(name)
    if opt.eula_file:shutil.copyfile(opt.eula_file,d/'eula.txt')
    ops=[profile('VinylTest',2), *extra_operators(opt.owner)]
    (d/'ops.json').write_text(json.dumps(ops,indent=2)+'\n')
    data=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),instance=name,checks=[])
    def passed(what):
        data['checks'].append(what)
        print('PASS',what,flush=True)
    def config():
        return json.loads((d/'config/cloudvinyl/server.json').read_text())
    def assertops():
        assert all(op in json.loads((d/'ops.json').read_text()) for op in ops)
    if opt.basic:
        with Instance(name,'server','--loader','0.19.3','--api','0.154.0',port=opt.port) as s:
            s.ready()
            assertops()
            assert len(list((d/'mods').glob('*.jar')))==2
            assert not config()['crafting'] and config()['engraving']
            s.console('cloudvinyl reload')
            s.wait('云胶配置已更新')
            passed('dedicated server, only CloudVinyl + Fabric API, default configuration and reload')
        return data
    common=['--fixture','--stage','local' if opt.local else 'duo','--ftb']
    def server():return Instance(name,'server',*common,port=opt.port).ready()
    with server() as s:
        assertops()
        s.do('ftb-save')
        assert 'PASS FTB saved' in s.read()
    s.log.replace(WORK/(name+'-save.log'))
    chapter=d/'config/ftbquests/quests/chapters/cloudvinyl_test.json5'
    assert 'cloudvinyl:collector' in chapter.read_text()
    passed('real FTB Quests save, clean dedicated server shutdown')
    a,b=opt.prefix+'lead',opt.prefix+'peer'
    fresh(a); fresh(b)
    def client(n,*args):return Instance(n,'client',*common,'--connect',*args,port=opt.port)
    with server() as s, client(a,'--menu','20.0.5') as lead, client(b,'--user','GuestTest') as peer:
        lead.ready(True); peer.ready(True)
        lead.check('screen','op=true')
        peer.check('screen','op=false')
        assertops()
        def inventory(who,blank,gold,ordinary):
            s.check('status',fr'inv {who} op=\w+ blank={blank} gold={gold} ordinary={ordinary}\b')
        def guest(blank=5,gold=0,ordinary=0):inventory('GuestTest',blank,gold,ordinary)
        def admin(blank=5,gold=1,ordinary=0):inventory('VinylTest',blank,gold,ordinary)
        def update(cmd):
            rev=config()['revision']
            lead.do('request '+cmd)
            peer.check('config','"revision":'+str(rev+1)+',')
            assert config()['revision']==rev+1
            time.sleep(.14)
        def active(c,k):
            return c.check('screen',r'active='+str(k)+(r' mixed=[1-9]' if k else r' mixed=0'),timeout=12)
        def near():
            s.console('tp GuestTest 1.5 -60 0.5 0 27')
        def far():
            s.console('tp GuestTest 110.5 -60 -0.5')
        def observe():
            s.console('tp VinylTest 1.5 -60 -0.5 0 24')
        def front(c):
            c.do('focus','wait 0.35','clear','wait 0.25')
        s.console('time set day')
        s.console('weather clear')
        observe();far()
        s.do('setup','ftb-claim')
        assert len(re.findall(r'CV_TEST PASS FTB (?:grant|eligibility|restored)',s.read()))==6
        admin();guest()
        passed('FTB reload, ordinary rejected without claim, collector claimed')
        front(peer)
        peer.do('key')
        peer.check('notice','需要 OP 等级 2')
        defaults=config()
        for action in ('give 900001','crafting 0','collect 900001','blankRecipe 0 ,,,diamond_block,,amethyst_block,,,',
                       'engraverRecipe 0 ,,,jukebox,emerald,,,redstone,','toggleRecipe -2','toggleRecipe -3',
                       'binderRecipe -2 diamond,,,,,,,,','channelRecipe -3 emerald,,,,,,,,'):
            peer.do('wait 0.21','request '+action,'wait 0.22')
            peer.check('notice','需要 OP 等级 2')
        time.sleep(.4)
        guest()
        assert config()==defaults and not config()['crafting'] and not config()['collection']
        peer.do('menu','mouse 10 10')
        peer.check('screen','SettingsScreen.*op=false')
        peer.shot('guest-settings')
        peer.do('close')
        passed('non-OP shortcut, grants, catalogue edits and both basic recipe actions denied on server')
        front(lead)
        lead.do('key')
        lead.check('screen','ShopScreen.*op=true')
        lead.do('close','menu','mouse 10 10')
        lead.check('screen','SettingsScreen.*op=true')
        lead.shot('personal')
        lead.do('tap admin')
        lead.check('screen','ShopScreen')
        lead.check('songs','selection=900001')
        lead.shot('admin')
        lead.do('tap give')
        admin(gold=2)
        passed('OP level 2 shortcut + Mod Menu + direct collector grant')
        s.do('play')
        active(lead,1)
        active(peer,0)
        passed('110 blocks out of range, one listener')
        def public_config():
            return json.loads(peer.do('config').split('config=',1)[1].splitlines()[0])
        update('blankRecipe 0 ,,,diamond_block,,amethyst_block,,,')
        assert config()['blankRecipe']!=defaults['blankRecipe'] and public_config()['blankRecipe']==defaults['blankRecipe']
        for cmd in ['collect 900001','collect 900002','collect 900003','natural 900001','natural 900004','crafting 0','deny 900007']:
            update(cmd)
        assert public_config()['blankRecipe']==config()['blankRecipe']
        update('engraverRecipe 0 ,,,jukebox,emerald,,,redstone,')
        assert config()['engraverRecipe']!=defaults['engraverRecipe'] and public_config()['engraverRecipe']==config()['engraverRecipe']
        data['basicRecipes']={k:public_config()[k] for k in ('blankRecipe','engraverRecipe')}
        passed('disabled pattern not disclosed, enable and active edits push both custom crafting patterns to non-OP')
        lead.do('command cloudvinyl give GuestTest 900002')
        guest(gold=1)
        assert len(config()['natural'])==2 and len(config()['collection'])==3
        public=public_config()
        assert not public['natural'] and not public['deny'] and len(public['collection'])==3
        passed('OP command, overlapping editions, separate admin / player views')
        lead.do('tab COLLECTION')
        lead.shot('collection')
        s.console('tp GuestTest 32.5 -60 2.5')
        active(peer,1)
        time.sleep(.7)
        def capture(c):
            c.do('audio')
            return c.read().split('CV_TEST DO audio')[-1]
        def sample(c):
            line=capture(c)
            match=re.search(r'sound pos=BlockPos\{x=0, y=-60, z=2\} elapsed=(\d+) epoch=(\d+) decoded=(\d+) start=(\d+) category=RECORDS channels=1 mode=LINEAR',line)
            assert match,line
            elapsed,epoch,decoded,start=map(int,match.groups())
            assert decoded>0
            return epoch-elapsed,start
        aa,ab=sample(lead)
        ba,bb=sample(peer)
        data.update(lateJoinMs=bb,clockSkewMs=abs(aa-ba))
        assert bb>1000 and abs(aa-ba)<1000,(aa,ba,bb)
        passed('32 blocks late join + synchronized playback')
        s.do('play 2')
        for c in (lead,peer):
            active(c,2)
            time.sleep(.4)
            line=capture(c)
            gains=[float(v) for v in re.findall(r'openal playing=true distance=64\.0 rolloff=1\.0 gain=([0-9.]+)',line)]
            assert gains==[1.,1.] and line.count(' gain=4.0')==2,line
            data.setdefault('mixedOpenALGain',{})[c.name]=gains
            assert 'location=[0.5, -59.5, 2.5]' in line and 'location=[3.5, -59.5, 2.5]' in line
        peer.do('records 0.5','wait 0.45')
        half=capture(peer)
        data['halfRecordsGain']=[float(v) for v in re.findall(r'openal playing=true distance=64\.0 rolloff=1\.0 gain=([0-9.]+)',half)]
        assert data['halfRecordsGain']==[.5,.5],half
        assert capture(lead).count('rolloff=1.0 gain=1.0')==2
        peer.do('records 1')
        lead.do('tap preview')
        lead.check('screen','playing=true buffer=false')
        assert 'audio active=2 preview=false' in capture(peer)
        audio=capture(lead)
        assert 'audio active=2 preview=true' in audio and 'preview channels=2' in audio
        lead.do('tap preview')
        passed('two discrete OpenAL sources per client, attenuation and local preview')
        peer.do('records 0')
        active(peer,0)
        active(lead,2)
        peer.do('records 1')
        active(peer,2)
        passed('vanilla record volume zero closes both streams locally, unmute resumes at next sync')
        s.console('tp GuestTest 66.5 -60 2.5')
        active(peer,1)
        assert 'location=[3.5, -59.5, 2.5]' in capture(peer)
        s.do('eject 2')
        active(peer,0); active(lead,1)
        s.do('break')
        active(lead,0)
        # Vanilla ejects a physical disc on break. Isolate the later inventory test.
        s.console('kill @e[type=minecraft:item,x=0,y=-60,z=2,distance=..8]')
        guest(gold=1)
        passed('independent radius, eject and break stop the correct source')
        lead.do('tap recipe')
        lead.check('screen','RecipeScreen')
        lead.do('field 0 minecraft:diamond_block','tap item.0','paint 0','paint 2',
                'paint 6','paint 8','field 0 cloudvinyl:blank_record','tap item.0',
                'paint 4','field 0 minecraft:','tap save')
        lead.check('notice','配置已保存')
        assert config()['recipes']['900001']==['minecraft:diamond_block','','minecraft:diamond_block','',
                'cloudvinyl:blank_record','','minecraft:diamond_block','','minecraft:diamond_block']
        lead.do('close','tap recipe','mouse 16 20')
        lead.shot('recipe')
        lead.do('close','tab NATURAL')
        lead.shot('natural')
        lead.do('tap policy')
        lead.check('screen','PolicyScreen')
        lead.shot('policy')
        lead.do('field 0 1.125','field 5 29','tap save')
        lead.check('notice','配置已保存')
        assert config()['chances'][0]==1.125 and config()['emeralds']==29
        lead.do('close','close','creative','ftb')
        lead.shot('ftb')
        lead.do('mouse 489 383')
        lead.shot('ftb-hover')
        assert 'PASS FTB selector size=3' in lead.read()
        passed('interactive custom recipe, policy edits, three independent FTB and creative entries')
        s.console('gamemode creative VinylTest')
        lead.do('clear','wait 0.5','creativetab','mouse 10 10','wait 0.45')
        lead.check('currenttab',r'tab=云胶唱片 size=9 slots=\[c900001, c900002, c900003\] displayed=9\b')
        lead.shot('creative')
        lead.do('hoverdisc true')
        lead.shot('gold')
        passed('visible CloudVinyl creative tab contains six base items and three collector items')
        lead.do('clear')
        s.console('gamemode survival VinylTest')
        lead.do('command cloudvinyl')
        lead.check('screen','ShopScreen.*op=true')
        lead.do('request give 900015')
        s.console('deop VinylTest')
        lead.check('screen','op=false')
        time.sleep(1.6)
        assert 'ShopScreen' not in lead.do('screen')
        admin(gold=2)
        s.console('op VinylTest')
        lead.check('screen','op=true')
        passed('operator command opens panel, loss of permission cancels pending grant')
        near()
        front(peer)
        def press(song,before,count):
            peer.do('close','selectBlank','use')
            s.check('machine','phase=WORKING bound='+str(song),timeout=12)
            guest(before-1,1,count)
            s.check('machine','phase=READY bound='+str(song),timeout=20)
            guest(before-1,1,count)
            peer.do('use')
            s.check('machine','drops blank=0 standard=1 collector=0 song='+str(song))
            s.console('tp GuestTest 1.5 -59 2.5')
            guest(before-1,1,count+1)
            near()
            peer.do('wait 0.4','sneakuse','mouse 10 10')
            peer.check('screen','ShopScreen')
            peer.check('ui','id='+str(song)+'.*phase=BOUND')
        peer.do('sneakuse','mouse 10 10')
        peer.check('screen','ShopScreen.*op=false')
        peer.check('songs','selection=900001')
        peer.shot('bench')
        peer.do('tap preview')
        peer.check('screen','playing=true buffer=false')
        peer.do('scrub bar.progress 0.28')
        peer.check('screen',r'elapsed=[45]\d{4} playing=true buffer=false')
        peer.shot('preview')
        peer.do('tap bind')
        peer.check('notice','已绑定')
        peer.shot('burned')
        guest(5,1,0)
        press(900001,5,0)
        passed('sneak opens panel, seek and bind for free, use blank, take standard drop')
        for song,reason in [(900007,'未允许'),(900009,'完整播放'),(900010,'完整播放'),(900013,'音源失效')]:
            peer.do(f'bind {song} 1')
            peer.check('notice',reason)
            guest(4,1,1)
        passed('blacklist, preview-only, unavailable and invalid metadata preserve materials')
        update('engraving 0')
        assert not config()['engraving'] and config()['crafting']
        peer.do('bind 900002 1')
        peer.check('notice','暂停玩家刻录')
        guest(4,1,1)
        update('engraving 0')
        update('allowOnly 0')
        peer.do('bind 900002 1')
        peer.check('notice','未允许')
        guest(4,1,1)
        update('allow 900002')
        peer.do('bind 900002 5')
        s.check('machine','phase=BOUND bound=900002')
        guest(4,1,1)
        press(900002,4,1)
        guest(3,1,2)
        time.sleep(.4)
        guest(3,1,2)
        update('allowOnly 0')
        passed('independent engraving switch, whitelist + five requests cost one disc')
        peer.do('field 0 900011','tap search')
        peer.check('songs','selection=900011')
        peer.do('tap playSelected')
        peer.check('notice','failed=true')
        peer.shot('stream-failed')
        peer.do('field 0 900009','tap search')
        peer.check('songs','selection=900009 access=PREVIEW')
        peer.do('tap playSelected')
        peer.check('notice','duration=15000')
        peer.do('scrub bar.progress 0.98')
        peer.check('screen','playing=false')
        guest(3,1,2)
        passed('stream failure handled, preview-only clip ends at grant boundary')
        peer.do('bind 900015 1')
        far()
        peer.check('notice','靠近刻录机')
        guest(3,1,2)
        near()
        peer.do('bind 900014 1')
        lead.do('focus','clear')
        observe()
        s.do('play')
        active(lead,1);active(peer,1)
        peer.do('wait 17')
        peer.check('notice','连接超时',timeout=9)
        peer.shot('timeout')
        guest(3,1,2)
        passed('walk away during validation and 20s timeout do not consume blanks')
        peer.do('close')
        peer.do('focus','inventory','hoverdisc false')
        peer.shot('ordinary')
        peer.do('hoverdisc true')
        peer.shot('collector')
        peer.do('close')
        far()
        active(peer,0)
        # The generated caves below the roof vary with the world seed. Use the flat bedrock roof.
        s.console('execute in minecraft:the_nether run tp VinylTest 0.5 128 0.5')
        active(lead,0)
        end=time.monotonic()+65
        while time.monotonic()<end:
            s.console('execute unless loaded 0 -60 2 run say CV_CHUNK_UNLOADED')
            if 'CV_CHUNK_UNLOADED' in s.read():break
            time.sleep(1)
        assert 'CV_CHUNK_UNLOADED' in s.read()
        s.console('execute in minecraft:overworld run tp VinylTest 1.5 -60 -0.5')
        active(lead,1)
        _,resume=sample(lead)
        assert resume>10000
        data['chunkResumeMs']=resume
        s.do('eject')
        active(lead,0)
        passed('dimension change, chunk unload, resume from vanilla ticks and eject')
        front(lead)
        s.console('kill @e[type=minecraft:item]')
        s.console('tp VinylTest 1.5 -60 0.20 0 22')
        s.do('display')
        active(lead,2)
        lead.do('hud')
        lead.shot('listening',1.25)
        s.console('tp VinylTest 2.20 -60 0.87 23 31')
        s.do('lit')
        lead.shot('engraver',.45)
        lead.do('hud','menu','mouse 10 10')
        lead.shot('personal-clean')
        lead.do('close','command cloudvinyl')
        lead.check('screen','ShopScreen')
        lead.do('mouse 10 10')
        lead.shot('operator')
        lead.do('tab COLLECTION')
        lead.shot('collector-clean')
        lead.do('close')
        update('remove 900001')
        update('unlist 900001')
        assert '900001' not in config()['recipes']
        lead.do('creative')
        assert 'PASS creative collector count=2' in lead.read()
        admin(gold=2)
        passed('delisting updates creative inventory, keeps awarded discs and removes recipe')
        if not opt.local:
            for client in (lead,peer):
                transcript=client.read()
                calls=transcript.count('CV_TEST HTTP /signal/')
                assert calls>=2 and 'CV_TEST HTTP /api/v3/song/detail 200' in transcript
                assert transcript.count('CV_TEST HTTP /api/song/enhance/player/url 200')>=calls
                data.setdefault('localHttpRequests',{})[client.name]=calls
            assert 'CV_TEST HTTP /signal/900011 503' in peer.read()
            assert 'CV_TEST HTTP /signal/900009 200' in peer.read()
            assert 'CV_TEST HTTP' not in s.read()
            passed('both clients independently negotiate and decode chunked loopback HTTP grants, including trial and 503')
    assert not any(f.suffix in ('.mp3','.ogg','.flac','.wav') for f in d.rglob('*'))
    passed('no server audio files, both clients and dedicated server exited normally')
    return data

if __name__=='__main__':
    opt=options()
    data=run(opt)
    data['result']='pass'
    (WORK/(data['instance']+'.json')).write_text(json.dumps(data,ensure_ascii=False,indent=2)+'\n')
    print('PASS',data['instance'],len(data['checks']))
