"""Real client screens and save/restart. CV_SAMPLE_M4A opts into a private file-only run."""
import json,re,shutil,threading,os,sys,tempfile,subprocess
from pathlib import Path
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
from qa import SERVER_JAR, WORK, JAR, Instance, digest, fresh
from multiplayer import options,profile
from artifacts import PROBE,ROOT

def private_sample(o,source):
    """Keep the original path out of game processes and all QA artifacts.

    Run the same loopback harness under a disposable root. It only exports a
    short checklist, never screenshots, game logs, the world or sample data.
    """
    if not re.fullmatch(r'[a-zA-Z0-9_-]+',o.prefix): raise ValueError('Invalid test prefix')
    WORK.mkdir(exist_ok=True)
    out=WORK/(o.prefix+'music.json')
    if out.exists(): raise FileExistsError('Choose a fresh test prefix')
    with tempfile.TemporaryDirectory(prefix='cv-audio-') as tmp:
        sandbox=Path(tmp)
        tools=sandbox/'tools'
        tools.mkdir()
        for file in ('artifacts','control','qa','multiplayer','custom_music','launch'):
            shutil.copyfile(ROOT/'tools'/(file+'.py'),tools/(file+'.py'))
        shutil.copyfile(ROOT/'gradle.properties',sandbox/'gradle.properties')
        shutil.copyfile(o.eula_file,sandbox/'eula.txt')
        for side in ('client','server'):
            (sandbox/side).mkdir()
            (sandbox/side/'build').symlink_to(ROOT/side/'build',target_is_directory=True)
        try:
            with open(source,'rb') as original,(sandbox/'sample.m4a').open('xb') as dest:
                if not 32<=os.fstat(original.fileno()).st_size<=128*1024*1024:
                    raise ValueError('Local sample must fit the upload limit')
                shutil.copyfileobj(original,dest)
        except OSError:
            raise RuntimeError('Cannot read the local M4A sample') from None
        (sandbox/'hosts').write_text('127.0.0.1 localhost\n::1 localhost\n')
        env=dict(os.environ,TMPDIR=tmp,PYTHONPATH=str(tools))
        env.pop('CV_SAMPLE_M4A',None)
        env['JAVA_TOOL_OPTIONS']=env.get('JAVA_TOOL_OPTIONS','')+f' -Djdk.net.hosts.file={sandbox}/hosts -Djava.io.tmpdir={sandbox}'
        # No original path in argv. The child and its game instances are
        # discarded even if inspection or playback fails.
        proc=subprocess.run([sys.executable,'-B','-c','import custom_music as c; c.run(c.options(),sample=True)',
            '--prefix','local','--port',str(o.port),'--eula-file','eula.txt'],cwd=sandbox,env=env,
            stdout=subprocess.DEVNULL,stderr=subprocess.PIPE)
        if proc.returncode:
            stage=(sandbox/'phase').read_text() if (sandbox/'phase').exists() else 'initialization'
            # Never copy game logs or exception messages to the retained report.
            lines=re.findall(rb'/custom_music\.py", line (\d+)',proc.stderr)
            where=' (script line '+lines[-1].decode('ascii')+')' if lines else ''
            raise RuntimeError('Private M4A check failed during '+stage+where)
        report=json.loads((sandbox/'.work/localmusic.json').read_text())
        assert report['sample']=='M4A' and not report['requests']
        out.write_text(json.dumps(report,indent=2)+'\n')
        for text in report['checks']: print('PASS',text,flush=True)

