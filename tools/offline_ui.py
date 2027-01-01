"""Local only headless Chromium smoke tests for the packaged offline HTML."""
import json,pathlib,socket,base64,tempfile,subprocess,time,urllib.request,urllib.error
import argparse,shutil,os
from acoustic_profiles import SECTIONS, PROFILES, expected
base=pathlib.Path(__file__).resolve().parents[1]
root=base/'.work/offline-ui'
browser=os.environ.get('CV_CHROMIUM') or shutil.which('chromium') or shutil.which('google-chrome')

def test(mode,profile,local_page=None):
    with socket.socket() as f:
        f.bind(('127.0.0.1',0))
        port=f.getsockname()[1]
    driver=subprocess.Popen(['chromedriver','--port='+str(port),'--allowed-ips=127.0.0.1'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
    address='http://127.0.0.1:'+str(port)
    sid=''
    def call(cmd,endpoint,data=None):
        request=urllib.request.Request(address+sid+('/'+endpoint if endpoint else ''),data=json.dumps(data).encode() if data is not None else None,
                                       headers={'Content-type':'application/json'},method=cmd)
        try:
            with urllib.request.urlopen(request,timeout=40) as r:
                return json.loads(r.read())['value']
        except urllib.error.HTTPError as err:
            raise RuntimeError(err.read()[:600])
    def run(script,*args):
        return call('POST','execute/sync',{'script':script,'args':args})
    def size(width,height):
        call('POST','goog/cdp/execute',{'cmd':'Emulation.setDeviceMetricsOverride','params':{
            'width':width,'height':height,'deviceScaleFactor':1,'mobile':False}})
        time.sleep(.2)
    def click(btn):
        run('document.querySelector(arguments[0]).click()',btn)
        time.sleep(.18)
    def snap(name):
        b=base64.b64decode(call('GET','screenshot'))
        (root/(name+'.png')).write_bytes(b)
    try:
        for k in range(45):
            if driver.poll() is not None:raise AssertionError('driver not running')
            try:
                if call('GET','status')['ready']:break
            except urllib.error.URLError:pass
            time.sleep(.10)
        sid='/session/'+call('POST','session',{'capabilities':{'alwaysMatch':{'browserName':'chrome',
                'goog:chromeOptions':{'binary':browser,'args':[
                '--headless=new','--disable-gpu','--disable-background-networking','--disable-sync','--disable-extensions','--no-first-run',
                '--no-default-browser-check','--user-data-dir='+profile,'--disable-default-apps','--disable-component-update',
                '--disable-client-side-phishing-detection','--mute-audio','--autoplay-policy=no-user-gesture-required',
                '--host-resolver-rules=MAP * ~NOTFOUND','--window-size=1280,1040']}}}})['sessionId']
        url=local_page if mode=='acoustics' else base/'docs'/{'demo':'环境试听.html','guide':'index.html','walls':'隔墙试听.html'}[mode]
        call('POST','url',{'url':url.resolve().as_uri()})
        for w,h in ((1300,960),(390,920),(320,830)):
            size(w,h)
            assert run('return document.documentElement.scrollWidth<=window.innerWidth'),w
            snap(mode+str(w))
        if mode=='acoustics':
            assert run("return scenes.length===4 && el('choices').children.length===4 && audio.paused && audio.volume===.55")
            for w,h in ((320,830),(390,920),(1300,960)):
                size(w,h)
                for n,selector in ((1,'#one'),(7,'#seven')):
                    click(selector)
                    assert run("""const [n,selector]=arguments;
                        return document.querySelector(selector).getAttribute('aria-pressed')==='true' &&
                        document.documentElement.scrollWidth<=innerWidth && el('costRows').children.length===5 &&
                        Array.from(el('costRows').rows).every((row,i)=>row.cells[0].textContent===costs[i].label &&
                          row.cells[2].textContent===costs[i][n][0].toFixed(1) &&
                          row.cells[3].textContent===costs[i][n][1].toFixed(1) &&
                          row.cells[4].textContent===costs[i][n][2].toFixed(0) &&
                          Array.from(row.cells).every(c=>c.scrollWidth<=c.clientWidth+1))""",n,selector),(w,n)
                run("el('costRows').scrollIntoView({block:'center'})")
                snap('cost'+str(w))
                run('window.scrollTo(0,0)')
            size(320,830)
            def expect(i,k):
                until=time.monotonic()+2
                while True:
                    state=run("""return [scene,active,audio.paused,audio.duration,audio.currentTime,
                        el('take'+active)?.getAttribute('aria-pressed'),audio.error?.code||0]""")
                    if state[:4]==[i,k,False,3] and state[4]>0 and state[5:]==['true',0]:break
                    assert time.monotonic()<until,(i,k,state)
                    time.sleep(.05)
            for i in range(4):
                click('#choices button:nth-child('+str(i+1)+')')
                assert run("""return document.documentElement.scrollWidth<=innerWidth &&
                    document.querySelectorAll('.plot rect').length===300 && audio.paused &&
                    [...document.querySelectorAll('.duration b')].every((el,k)=>
                      el.textContent===scenes[scene].clips[k].decay.toFixed(2)+' 秒')""")
                for k in range(2):
                    click('#take'+str(k));expect(i,k)
                    assert run("return audio.src.endsWith(scenes[scene].clips[active].wave)")
            click('#compare');expect(3,0)
            run('audio.currentTime=2.93');time.sleep(.35);expect(3,1)
            click('#yards');expect(0,1)
            run('audio.currentTime=2.93');time.sleep(.35);expect(1,1)
            run("el('volume').value='31';el('volume').dispatchEvent(new Event('input'))")
            assert run("return audio.volume===.31 && el('vol').textContent==='31%'")
            click('#compare');click('#stop')
            assert run("return audio.paused && active===-1 && queue.length===0 && el('stop').disabled")
            click('#yards');click('#choices button:nth-child(3)')
            assert run("return scene===2 && audio.paused && active===-1 && queue.length===0")
            click('#take1');run('audio.currentTime=2.93');time.sleep(.4)
            assert run("return audio.paused && active===-1 && el('state').textContent==='播放完成'")
            assert run('return performance.getEntriesByType("resource").every(e=>!e.name.startsWith("http"))')
            print('PASS 8 original recordings, paired and cross-scene playback, cancellation, volume, 10 measured timing pairs and 3 offline layouts')
        elif mode=='walls':
            assert run("return rows.length===28 && choices.children.length===7 && audio.paused && !active && audio.volume===.65")
            def expect(v):
                deadline=time.monotonic()+2
                while True:
                    state=run("""return [active,!audio.paused, audio.duration, audio.currentTime,
                        el(active)?.getAttribute('aria-pressed'),audio.error?.code||0]""")
                    if state[:3]==[v,True,3.5] and state[3]>0 and state[4:]==['true',0]:break
                    assert time.monotonic()<deadline,(v,state)
                    time.sleep(.06)
            for kind in ('plain','hrtf'):
                click('#'+kind)
                for i in range(7):
                    click('#choices button:nth-child('+str(i+1)+')')
                    assert run("""return audio.paused && el('stop').disabled && mode===arguments[0] && index===arguments[1] &&
                        el(mode).getAttribute('aria-pressed')==='true' &&
                        el('plan').getAttribute('aria-label').includes(scenes[index][2]) &&
                        el('plan').querySelector('polyline').points.length===(index===6?4:2) &&
                        document.documentElement.scrollWidth<=innerWidth &&
                        ['old','new'].every(k=>el(k).textContent.includes(fmt(row(k).db)))""",kind,i)
                    for version in ('old','new'):
                        click('#'+version)
                        expect(version)
                        assert run("return audio.src.endsWith(row(active).wav) && audio.volume===.65")
            click('#compare'); expect('old')
            run("audio.currentTime=3.35")
            time.sleep(.55)
            expect('new')
            run("el('volume').value='37';el('volume').dispatchEvent(new Event('input'))")
            assert run("return audio.volume===.37 && el('vol').textContent==='37%'")
            click('#compare');click('#stop')
            assert run("return audio.paused && !active && !queued && el('stop').disabled && audio.currentTime===0")
            click('#compare');click('#plain')
            assert run("return audio.paused && !queued && mode==='plain'")
            click('#new')
            run("audio.currentTime=3.35")
            time.sleep(.5)
            assert run("return audio.paused && !active && el('state').textContent==='播放完成'")
            for w,h in ((1300,1000),(860,1050),(695,1100),(590,1170),(390,1120),(320,1200)):
                size(w,h)
                for i in range(7):
                    assert run("""choices.children[arguments[0]].click();
                        return document.documentElement.scrollWidth<=innerWidth &&
                        [...document.querySelectorAll('button, .status, .volume, h2, figcaption')].every(x=>x.scrollWidth<=x.clientWidth+1)""",i), (i,w)
                click('#choices button:nth-child(5)')
                snap('wall-six-'+str(w))
            assert run('return performance.getEntriesByType("resource").every(e=>!e.name.startsWith("http"))')
            print('PASS 28 stereo wall clips, 7 scenes, 2 devices, compare, interrupted chain, volume, stop, 6 widths, offline')
        elif mode=='demo':
            assert run("""return document.querySelector('a[href="隔墙试听.html"]')!==null""")
            assert run('return rows.length===55 && choices.children.length===10 && paths.children.length===8 && rows[selected].key==="hallFull"')
            def playing(key,timeout=2):
                # Starting a fresh browser's first output device and loading
                # the next WAV are asynchronous. Observe actual playhead progress.
                deadline=time.monotonic()+timeout
                while True:
                    state=run('return [rows[selected].key,audio.paused,audio.duration,audio.currentTime,audio.error?.code||0]')
                    if state[:3]==[key,False,3] and state[3]>0 and not state[4]:return
                    assert not state[4] and time.monotonic()<deadline,(key,state)
                    time.sleep(.04)
            click('#compare')
            playing('hallOldFull')
            playing('hallFull',5)
            click('#stop');assert run('return audio.paused && next===null')
            click('#normal');click('#old')
            assert run('return rows[selected].key==="hallOld"&&!audio.paused')
            click('#new');assert run('return rows[selected].key==="hall"&&!audio.paused')
            click('#dry');assert run('return el("scene").textContent==="关闭混响"&&el("dry").getAttribute("aria-pressed")==="true"&&!audio.paused')
            click('#play');assert run('return el("scene").textContent==="音乐厅"')
            for i in range(10):
                click(f'.options button:nth-child({i+1})')
                assert run('return !audio.paused && audio.duration===3 && el("status").textContent==="正在试听"')
            click('#stop')
            def fastend():
                run('audio.currentTime=2.84')
                time.sleep(.45)
            click('.options button:first-child')
            click('#compare');playing('outsideOld');fastend();playing('outside')
            assert run('return el("strength").hidden')
            for i in range(10):
                click(f'.options button:nth-child({i+1})')
                click('#old')
                assert run('return rows[selected].key.endsWith("Old") && !audio.paused && audio.duration===3')
            click('#pathsMode')
            assert run('return audio.paused && next===null && el("versions").hidden && !el("ears").hidden && choices.hidden && !paths.hidden')
            click('#sides')
            assert run('return rows[selected].left>50')
            fastend()
            assert run('return rows[selected].left<50')
            scenes=['open','closed','solid','over','east','west','corner','blockedCorner']
            for toggle,suffix in [(None,''),('light','Light'),('hrtf','LightHrtf'),('trace','Hrtf')]:
                if toggle:click('#'+toggle)
                for i,key in enumerate(scenes):
                    click(f'#pathChoices button:nth-child({i+1})')
                    playing(key+suffix)
                    assert run('''const row=rows[selected];
                    return document.querySelectorAll('#switches [aria-pressed=true]').length===2 &&
                        el(row.hrtf?'hrtf':'plain').getAttribute('aria-pressed')==='true' &&
                        el(row.tracing?'trace':'light').getAttribute('aria-pressed')==='true' &&
                        !el('plan').hidden && el('sketch').querySelector('polyline').points.length>=2 &&
                        !el('sketch').innerHTML.includes('NaN') && !el('sketch').innerHTML.includes('undefined') &&
                        el('sketch').getAttribute('aria-label').includes(row.label) &&
                        el('stat').textContent===row.stat && el('scene').textContent===row.label''')
            click('#sides');playing('eastHrtf')
            click('#abTrace');playing('eastLightHrtf');fastend();playing('eastHrtf')
            click('#abHrtf');playing('east');fastend();playing('eastHrtf')
            click('#plain');playing('east')
            click('#roof');playing('solid');fastend();playing('over')
            snap('reflection')
            click('#doors');playing('open')
            fastend();playing('closed')
            fastend();playing('solid')
            fastend();assert run('return audio.paused && el("stop").disabled')
            click('#elbow');playing('corner')
            fastend();playing('blockedCorner')
            for w,h in ((1300,1100),(390,1030),(320,970)):
                size(w,h)
                for scenario in range(1,9):
                    run("document.querySelectorAll('#pathChoices button')[arguments[0]-1].click()",scenario)
                    assert run('return document.documentElement.scrollWidth<=window.innerWidth')
                click('#sides')
                assert run('return document.documentElement.scrollWidth<=window.innerWidth')
                snap('paths'+str(w))
            click('#stop')
            assert run('return audio.paused && next===null && !chain.length')
            click('#roomsMode')
            assert run('return !choices.hidden && paths.hidden && audio.paused && el("plan").hidden && !location.hash')
            run("location.hash='#paths'");time.sleep(.35)
            assert run("return mode==='paths' && window.scrollY===0 && audio.paused")
            assert run('return performance.getEntriesByType("resource").every(e=>!e.name.startsWith("http"))')
            print('PASS 3 widths, 55 embedded samples, 10 rooms, old/new, 65/100, dry, 8 geometries, 4 spatial modes, 6 sequences, stop, offline, deep link')
        else:
            chapters=['start','guide','quests','gallery','stage','tuning','release','tests','build']
            assert run('return [...document.querySelectorAll("article")].map(section=>section.id)')==chapters
            assert run('return [...document.querySelectorAll("nav a")].map(link=>link.hash.slice(1))')==chapters
            click('nav a[href="#release"]')
            assert run('''return location.hash==='#release' && !!document.querySelector('#release h1') &&
                !!document.querySelector('#tests a[href="#release"]')''')
            photos=['screenshots/'+name+'.png' for name in
                    ('retry-jade','workbench-spotlight','workbench-unsealer','jei-spotlightRecipe','jei-unsealerRecipe')]
            photos+=['gui/'+name+'.png' for name in ('library','settings','acoustics','stage',
                    'edges','returns','reverb','compact-edges','overhang','eight-turns','tuned-hall')]
            for path in photos:
                click(f'main a[href="{path}"]')
                assert run('''const frame=document.querySelector("dialog img");
                    return document.querySelector("dialog").open && frame.getAttribute("src")===arguments[0]
                        && frame.complete && frame.naturalWidth>0 && frame.naturalHeight>0''',path),path
                click('dialog [data-close]')
            click('nav a[href="#stage"]')
            assert run("return location.hash==='#stage' && document.querySelector('#stage').textContent.includes('射灯')")
            click('#stage figure a[href$=".jpg"]')
            assert run('''const img=document.querySelector("#stage figure a[href$='.jpg'] img");
                const enlarged=document.querySelector("dialog img");
                return document.querySelector("dialog").open && enlarged.src===img.src &&
                    enlarged.naturalWidth>0 && enlarged.naturalWidth===Number(img.getAttribute("width")) &&
                    enlarged.naturalHeight===Number(img.getAttribute("height"))''')
            click('dialog [data-close]')
            click('nav a[href="#tuning"]')
            assert run('''return location.hash==='#tuning' && document.querySelector('#tuning').textContent.includes('先右键取盘')
                && !!document.querySelector('#tuning a[href="tuning/receiver-locks.json"]')''')
            click('#tuning figure a')
            assert run("return document.querySelector('dialog img').src.endsWith('lock-second.png')")
            click('dialog [data-close]')
            for name in ('stage-help','custom-help','unseal-help','graphics-help','mark-help','group-help',
                         'material-help','bass-help','paths-help','acoustics-help','controls-help','jade-help','zstd-help','native-help',
                         'reverb-help','mix-help','retry-help'):
                click(f'.quick a[href="#{name}"]')
                assert run('return location.hash')=='#'+name
            assert run('return [...document.links].filter(a=>a.hash && a.href.split("#")[0]===location.href.split("#")[0]).every(a=>document.getElementById(a.hash.slice(1)))')
            assert run('''const section=document.querySelector('#acoustics-help');
                const tables=[...section.parentNode.querySelectorAll('table')].filter(t=>section.compareDocumentPosition(t)&4);
                const profiles=[...tables[0].tBodies[0].rows].map(r=>[r.querySelector('code').textContent,
                    ...[...r.cells].slice(2).map(c=>parseInt(c.textContent))]);
                const groups=tables.slice(1,5).map(t=>[...t.tBodies[0].rows].map(r=>
                    [r.cells[1].querySelector('code').textContent,parseInt(r.cells[2].textContent)]));
                return JSON.stringify(profiles)===JSON.stringify(arguments[0]) &&
                       JSON.stringify(groups)===JSON.stringify(arguments[1]) &&
                       !!document.querySelector('#start a[href="#acoustics-help"]')''',
                       [[name,*values] for name,values in PROFILES.items()],
                       [[[name,expected('MEDIUM')[name]] for name in section] for section in SECTIONS.values()])
            click('figure a')
            assert run('return document.querySelector("dialog").open')
            click('dialog [data-next]')
            click('dialog [data-close]')
            for picture in ('cabinet-disabled','collector-cabinet'):
                click(f'.cabinet-switch button[data-image="{picture}"]')
                assert run('''const current=document.querySelector('.cabinet-switch + figure');
                   return current.querySelector('a').href.endsWith(arguments[0])
                       && current.querySelector('img').src.endsWith(arguments[0])
                       && current.querySelector('img').alt===current.querySelector('figcaption').textContent
                       && document.querySelector('.cabinet-switch [aria-pressed="true"]').dataset.image===arguments[1]''',
                       picture+'.png',picture)
                click('.cabinet-switch + figure a')
                assert run("return document.querySelector('dialog img').src.endsWith(arguments[0])",picture+'.png')
                click('dialog [data-close]')
            assert run('''const trace=document.querySelector('.trace'), menu=trace.querySelector('select');
                if(trace.hidden || menu.options.length!==27)return false;
                const first=trace.querySelector('[data-step="-1"]'),last=trace.querySelector('[data-step="1"]');
                for(const [i,opt] of [...menu.options].entries()){
                    menu.selectedIndex=i;
                    menu.dispatchEvent(new Event('change'));
                    if([...trace.querySelectorAll('dd')].map(e=>e.textContent).join(' ')!==opt.dataset.metrics ||
                        [...trace.querySelectorAll('.trace-slots span')].map(e=>e.dataset.part).join('')!==opt.dataset.slots ||
                        trace.querySelector('.trace-note').textContent!==opt.dataset.note ||
                        first.disabled!==(i===0) || last.disabled!==(i===menu.options.length-1))return false;
                }
                for(const jump of trace.querySelectorAll('[data-seek]')){
                    jump.click();
                    if(menu.value!==jump.dataset.seek || jump.getAttribute('aria-pressed')!=='true')return false;
                }
                trace.querySelector('[data-seek="mixed"]').click();
                first.click();
                if(menu.value!=='fourDuplicates')return false;
                last.click();
                return menu.value==='mixed' && [...trace.querySelectorAll('dd')].map(e=>e.textContent).join(' ')==='7 7 3 4 2';
            ''')
            click('a[href="#performance-help"]')
            assert run('return location.hash')=='#performance-help'
            data=base/'docs/evidence'
            geometry=json.loads((data/'geometry.json').read_text())
            bench=json.loads((data/'path-benchmark.json').read_text())
            java={r['rays']:r['medianUs'] for r in geometry['java']['firstHits']}
            batches=[[java[r['rays']],*(r[k]['median'] for k in ('cpu','resident','updated'))]
                     for r in geometry['hardware']['tests']]
            cpu=[[r[k]['oneCorePercent'] for k in ('java','native')] for r in bench['runs']]
            live=json.loads((data/'sound-cost.json').read_text())
            columns=('dry','light','java','native')
            mixer=[[live['summary'][k]['oneCorePercent'] for k in columns]]
            for start in range(0,16,4):
                sample=live['samples'][start:start+4]
                mixer.append([next(s['oneCorePercent'] for s in sample if s['mode']==k) for k in columns])
            def check_graph(view,rows,unit,initial):
                box='#'+view+'-comparison'
                buttons=box+' .perf-buttons button'
                assert run('return document.querySelectorAll(arguments[0]).length',buttons)==len(rows)
                for n in [*range(len(rows)),initial]:
                    pick=buttons+f':nth-child({n+1})'
                    run('document.querySelector(arguments[0]).click()',pick)
                    assert run('''const box=document.querySelector(arguments[0]);
                        const active=box.querySelectorAll('[aria-pressed="true"]');
                        const values=arguments[2], unit=arguments[3];
                        const bars=[...box.querySelectorAll('.perf-row')];
                        return active.length===1 && active[0]===document.querySelector(arguments[1])
                            && box.scrollWidth<=box.clientWidth && bars.length===values.length
                            && bars.every((r,i)=>r.querySelector('b').textContent===values[i].toFixed(3)+unit
                                && Math.abs(parseFloat(r.querySelector('i').style.width)-values[i]/Math.max(...values)*100)<.001)
                            && document.documentElement.scrollWidth<=innerWidth''',box,pick,rows[n],unit),(view,n)
            for w,h in ((1300,1000),(390,940),(320,840)):
                size(w,h)
                check_graph('ray',batches,' μs',1)
                check_graph('dsp',cpu,'%',3)
                check_graph('mixer',mixer,'%',0)
                run('document.getElementById("performance-help").scrollIntoView()')
                snap('performance'+str(w))
                if w<600:
                    run('document.getElementById("dsp-comparison").scrollIntoView()')
                    snap('dsp'+str(w))
                run('document.getElementById("mixer-comparison").scrollIntoView()')
                snap('mixer'+str(w))
            assert run('return performance.getEntriesByType("resource").every(e=>!e.name.startsWith("http"))')
            print(f'PASS {len(chapters)} handbook chapters, 3 widths, JPEG, retry and recipe screenshots, both jukebox appearances, 27 playback steps, all measured GPU and DSP values, offline')
        logs=call('POST','se/log',{'type':'browser'})
        print('severe',[r['message'][:192] for r in logs if r['level']=='SEVERE'][:5])
        assert not any(r['level']=='SEVERE' for r in logs)
    finally:
        try:
            if sid:call('DELETE','')
        finally:
            driver.terminate()
            driver.wait(timeout=10)
if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('page',choices=('demo','guide','walls','acoustics','all'))
    parser.add_argument('--file',type=pathlib.Path,help='Local acoustic demo generated by acoustic_demo.py')
    args=parser.parse_args()
    page=args.page
    acoustic_page=args.file or base/'docs/声学对比试听.html'
    if page in ('acoustics','all') and not acoustic_page.is_file():
        parser.error('Generate docs/声学对比试听.html or provide a local acoustic demo using --file')
    if not browser or not shutil.which('chromedriver'):
        parser.error('Install matching Chromium and chromedriver, or set CV_CHROMIUM')
    root.mkdir(parents=True,exist_ok=True)
    for mode in (['demo','walls','acoustics','guide'] if page=='all' else [page]):
        with tempfile.TemporaryDirectory(dir=root) as profile:test(mode,profile,acoustic_page)
