"""One real compressed and one direct connection to the same disposable Fabric server.
Only the test probe starts a local proxy. Production never changes any ZstdNet option.
"""
from collections import Counter
import json,re,shutil,socket,time
from multiplayer import options,profile
from qa import JAR,SERVER_JAR,WORK,digest,fresh,Instance

def run(o):
    root=o.prefix+'zstd'
    assert o.port!=25566
    with socket.socket() as sock:
        sock.bind(('127.0.0.1',0))
        proxy=sock.getsockname()[1]
    assert proxy not in (o.port,25566)
    common=['--fixture','--stage','duo']
    report=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),instance=root,checks=[],samples={},server=[])
    def passed(s):
        report['checks'].append(s)
        print('PASS',s,flush=True)
    def server(name,enabled):
        d=fresh(name)
        ops=[profile('VinylTest',2)]
        if o.owner:ops.append(profile(o.owner,4))
        (d/'ops.json').write_text(json.dumps(ops)+'\n')
        shutil.copyfile(o.eula_file,d/'eula.txt')
        assert 'eula=true' in (d/'eula.txt').read_text().splitlines()
        if enabled is not None:
            (d/'config').mkdir()
            (d/'config/zstdnet-server.properties').write_text(
                f'enabled={str(enabled).lower()}\nauto_takeover=false\nlisten=127.0.0.1:{proxy}\n'
                f'target=127.0.0.1:{o.port}\nvoice_chat_passthrough=false\nlevel=3\ntransform=false\n')
        return Instance(name,'server',*common,*([] if enabled is None else ['--zstdnet']),port=o.port)
    def client(name,player,installed):
        d=fresh(name)
        if installed:
            (d/'config').mkdir()
            (d/'config/zstdnet-client.toml').write_text(
                'level=3\ncompress_lan=true\nchunk_cache_persist=false\nraw_fallback=true\n')
        return Instance(name,'client',*common,'--user',player,*(['--zstdnet'] if installed else []))
    def snapshot(s,expect):
        start=len(s.read())
        s.console('cloudvinyl network')
        for _ in range(30):
            log=s.read()[start:]
            if re.search(expect,log):break
            time.sleep(.15)
        else:raise AssertionError(log[-1400:])
        found=re.search(r'云胶同步 · [^\n]+',log)[0]
        row=re.search(r'ZstdNet · [^\n]+',log)[0]
        print(found,row)
        note='网易云与直链由客户端访问，上传文件经游戏连接读取'
        assert '127.0.0.1' not in row+found and note in log
        assert re.fullmatch(r'云胶同步 · [0-9]+ 台唱片机 · [0-9]+ 名范围内玩家',found)
        report['audioSource']=note
        report['server'].append([found,row])
        return found
    def join(c,port,mode='direct',count=0):
        c.do(f'joinlocal {port} {mode}')
        c.check('session',fr'connected=true .*operator={"false" if c.name==root+"b" else "true"} records={count}',timeout=50)
        c.check('screen','state=null',timeout=45)
        c.do('focus','wait 0.4','clear','mouse 8 8')
    def requests(c):
        return Counter(re.findall(r'CV_TEST HTTP (/(?:api|signal)/\S+) \d+ id=',c.read()))
    def route(c,target,key,photo=False):
        before=requests(c)
        c.do('menu','wait 0.4')
        c.check('screen','SettingsScreen')
        line=c.check('network','network route='+target+' ')
        metrics=dict(re.findall(r'(\w+)=([\w]+)',line))
        if photo:c.shot('zstd-'+key)
        c.do('tap done')
        assert requests(c)==before
        report['samples'][key]={'network':metrics,'requests':dict(before)}
        if target=='PROXY':
            assert metrics['mode']=='ZSTD' and all(int(metrics[k+'Bytes'])>0 for k in ('rawUp','rawDown','wireUp','wireDown')),metrics
        return metrics
    def closed(c):
        c.do('clear','leave')
        c.check('session','connected=false .*operator=false records=0 audio=0 preview=false')
        c.check('screen','TitleScreen')
        c.do('wait 0.5')
    def streams(c,multiplier=1):
        c.check('mix',r'tracked=7 ready=7 channels=7 feeds=3 windows=\d+ pool=\d+ failed=0',timeout=18)
        tally=requests(c)
        assert {p:n for p,n in tally.items() if p.startswith('/signal/')}=={
            '/signal/'+str(900000+i):multiplier for i in (1,2,3)},tally
        assert tally['/api/song/enhance/player/url']==3*multiplier,tally
        return tally
    for name,enabled,expected,status in [(root+'absent',None,'VANILLA','服务端未安装'),(root+'off',False,'DIRECT','服务端代理未运行')]:
        with server(name,enabled) as s:
            s.ready()
            with client(name+'a','VinylTest',enabled is not None) as a:
                a.ready()
                join(a,o.port)
                snapshot(s,status)
                route(a,expected,expected.lower(),True)
                a.do('command cloudvinyl')
                a.check('songs','selection=900001')
                a.do('close')
                s.do('stand','bank 0:1 1:1')
                a.check('mix','tracked=2 ready=2 channels=2 feeds=1',timeout=12)
                assert requests(a)['/signal/900001']==1
                closed(a)
        passed(expected+' route, OP panel, duplicate boxes share one media stream')
    with server(root,True) as s:
        s.ready()
        addon,=(s.d/'mods').glob('zstdnet-*.jar')
        report.update(addon=addon.name,addonSha256=digest(addon))
        with client(root+'a','VinylTest',True) as a,client(root+'b','GuestTest',False) as b:
            a.ready();b.ready()
            assert digest(a.d/'mods'/addon.name)==digest(addon)
            join(a,proxy,'zstd')
            # The m2.6 dedicated endpoint explicitly rejects raw logins. A
            # vanilla player uses the test world's normal, local game port.
            report['zstdOnly']='raw vanilla login passthrough: disabled' in s.read()
            join(b,o.port)
            first=route(a,'PROXY','compressed',True)
            route(b,'VANILLA','directPeer')
            snapshot(s,'全服代理 [1-9]')
            passed('real ZSTD proxy and a direct client without the addon share a server')
            s.console('setblock 2 -60 0 spruce_planks')
            s.console('tp VinylTest 2.35 -59 0.35 22 42')
            s.console('tp GuestTest -1.5 -60 0.5 -56 20')
            s.do('setup')
            a.do('command cloudvinyl')
            a.check('songs','selection=900001')
            a.do('tap collection')
            for c in a,b:c.check('screen','tracks=1')
            a.do('close','wait 0.5','selectBlank','sneakuse')
            a.check('songs','selection=900001')
            a.do('tap bind')
            a.check('notice','已绑定')
            a.do('close','wait 0.4','selectBlank','use')
            s.check('machine','phase=WORKING bound=900001')
            s.check('machine','phase=READY bound=900001',timeout=18)
            a.do('use')
            s.check('machine','drops blank=0 standard=1 collector=0 song=900001')
            passed('OP collection sync to direct peer, binding, one standard pressing and ejection over ZSTD')
            s.do('bank 8:1 9:1 10:1 11:1 12:1 13:2 14:3')
            ta=streams(a);tb=streams(b)
            assert ta==tb,(ta,tb)
            a.do('wait 5.4')
            current=route(a,'PROXY','seven')
            raw=route(b,'VANILLA','sevenRaw')
            assert int(current['packets'])>=2 and int(current['events'])>=14
            # The five-second clock pulse can arrive while a different player's menu is open.
            assert int(raw['events'])>=14 and abs(int(raw['events'])-int(current['events']))<=7
            for key in ('rawUpBytes','rawDownBytes','wireUpBytes','wireDownBytes'):
                assert int(current[key])>int(first[key]),key
            assert '7 台唱片机 · 2 名范围内玩家' in snapshot(s,'全服代理 [1-9]')
            assert ta==streams(a)==streams(b)
            passed('seven positions, three grants and three HTTP streams per client, compact clock updates, no extra requests from status UI')
            closed(a)
            assert route(a,'OFFLINE','disconnected')['packets']=='0'
            join(a,proxy,'zstd',count=1)
            streams(a,2)
            resumed=route(a,'PROXY','rejoined')
            assert int(resumed['events'])>=7 and int(resumed['packets'])>=1
            assert streams(b)==tb
            s.do('bank 8:0 9:0 10:0 11:0 12:0 13:0 14:0')
            for c in a,b:
                c.check('mix','tracked=0 ready=0 channels=0 feeds=0')
                closed(c)
            passed('fresh compressed session resynchronizes the catalog and all playheads, peer stays connected and does not re-fetch')
            assert 'CV_TEST HTTP /signal/' not in s.read()
            for c in s,a,b:
                for msg in ('Failed to handle packet','Failed to encode packet','Failed to decode packet','Mixin apply failed'):
                    assert msg not in c.read()
    report['result']='pass'
    (WORK/(root+'.json')).write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
if __name__=='__main__':run(options())