def run(o,sample=False):
    if not sample:
        # The private-sample harness deliberately copies only the audio test dependencies.
        from settings_layout import bounds, wheel
    name=o.prefix+'music'
    root=fresh(name)
    shutil.copyfile(o.eula_file,root/'eula.txt')
    assert 'eula=true' in (root/'eula.txt').read_text().splitlines()
    (root/'ops.json').write_text(json.dumps([profile('VinylTest',2)]))
    cfg=root/'config/cloudvinyl/server.json'
    storage=cfg.parent/'audio'
    report=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),probe=digest(PROBE),checks=[],requests=[])
    def ok(text):
        report['checks'].append(text);print('PASS',text,flush=True)
    args=['--fixture','--stage','duo']
    def server():return Instance(name,'server',*args,port=o.port).ready()
    class Host(BaseHTTPRequestHandler):
        def do_GET(self):
            report['requests'].append(self.path)
            data=(WORK/'signal.mp3').read_bytes()
            self.send_response(200)
            self.send_header('Content-Type','audio/mpeg')
            self.send_header('Content-Length',str(len(data)))
            self.end_headers()
            self.wfile.write(data)
    def client(suffix,user):
        d=fresh(name+suffix)
        (d/'fixture-http-port').write_text(str(host.server_port))
        return Instance(name+suffix,'client',*args,'--user',user,'--jade','--connect','--height','960',port=o.port)
    def tap(c,key):
        c.check('buttons',r'\b'+re.escape(key)+r'\b')
        c.do('tap '+key)
    def songs(c,n):
        return c.check('songs',f'songs={n} playlists=0')
    def listing():
        return json.loads(cfg.read_text())['custom']
    def policy(c,song,source):
        # Exercise the real song -> list shortcut before either secondary
        # catalogue can supply a title. Compare exact integers on both sides.
        assert len(str(song))==19
        c.check('songs',fr'songs=1 playlists=0 selection={song} access=FULL')
        tap(c,'lists')
        c.check('screen','PolicyScreen')
        c.check('fieldvalue 7',fr'field={song} focused=')
        def update(button,deny,allow):
            revision=json.loads(cfg.read_text())['revision']+1
            tap(c,button)
            current=c.check('config',fr'"revision":{revision},')
            live=json.loads(current.split('config=',1)[1].splitlines()[0])
            saved=json.loads(cfg.read_text())
            assert saved['revision']==revision and saved['deny']==deny and saved['allow']==allow
            assert live['deny']==deny and live['allow']==allow
            c.check('notice','配置已保存')
        update('deny',[song],[])
        c.shot('custom-policy-'+source)
        c.do('tap list.1','press 70 2')
        c.check('fieldvalue 7',fr'field={song} focused=true')
        c.do('press 257')
        c.check('notice','已定位到黑名单')
        assert 'id.'+str(song) in bounds(c,640,480)
        tap(c,'clear')
        c.check('fieldvalue 7','field= focused=')
        tap(c,'id.'+str(song))
        c.check('fieldvalue 7',fr'field={song} focused=')
        update('allow',[],[song])
        before=cfg.read_bytes()
        # A too-long paste beginning with this exact ID must never move it
        # back to the deny list. Also reject a 19-digit signed-long overflow.
        invalid=str(song)+'00' if source=='file' else '9223372036854775808'
        c.do('field 7 '+invalid)
        tap(c,'deny')
        c.check('notice','请输入有效歌曲 ID')
        assert cfg.read_bytes()==before
        tap(c,'id.'+str(song))
        c.check('fieldvalue 7',fr'field={song} focused=')
        update('delete.'+str(song) if source=='file' else 'allow',[],[])
        tap(c,'return')
        c.check('screen','ShopScreen')
        ok(f'{source}: exact 19-digit ID prefilled, denied, restored, allowed and removed via the OP panel. Invalid input did not change server.json.')
    def phase(name):
        if sample: (ROOT/'phase').write_text(name)
    phase('loopback server and client startup')
    with ThreadingHTTPServer(('127.0.0.1',0),Host) as host:
        threading.Thread(target=host.serve_forever,daemon=True).start()
        with server() as s,client('op','VinylTest') as p,client('guest','GuestTest') as g:
            for c in (p,g):
                c.ready(True)
                c.do('focus','clear','mouse 3 3','slot 8')
            s.console('gamerule send_command_feedback false\ntime set day\nweather clear\ntp VinylTest -0.5 -60 -0.5 -30 23\ntp GuestTest 1.5 -60 -0.5 0 23')
            s.do('display silent','setup')
            p.do('command cloudvinyl')
            phase('OP import')
            p.check('screen','ShopScreen.*op=true')
            tap(p,'tab.CUSTOM');songs(p,0)
            if not sample: p.shot('custom-empty')
            tap(p,'addCustom')
            p.check('screen','CustomMusicScreen')
            if sample:
                phase('client-side M4A inspection')
                source=p.d/'sample.m4a'
                (ROOT/'sample.m4a').replace(source)
                p.do('field 0 sample.m4a')
                tap(p,'inspect')
            else:
                source=p.d/'signal.mp3'
                empty=bounds(p,640,480)
                assert {'fileSource','directSource','chooseFile','cancel'}<=empty.keys()
                assert not {'inspect','publish','preview'}&empty.keys()
                p.do('field 0 draft.wav','tap directSource','field 0 https://fixture.invalid/draft.ogg',
                     'field 1 直链草稿','field 2 草稿作者','tap fileSource','press 76 2')
                p.check('fieldvalue 0','field=draft.wav focused=true')
                p.check('fieldvalue 1','field= focused=')
                p.do('tap directSource')
                for index,value in enumerate(('https://fixture.invalid/draft.ogg','直链草稿','草稿作者')):
                    p.check('fieldvalue '+str(index),'field='+re.escape(value)+' focused=')
                assert {'pasteLink','inspect'}<=bounds(p,640,480).keys()
                p.do('press 258','press 257')
                p.check('fieldvalue 2','field=草稿作者 focused=true')
                p.do('press 257 1')
                p.check('fieldvalue 1','field=直链草稿 focused=true')
                p.do('press 258 1','press 258 1','press 258')
                p.check('fieldvalue 0',r'field=https://fixture\.invalid/draft\.ogg focused=true')
                p.do('tap fileSource')
                assert not report['requests']
                p.do('dropSignal')
            p.check('customState','ready=true',timeout=90 if sample else 15)
            p.do('field 1 蓝铜测试信号','field 2 云胶实验室')
            if not sample: p.shot('upload')
            phase('local preview')
            tap(p,'preview')
            p.check('screen','playing=true buffer=false',timeout=30 if sample else 10)
            if sample:
                p.check('levels',r'"preview":\[',timeout=10)
                ok('OP imported and inspected the local file. The preview played on an OpenAL channel before upload.')
            else:
                p.do('press 76 2','press 256','press 32')
                paused=p.check('preview','已暂停.*seek=true')
                duration=int(re.search(r'duration=(\d+)',paused)[1])
                p.do('scale 3','mouse 2 2')
                controls=bounds(p,427,320)
                assert {'bar.progress','bar.volume','stop','mute','preview','publish'}<=controls.keys()
                assert controls['inspect'][0]==controls['chooseFile'][0]
                assert controls['preview'][1]==controls['stop'][1]<controls['publish'][1]
                wheel(p,controls['bar.volume'],-.25)
                p.check('preview',r'已暂停.*volume=0\.65\b')
                wheel(p,controls['bar.volume'],-.75)
                assert abs(float(re.search(r'volume=([\d.]+)',p.do('preview'))[1])-.60)<.001
                wheel(p,controls['bar.volume'],1)
                p.do('scrub bar.progress 0.3','tap mute')
                p.check('preview','已暂停.*volume=0.0')
                position=int(re.search(r'elapsed=(\d+)',p.do('screen'))[1])
                assert abs(position/duration-.3)<.02,(position,duration)
                p.do('tap mute')
                p.check('preview','已暂停.*volume=0.65')
                p.shot('upload-player-3x')
                p.do('scale 2','press 32')
                p.check('screen','playing=true buffer=false')
                report['localPlayer']={'sourceDrafts':True,'pausedSeekMs':position,'durationMs':duration}
            assert not list(storage.glob('*.audio')) and not listing()
            phase('chunked upload')
            tap(p,'publish')
            p.check('screen','ShopScreen',timeout=120 if sample else 20)
            songs(p,1)
            entry=next(iter(listing().values()))
            f=entry['id']
            assert entry['title']=='蓝铜测试信号' and entry['audio']['origin']=='FILE'
            dest=storage/(entry['audio']['sha256']+'.audio')
            assert digest(dest)==digest(source) and source.name not in cfg.read_text()
            assert not list(storage.glob('*.part'))
            if sample:
                ref=entry['audio']
                assert ref['format']=='M4A' and digest(dest)==ref['sha256']
                assert ref['bytes']==source.stat().st_size and entry['durationMs']>0
                source.unlink()
                report['sample']='M4A'
                ok('The server received an unchanged M4A file, verified by size and SHA-256.')
                phase('second-client jukebox playback')
                p.do('close')
                s.do(f'customPlay {f} 4')
                g.check('mix',rf'tracked=4 ready=4 channels=4 feeds=1 windows=1 pool=1 failed=0 counts=\{{{f}=4\}}',timeout=60)
                g.check('levels',r'"world":\[[\d.eE+-]+(?:,[\d.eE+-]+){3}\]',timeout=12)
                def voices():
                    row=g.check('details',r'"codec":"M4A"')
                    return json.loads(row.split('details=',1)[1])['voices']
                first=voices()
                g.do('wait 1.25')
                second=voices()
                assert len(first)==len(second)==4 and not report['requests']
                for key,voice in second.items():
                    assert voice['id']==f and voice['codec']=='M4A' and not voice['failed']
                    assert voice['bytes']>0 and voice['position']>first[key]['position']+300
                ok('Second client played the uploaded M4A on four synchronized jukeboxes with one decoder. All playheads advanced.')
                phase('shutdown')
                (WORK/(name+'.json')).write_text(json.dumps(report,indent=2)+'\n')
                host.shutdown()
                return
            ok('Local file drop, title, full decoder inspection and preview before confirmation. Chunked upload matches SHA-256.')
            tap(p,'addCustom')
            tap(p,'directSource')
            p.do('field 0 http://127.0.0.1/invalid.mp3')
            tap(p,'inspect')
            p.check('customState','error=拒绝连接')
            assert 'publish' not in p.do('buttons')
            p.shot('direct-refused')
            p.do('field 0 http://fixture.invalid/signal.mp3','field 2 云胶实验室')
            tap(p,'inspect')
            p.check('customState','ready=true',timeout=14)
            tap(p,'publish')
            p.check('customState','error=请为这首歌曲命名')
            p.do('field 1 暮色测试信号')
            p.shot('direct')
            p.do('scale 4','mouse 2 2')
            p.check('screen','size=320x240')
            assert {'directSource','inspect','publish','preview'}<=bounds(p,320,240).keys()
            p.shot('direct-small')
            tap(p,'preview')
            p.check('screen','playing=true buffer=false',timeout=8)
            tap(p,'publish')
            p.check('screen','ShopScreen')
            songs(p,2)
            p.shot('custom-small')
            p.do('scale 2','mouse 2 2')
            p.shot('custom-list')
            assert len(listing())==2 and len(report['requests'])==1
            link=list(listing().values())[1]
            d=link['id']
            assert d!=f and link['audio']['origin']=='DIRECT'
            assert 'fixture.invalid' not in cfg.read_text()
            assert len(list(storage.glob('*.url')))==len(list(storage.glob('*.audio')))==1
            ok('Private addresses refused. A named public link uses one fixture GET for inspection and preview. Both source types survive GUI resize.')
            tap(p,'customSource')
            assert str(f) in songs(p,1)
            policy(p,f,'file')
            tap(p,'customSource')
            assert str(d) in songs(p,1)
            policy(p,d,'direct')
            tap(p,'customSource')
            p.do('field 0 蓝铜')
            assert str(f) in songs(p,1)
            tap(p,'give')
            s.check('stamps VinylTest',fr'id={f} edition=true')
            tap(p,'collection')
            p.check('screen','tracks=1')
            tap(p,'natural')
            p.check('notice','已加入自然曲库')
            assert str(f) in json.loads(cfg.read_text())['natural']
            s.console('cloudvinyl give VinylTest '+str(d))
            s.check('stamps VinylTest',fr'id={d} edition=true')
            ok('Source selector, search, OP giveaway, command, creative collection and loot list work without enabling player burning.')
            g.do('sneakuse')
            g.check('screen','ShopScreen.*op=false')
            tap(g,'tab.CUSTOM')
            assert str(f) in songs(g,2)
            controls=g.do('buttons')
            assert 'addCustom' not in controls and 'bind' not in controls
            g.shot('custom-bench-locked')
            tap(g,'favorite')
            tap(g,'playSelected')
            g.check('screen','playing=true buffer=false',timeout=10)
            g.check('local',fr'likes=\[{f}\] recent=\[{f}\]')
            tap(g,'row.1')
            tap(g,'playSelected')
            g.check('local',fr'recent=\[{d}, {f}\]',timeout=10)
            assert len(report['requests'])==2
            g.do('request removeCustom '+str(f))
            g.check('notice','需要 OP 等级 2')
            assert len(listing())==2
            p.do('request allowFileEngraving 0')
            g.check('config','"allowFileEngraving":true')
            assert 'bind' not in g.do('buttons')
            tap(g,'row.0')
            g.check('buttons',r'\bbind\b')
            g.shot('custom-bench')
            tap(g,'bind')
            s.check('machine',fr'phase=BOUND bound={f}')
            g.do('close','selectBlank','use')
            s.check('machine',fr'phase=WORKING bound={f}')
            s.check('machine',fr'phase=READY bound={f}',timeout=20)
            g.do('use')
            s.check('machine',fr'standard=1 collector=0 song={f}')
            ok('Second client can preview both types with burning closed, but only the enabled type binds and yields a standard disc. Non-OP unlisting rejected.')
            g.do('sneakuse')
            g.check('screen','ShopScreen')
            tap(g,'tab.CUSTOM');tap(g,'row.1')
            p.do('request allowDirectEngraving 0')
            g.check('config','"allowDirectEngraving":true')
            tap(g,'bind')
            s.check('machine',fr'phase=BOUND bound={d}')
            g.do('close')
            p.do('close')
            s.do(f'customPlay {d} 4','lights 0:-57:1:DOWN:77')
            for c in (p,g):
                c.check('mix',r'tracked=4 ready=4 channels=4 feeds=1 windows=1 pool=1 failed=0',timeout=14)
                c.check('dance','groups=1 lamps=1 audio=1')
            assert len(report['requests'])==2
            s.do('array 3:-60:2 4:-60:2 5:-60:2 6:-60:2',f'customPlay {f} 4')
            for c in (p,g):
                c.check('mix',rf'tracked=4 ready=4 channels=4 feeds=1 windows=1 pool=1 failed=0 counts=\{{{f}=4\}}',timeout=14)
            ok('Two listeners, four tuned mixed-edition jukeboxes, one decoder per client for either source. No extra direct GET on master playback.')
            p.do('command cloudvinyl')
            p.check('screen','ShopScreen')
            tap(p,'tab.CUSTOM')
            tap(p,'more.0')
            tap(p,'menu.removeCustom')
            p.check('screen','RemoveCustomScreen')
            assert {'cancel','confirm'}<=bounds(p,640,480).keys()
            p.shot('custom-remove')
            p.do('scale 4','twice confirm')
            assert {'cancel','confirm'}<=bounds(p,320,240).keys() and str(f) in listing()
            p.do('scale 2')
            tap(p,'confirm')
            songs(p,1)
            assert str(f) not in listing() and dest.exists()
            s.check('boxes 3 4 5 6',fr'deck=3 disc={f} playing=true')
            for c in (p,g):
                assert not re.search(r'HTTP [^\n]+id=(?:'+str(d)+'|'+str(f)+r')\b',c.read())
        with server() as s,client('restart','GuestTest') as g:
            g.ready(True)
            g.do('focus','clear')
            s.check('boxes 3 4 5 6',fr'deck=3 disc={f}')
            g.check('mix',rf'tracked=4 ready=4 channels=4 feeds=1 windows=1 pool=1 failed=0 counts=\{{{f}=4\}}',timeout=18)
            assert str(f) not in listing() and str(d) in listing() and digest(dest)==entry['audio']['sha256']
            ok('Server restart restores the custom list, unlisted item metadata, four installed discs and audio for a client with an empty cache.')
        host.shutdown()
    (WORK/(name+'.json')).write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
if __name__=='__main__':
    args=options()
    source=os.environ.pop('CV_SAMPLE_M4A','')
    if source: private_sample(args,source)
    else: run(args)
