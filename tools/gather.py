"""Collect only allow-listed screenshots, machine results and log excerpts from isolated tests."""
import argparse
from pathlib import Path
import json,re,shutil,textwrap
from xml.etree import ElementTree as ET
from PIL import Image
from qa import ROOT,JAR,SERVER_JAR,WORK,digest
from artifacts import PROBE, OPTIONAL_PROBES, PREVIOUS_RELEASE, probe_entries
from matrix import COMPACT, selected_rows

DOCS=ROOT/'docs'
LEGACY_JAR='CloudVinyl-1.0.1+mc26.2.jar'
OLD='e62d721a0af9a7b44fd23e0a45d04c1546534687e04a371bb53dbe70912cca70'

def inlay_detail(shots,output):
    """Two native-resolution crops of the same spot in the pack test."""
    box=(266,266,550,560)
    result=Image.new('RGB',(576,294),'#f8efdc')
    for i,name in enumerate(('cabinet-pack.png','cabinet-pack-disabled.png')):
        with Image.open(shots/name) as frame:
            assert frame.size==(1280,800)
            result.paste(frame.convert('RGB').crop(box),(292*i,0))
    result.save(output)
    return dict(sources=['cabinet-pack.png','cabinet-pack-disabled.png'],crop=box,sha256=digest(output))

def engraver_detail(shots,output):
    """Four crops at the same native angle, ordered by the server machine state."""
    box=(447,255,828,704)
    names=['engraver-'+k+'.png' for k in ('empty','bound','working','ready')]
    w=box[2]-box[0]
    h=box[3]-box[1]
    result=Image.new('RGB',(w*2+4,h*2+4),'#f8efdc')
    for i,name in enumerate(names):
        with Image.open(shots/name) as frame:
            assert frame.size==(1280,960)
            result.paste(frame.convert('RGB').crop(box),((w+4)*(i%2),(h+4)*(i//2)))
    result.save(output)
    return dict(sources=names,crop=box,sha256=digest(output))

def jade_detail(shots,output):
    box=(350,0,930,170)
    result=Image.new('RGB',(580,3*170+2*4),'#e7dac2')
    sources=['jade-working.png','jade-collector.png','jade-stopped.png']
    for i,name in enumerate(sources):
        with Image.open(shots/name) as frame:
            assert frame.size==(1280,960)
            result.paste(frame.convert('RGB').crop(box),(0,i*174))
    result.save(output)
    return dict(sources=sources,crop=box,sha256=digest(output))

def main():
    ap=argparse.ArgumentParser()
    ap.add_argument('--work',type=Path,default=WORK)
    ap.add_argument('--prefix',default='fin')
    ap.add_argument('--client-prefix',help='separate four-client run, otherwise select the same rows from the full matrix')
    ap.add_argument('--full-prefix',help='independent full client matrix prefix')
    ap.add_argument('--ui',default='slowui')
    ap.add_argument('--older-jei',default='check223')
    ap.add_argument('--pack-jei',help='full pack item visibility run, defaults to PREFIXpackjei')
    ap.add_argument('--verify',type=Path,help='work directory of the independent clean build')
    ap.add_argument('--verify-prefix',default='verify',help='prefix used for the independent client/server matrix')
    ap.add_argument('--stalls-baseline',help='prefix of the render-stall failure observed before recovery was added')
    ap.add_argument('--pause-baseline',help='prefix of the isolated pre-fix singleplayer baseline')
    ap.add_argument('--focus-baseline',help='prefix of the Dynamic FPS regression recorded after the original Esc fix')
    ap.add_argument('--pulse-baseline',type=Path,help='clock regression result from the isolated pre-fix build')
    ap.add_argument('--worker-baseline',type=Path,help='audio starvation result from the matching historical release and probe')
    ap.add_argument('--ceiling-baseline',type=Path,help='ceiling array measurement from the previous paired test build')
    ap.add_argument('--wall-baseline',type=Path,help='work directory with originalwall and originalhrtfwall measurements')
    ap.add_argument('--start-baseline',type=Path,help='work directory with the pre-roll regression beforewallstart')
    options=ap.parse_args()
    work=options.work
    p=options.prefix
    pack_jei=options.pack_jei or p+'packjei'
    evidence=DOCS/'evidence'
    shots=DOCS/'screenshots'
    for d in (shots,evidence/'junit',evidence/'gametest',evidence/'baseline'):
        d.mkdir(parents=True,exist_ok=True)
    sha=digest(JAR)
    reports={}
    def transfer(src,dst):
        if src.resolve()!=dst.resolve():
            shutil.copyfile(src,dst)
    def read(folder,key,name):
        src=folder/(key+'.json')
        data=json.loads(src.read_text())
        assert data['sha256']==sha and data.get('result','pass')=='pass',src
        if 'serverSha256' in data:assert data['serverSha256']==digest(SERVER_JAR),src
        reports[name]=data
        transfer(src,evidence/(name+'.json'))
    for name,suffix in {
        'servers':'-servers','clients-full':'full-clients','pack':'pack',
        'metadata':'metadata','live-server':'netds','minimal-server':'bareds','grant':'grant',
        'http-multiplayer':'ds','restart':'restore','local-multiplayer':'localds','upgrade':'legacyrestore',
        'items':'jei','admin':'admin','direction':'devicedirection','many-boxes':'bank',
        'spatial':'plainacoustics','spatial-hrtf':'hrtfacoustics',
        'library':'library','levels':'plainlevels','levels-hrtf':'hrtflevels','frame-stalls':'frames',
        'pause':'pause','subtitles':'subs','workbench':'table','focus':'focus',
        'focus-plain':'plainfocus','focus-pack':'packfocus','recovery':'repair','retry':'retry',
        'cabinet':'cabinet','cabinet-pack':'packcabinet',
        'song-filter':'filter','preview-focus':'solo','engraver':'press','quality':'quality',
        'reverb-benchmark':'bench','room-lab':'lab','geometry':'geometry','paths':'paths','paths-hrtf':'hrtfpaths',
        'platforms':'platforms','path-benchmark':'pathbench','pulse':'pulse',
        'acoustics':'acoustics','library-layout':'librarylayout','preset-benchmark':'preset',
        'pcm-sweep':'pcm','rolling':'rolling',
        'listeners':'listeners','trial':'trial','sound-cost':'soundcost','workers':'workers','path-examples':'examples',
        'room-footprint':'footprint','alignment':'alignment','ceiling':'ceiling','hall-loops':'hallloops',
        'stations':'stations','station-restart':'jobrestore','materials':'materials','bass':'bass',
        'tuner-panel':'panel','receiver-hall':'receivers','receiver-locks':'rxlock',
        'receiver-restart':'handoff','receiver-pack':'rxpack','tuning-upgrade':'migration','pack-retry':'packretry',
        'station-policy':'permissions','wall':'wall','wall-hrtf':'hrtfwall',
        'wall-start':'wallstart','wall-start-hrtf':'hrtfwallstart',
        'path-keys-pack':'pathkeys','wall-taps':'walltaps','master-transport':'remote','master-bank':'fullband',
        'jade':'jade','jade-pack':'packjade','zstdnet':'zstd',
        'native-health':'health','native-benchmark':'native','native-cross':'cross'
    }.items():
        key=p+suffix
        if name=='clients-full' and options.full_prefix: key=options.full_prefix+'-clients'
        read(work,key,name)
    if options.client_prefix:
        read(work,options.client_prefix+'-clients','clients')
    else:
        full=reports['clients-full']
        rows=selected_rows(full)
        for row in rows:
            mods=work/row['instance']/'mods'
            assert digest(mods/JAR.name)==sha and digest(mods/PROBE.name)==digest(PROBE),mods
        reports['clients']=dict(full,runs=rows,method='Four matching rows of the full 32-combination matrix.')
        (evidence/'clients.json').write_text(json.dumps(reports['clients'],indent=2)+'\n')
    read(work,options.ui,'interactions')
    read(work,pack_jei,'items-pack')
    read(work,options.older_jei,'items-older')
    # Only the final, upgraded clients belong in the new-version digest check.
    for key,clients in [('tuner-panel',('guest','op')),('receiver-hall',('a','b')),
                        ('receiver-locks',('a','b')),('receiver-restart',('a','b')),
                        ('receiver-pack',('ear',)),('tuning-upgrade',('again','upgraded')),
                        ('pack-retry',('ear',))]:
        data=reports[key]
        name=data['instance']
        assert digest(work/name/'mods'/SERVER_JAR.name)==digest(SERVER_JAR)
        assert digest(work/name/'mods'/PROBE.name)==data['testSha256']==digest(PROBE)
        assert 'CV_TEST HTTP' not in (work/(name+'.log')).read_text(errors='replace')
        for suffix in clients:
            folder=work/(name+suffix)/'mods'
            assert digest(folder/JAR.name)==sha and digest(folder/PROBE.name)==digest(PROBE),folder
    hall=reports['hall-loops']['instance']
    assert digest(work/hall/'mods'/SERVER_JAR.name)==digest(SERVER_JAR)
    assert digest(work/hall/'mods'/PROBE.name)==digest(work/(hall+'ear')/'mods'/PROBE.name)==digest(PROBE)
    assert 'CV_TEST HTTP' not in (work/(hall+'.log')).read_text(errors='replace')
    # Check both ends of each rolling-upgrade pair against the actual files in their test worlds.
    for name in ('trial','rolling'):
        trial=reports[name]
        assert trial['testSha256']==digest(PROBE)
        for old,record in trial['pairs'].items():
            for side,suffix,jar in [('client','ear',JAR),('server','',SERVER_JAR)]:
                folder=work/(record['instance']+suffix)/'mods'
                actual=sorted(f for f in folder.glob('CloudVinyl-*.jar') if '-gametest' not in f.name)
                expected,checksum=jar.name,digest(jar)
                if side==old:
                    if name=='trial':
                        expected,checksum=LEGACY_JAR,trial['previous']
                    else:
                        expected=f'CloudVinyl-{side.capitalize()}-1.0.5+mc26.2.jar'
                        checksum=PREVIOUS_RELEASE[side]
                assert digest(folder/PROBE.name)==digest(PROBE)
                assert actual==[folder/expected] and digest(actual[0])==checksum,folder
    if options.verify:
        for name in ('verify-servers','verify-clients'):
            read(options.verify,options.verify_prefix+name[len('verify'):],name)
        rebuilt = options.verify.resolve().parent
        for jar in (JAR, SERVER_JAR):
            assert digest(rebuilt/jar.relative_to(ROOT)) == digest(jar), jar
        clean = rebuilt/PROBE.relative_to(ROOT)
        entries = probe_entries(PROBE)
        assert OPTIONAL_PROBES <= entries.keys()
        assert probe_entries(clean) == {n:h for n,h in entries.items() if n not in OPTIONAL_PROBES}
        manifest = dict(full=digest(PROBE), withoutFtb=digest(clean), entries=entries)
        (evidence/'gametest/probes.json').write_text(json.dumps(manifest, indent=2)+'\n')
    for record in reports['servers']['runs']:
        if record['result']=='pass':
            n=record['instance']
            transfer(work/n/'report.xml',evidence/'gametest'/(n+'.xml'))
    for src in ROOT.glob('*/build/test-results/test/TEST-*.xml'):
        if src.relative_to(ROOT).parts[0] not in ('client','server'):continue
        # Keep case names/timings and skip machine-specific identifiers.
        tree=ET.parse(src)
        tree.getroot().attrib.pop('hostname',None)
        tree.write(evidence/'junit'/src.name,encoding='utf-8',xml_declaration=True)
    baseline=evidence/'baseline'
    def verify_loopback(folder,data):
        d=folder/data['instance']
        ear=folder/(d.name+'ear')
        assert digest(ear/'mods'/JAR.name)==data['sha256']
        assert digest(d/'mods'/SERVER_JAR.name)==data['serverSha256']==digest(SERVER_JAR)
        assert digest(d/'mods'/PROBE.name)==digest(ear/'mods'/PROBE.name)==data['testSha256']
        assert 'CV_TEST HTTP' not in (folder/(d.name+'.log')).read_text(errors='replace')
        log=(folder/(ear.name+'.log')).read_text(errors='replace')
        assert all(log.count('CV_TEST HTTP '+path+' ')==count for path,count in data['requests'].items())
        assert log.count('CV_TEST HTTP ')==sum(data['requests'].values())
    for key in ('wall','wall-hrtf','wall-start','wall-start-hrtf','retry'):
        current=reports[key]
        assert current['testSha256']==digest(PROBE)
        verify_loopback(work,current)
    for folder,old_name,key in [(options.wall_baseline,'originalwall','wall'),
                                (options.wall_baseline,'originalhrtfwall','wall-hrtf'),
                                (options.start_baseline,'beforewallstart','wall-start'),
                                (options.start_baseline,'beforehrtfwallstart','wall-start-hrtf')]:
        if not folder:continue
        src=folder/(old_name+'.json')
        old=json.loads(src.read_text())
        assert old['result']=='baseline' and old['sha256']!=sha
        assert all(old[k]==reports[key][k] for k in ('directional','fixture','signalSha256','scene','requests'))
        verify_loopback(folder,old)
        transfer(src,baseline/(key+'-previous.json'))
    def verify_taps(folder,data):
        name=data['instance']
        host=folder/name/'mods'
        assert digest(host/SERVER_JAR.name)==data['serverSha256']==digest(SERVER_JAR)
        assert digest(host/PROBE.name)==data['testSha256']
        assert 'CV_TEST HTTP' not in (folder/(name+'.log')).read_text(errors='replace')
        for mode in ('plain','hrtf'):
            ear=folder/(name+mode)
            assert digest(ear/'mods'/JAR.name)==data['sha256']
            assert digest(ear/'mods'/PROBE.name)==data['testSha256']
            # The probe removes its long FLAC and mix.wav on success. Only
            # the measured clips, signal hash and HTTP trace are retained.
            log=(folder/(ear.name+'.log')).read_text(errors='replace')
            requests=data['requests'][mode]
            assert requests=={'/api/v3/song/detail':1,'/api/song/enhance/player/url':1,'/signal/900033/pulse.flac':1}
            assert log.count('CV_TEST HTTP ')==3 and all(log.count('CV_TEST HTTP '+path+' ')==1 for path in requests)
            for label,clip in data['clips'][mode].items():
                assert digest(folder/(name+'clips')/(label+'-'+mode+'.wav'))==clip['sha256']
    current=reports['wall-taps']
    from hashlib import sha256
    from wall_taps import stimulus
    assert current['sourceSha256']==sha256(stimulus()).hexdigest()
    assert current['testSha256']==digest(PROBE)
    verify_taps(work,current)
    if options.wall_baseline:
        src=options.wall_baseline/'originalwalltaps.json'
        old=json.loads(src.read_text())
        assert old['result']=='baseline' and old['sha256']!=sha
        assert all(old[k]==current[k] for k in ('sourceSha256','signalSha256','sampleRate','geometry','strength','requests'))
        verify_taps(options.wall_baseline,old)
        transfer(src,baseline/'wall-taps-previous.json')
    remote=reports['master-transport']
    for data in (remote,reports['master-bank']):
        name=data['instance']
        for suffix,jar in [('',SERVER_JAR),('a',JAR),('b',JAR)]:
            folder=work/(name+suffix)/'mods'
            assert digest(folder/jar.name)==digest(jar)
            assert digest(folder/PROBE.name)==data['testSha256']==digest(PROBE)
        assert 'CV_TEST HTTP' not in (work/(name+'.log')).read_text(errors='replace')
    assert 'CV_TEST HTTP' not in (work/(remote['instance']+'-first.log')).read_text(errors='replace')
    for instance,jar in [('permissions',SERVER_JAR),('permissionsop',JAR),('permissionsguest',JAR)]:
        folder=work/(p+instance)
        assert digest(folder/'mods'/jar.name)==digest(jar)
        assert digest(folder/'mods'/PROBE.name)==digest(PROBE)
        assert 'CV_TEST HTTP' not in (work/(folder.name+'.log')).read_text(errors='replace')
    if options.ceiling_baseline:
        file=options.ceiling_baseline
        old=json.loads(file.read_text())
        assert old['result']=='baseline' and old['sha256']!=sha and old['serverSha256']!=digest(SERVER_JAR)
        current=reports['ceiling']
        assert old['fixture']==current['fixture']
        # The two gaming builds have the same filename. Verify the byte identity
        # at both ends from inside the worlds, not from the build directory.
        for folder,data in [(file.parent,old),(work,current)]:
            d=folder/data['instance']
            ear=d.with_name(d.name+'ear')
            assert data['sha256']==digest(ear/'mods'/JAR.name)
            assert data['serverSha256']==digest(d/'mods'/SERVER_JAR.name)
            assert digest(d/'mods'/PROBE.name)==digest(ear/'mods'/PROBE.name)
            if data is current:assert digest(ear/'mods'/PROBE.name)==digest(PROBE)
            assert 'CV_TEST HTTP' not in (folder/(d.name+'.log')).read_text(errors='replace')
        transfer(file,baseline/'ceiling-previous.json')
    if options.worker_baseline:
        file=options.worker_baseline
        current=reports['workers']
        old=json.loads(file.read_text())
        assert old['result']=='baseline' and old['sha256']!=sha
        # The historical pre-fix client cannot connect to a server with
        # new registries. Preserve all three historical artifact digests.
        for folder,data in [(file.parent,old),(work,current)]:
            d=folder/data['instance']
            ear=d.with_name(d.name+'ear')/'mods'
            client=JAR.name if data is current else 'CloudVinyl-Client-1.0.1+mc26.2.jar'
            host=SERVER_JAR.name if data is current else 'CloudVinyl-Server-1.0.1+mc26.2.jar'
            assert data['sha256']==digest(ear/client)
            assert data['serverSha256']==digest(d/'mods'/host)
            assert data['testSha256']==digest(ear/(Path(client).stem+'-gametest.jar'))
        assert current['serverSha256']==digest(SERVER_JAR)
        assert current['testSha256']==digest(JAR.with_name(JAR.stem+'-gametest.jar'))
        transfer(file,baseline/'workers-previous.json')
    if options.pulse_baseline:
        file=options.pulse_baseline
        info=json.loads(file.read_text())
        d=file.parent/info['instance']
        assert info['result']=='baseline' and info['sha256']!=sha
        assert info['sha256']==digest(d.with_name(d.name+'ear')/'mods/CloudVinyl-Client-1.0.1+mc26.2.jar')
        assert info['serverSha256']==digest(d/'mods/CloudVinyl-Server-1.0.1+mc26.2.jar')
        assert info['runs'][0]['replaced']==7 and max(info['runs'][0]['positionErrorsMs'].values())< -1500
        transfer(file,baseline/'pulse-previous.json')
    if options.focus_baseline:
        name=options.focus_baseline+'focus'
        report=work/(name+'.json')
        info=json.loads(report.read_text())
        assert info['result']=='baseline' and info['sha256']!=sha and info['sha256']==digest(work/name/'mods'/LEGACY_JAR)
        assert info['beforeSwitch']['peak']<=1 and info['switches'][0]['wave']['peak']>1
        assert 'power=UNFOCUSED' in info['switches'][0]['window'] and 'failed=1' in info['loss']['state']
        transfer(report,baseline/'focus-previous.json')
    if options.pause_baseline:
        name=options.pause_baseline+'pause'
        report=work/(name+'.json')
        info=json.loads(report.read_text())
        assert info['result']=='baseline' and info['sha256']!=sha and info['sha256']==digest(work/name/'mods'/LEGACY_JAR)
        assert info['bufferingPause']['wave']['peak']>1 and info['bufferingPause']['end']['900022']['state']=='playing'
        transfer(report,baseline/'pause-previous.json')
    if options.stalls_baseline:
        name=options.stalls_baseline+'framesclient'
        previous=digest(work/name/'mods'/LEGACY_JAR)
        assert previous!=sha and previous==digest(work/(options.stalls_baseline+'frames')/'mods'/LEGACY_JAR)
        lines=(work/(name+'.log')).read_text(errors='replace').splitlines()
        relevant=[w for w in lines if re.search(r'CV_TEST (?:DO longframe|DONE longframe|mix tracked=|HTTP |play failure)',w)]
        assert not any(t in line for line in relevant for t in ('/home/','://','accessToken','TOKEN='))
        text='\n'.join(relevant)
        assert re.search(r'tracked=6 ready=6 channels=6 .*?DONE longframe.*?tracked=6 ready=0 channels=0 .*?failed=6',text,re.S)
        (baseline/'frame-stalls-previous.txt').write_text('SHA-256 '+previous+'\n'+text+'\n')
    # Check the published example against the actual chapter saved by FTB.
    chapter=(work/(p+'ds')/'config/ftbquests/quests/chapters/cloudvinyl_test.json5').read_text()
    start=chapter.index('        {\n          id: "00000000EA002103"')
    end=chapter.index('\n        },',start)
    assert textwrap.dedent(chapter[start:end+10]).strip()==(DOCS/'examples/ftb-collector.json5').read_text().strip()
    assert json.loads((DOCS/'examples/server.defaults.json').read_text())==json.loads((work/(p+'bank')/'config/cloudvinyl/server.json').read_text())
    for folder in (WORK,work):
        if (folder/'b100.json').exists():
            assert json.loads((folder/'b100.json').read_text())['sha256']==OLD
            transfer(folder/'b100.json',baseline/'items-1.0.0.json')
        if (folder/'b100client/screenshots/three.png').exists():
            transfer(folder/'b100client/screenshots/three.png',baseline/'items-1.0.0.png')

    # A screenshot must be from an instance which had exactly this production jar.
    gui=DOCS/'gui'
    gui.mkdir(exist_ok=True)
    for key,instance,source in [('library','librarylayout1080','library-640x360'),
                                ('settings','settings1080','online-640x360'),
                                ('acoustics','settings1080','online-640x360-acoustics'),
                                ('stage','settings1080','online-640x360-stage')]:
        folder=work/(p+instance)
        assert digest(folder/'mods'/JAR.name)==sha and digest(folder/'mods'/PROBE.name)==digest(PROBE)
        transfer(folder/'screenshots'/(source+'.png'),gui/(key+'.png'))
    manifest={}
    def capture(instance,labels):
        folder=work/instance
        assert digest(folder/'mods'/JAR.name)==sha,instance
        for pair in labels.split():
            name,_,alias=pair.partition('=')
            dst=(alias or name)+'.png'
            assert dst not in manifest,dst
            src=folder/'screenshots'/(name+'.png')
            transfer(src,shots/dst)
            manifest[dst]={'instance':instance,'source':src.name,'sha256':digest(src)}
    for suffix,labels in {
        'lead':'listening engraver operator collector-clean natural personal-clean policy recipe creative ftb',
        'peer':'preview bench burned timeout stream-failed',
        'filter':'filter-menu filter-playable filter-recordable filter-empty filter-compact',
        'soloclient':'preview-focus','solopeer':'bench-filter',
        'pressa':'engraver-empty engraver-bound engraver-working engraver-spin engraver-ready engraver-eject engraver-panel engraver-bound-panel',
        'pressb':'engraver-ready-panel',
        'jadea':'jade-entry jade-config jade-empty jade-bound jade-working jade-later jade-ready jade-standard jade-collector jade-localOff jade-stopped jade-vanilla',
        'jadeb':'jade-restored jade-restoredBox',
        'packjadea':'jade-entry=jade-pack-entry jade-config=jade-pack-config jade-working=jade-pack-working jade-collector=jade-pack-collector',
        'zstda':'zstd-compressed',
        'zstdoffa':'zstd-direct',
        'zstdabsenta':'zstd-vanilla',
        'qualitya':'reverb-full reverb-java reverb-hall reverb-settings reverb-disabled reverb-compact reverb-policy',
        'qualityb':'reverb-server-off',
        'pathsear':'path-enabled path-light',
        'materialsear':'acoustic-direct acoustic-through acoustic-edge acoustic-reflect acoustic-water',
        'pathkeysear':'acoustic-pack',
        'hallloopsear':'tuned-hall',
        'permissionsop':'station-policy-default station-policy-binder station-policy-tuner',
        'permissionsguest':'station-policy-blocked',
        'stationsa':'station-binder-empty station-binder-working station-binder-moving station-binder-ready '
                    'station-tuner-empty station-tuner-loaded station-tuner-working station-tuner-moving station-tuner-ready '
                    'station-standard station-linked station-locked station-options '
                    'station-master-item station-follower-item station-waiting',
        'listenersa':'listener-desktop','listenersb':'listener-pojav',
        'metadata':'hot new rising lists detail query id link',
        'netclient':'live-collection live-press',
        'pack':'pack-preview pack-settings',
        'VinylTest':'collector creative-hover ftb-hover ftb-category',
        'GuestTest':'ordinary guest-collector',
        'deviceGuestTest':'vanilla-directional settings-directional',
        'adminVinylTest':'filtered recipe-compact policy-compact remove-confirm custom-blank custom-binder',
        'adminGuestTest':'recipe-conflict policy-conflict custom-engraver custom-channel',
        'libraryop':'inventory-survival inventory-book inventory-creative favorites browse-playing queue context history clear-confirm bench-favorites compact-favorites',
        'libraryguest':'bench-history',
        'subsclient':'vanilla-captions captions-stereo captions-booth captions-vanilla captions-compact captions-item',
        'pause':'singleplayer-paused','retryear':'retry-jade',
        'tableguest':'workbench-off workbench-blank workbench-retired workbench-engraver workbench-binder '
                     'workbench-channel_station workbench-spotlight workbench-unsealer',
        'cabinetop':'collector-cabinet cabinet-disabled cabinet-settings',
        'cabinetguest':'cabinet-limited',
        'packcabinetop':'collector-cabinet=cabinet-pack cabinet-disabled=cabinet-pack-disabled'
    }.items():
        capture(p+suffix,labels)
    # The compact case can come from either the four-row run or the full matrix.
    compact, = (row for row in reports['clients']['runs']
                if (row['loader'],row['api'],row['modmenu']) == COMPACT)
    assert compact['result']=='pass'
    capture(compact['instance'],'keys compact')
    capture(pack_jei+'client','three=jei-three first=jei-first title=creative-search jei-title jei-recipe blank-recipe '
            'creative-jei jei-custom-blank jei-custom-engraver jei-binderRecipe=jei-binder jei-channelRecipe=jei-channel '
            'jei-spotlightRecipe jei-unsealerRecipe')
    capture(options.ui, 'keyboard authorizing buffering no-grant held-error invalid-mp3 slow timeout=preview-timeout trial compact-error compact-settings compact-invalid')
    detail=inlay_detail(shots,evidence/'cabinet-detail.png')
    machine=engraver_detail(shots,evidence/'engraver-detail.png')
    overlays=jade_detail(shots,evidence/'jade-detail.png')
    (evidence/'screenshots.json').write_text(json.dumps(dict(sha256=sha,serverSha256=digest(SERVER_JAR),result='pass',images=manifest,
                                                           gui={f.name:digest(f) for f in sorted(gui.glob('*.png'))},
                                                           cabinetDetail=detail,engraverDetail=machine,jadeDetail=overlays),indent=2)+'\n')

    def extract(filename,instances,pattern):
        out=[]
        for n in instances:
            lines=(work/(n+'.log')).read_text(errors='replace').splitlines()
            selected=[line for line in lines if re.search(pattern,line)]
            assert selected and not any(t in line for line in selected for t in ('/home/','://','accessToken','TOKEN=')),n
            out+=['['+n+']',*selected,'']
        (evidence/(filename+'.txt')).write_text('\n'.join(out))
    environment=r'Loading Minecraft 26\.2 with Fabric Loader|^\s+- (?:cloudvinyl|cloudvinyl_test|modmenu|modernfix|jei|jade|zstdnet|baritone|architectury|ftblibrary|ftbteams|ftbquests|fabric-api|quest_enhance) '
    controls=r'CV_TEST (?:PASS (?:unbound default|bind V|unbind|CloudVinyl visible|Mod Menu entry|pointer preview|scrub bar\.progress)|key=云胶唱片)'
    extract('minimum',[p+'g0192a01540'],r'requires version 0\.19\.3 or later')
    for group,label in [('clients','controls'),('clients-full','controls-full')]:
        names=[r['instance'] for r in reports[group]['runs']]
        extract(label,names+([p+'pack'] if group=='clients' else []),environment+'|'+controls)
    extract('environment',[p+n for n in ('bareds','pack','ds','lead','peer')]+[pack_jei+'client',pack_jei+'rejoin',options.older_jei+'client'],
            environment+r'|CloudVinyl ready|OpenAL initialized on device|CV_TEST PASS (?:disconnected before cache teardown|pack cache workers stopped)')
    extract('ftb',[p+n for n in ('ds-save','ds','lead','restore','VinylTest','legacyrestore')],
            r'CV_TEST PASS (?:FTB |creative collector|cloudvinyl creative|corrected reward|saved FTB|previous collector|restored stack)')
    extract('engraver',[p+n for n in ('press-before','press','pressa','pressb','pressresume')],
            r'CV_TEST (?:screen none world=true|machine phase=|drops blank=|hand |DO (?:sneakuse|use|tap (?:bind|unbind))|PASS (?:pointer bind|pointer unbind)|page=.*phase=)')
    extract('quality',[p+n for n in ('qualitya','qualityb')],r'CV_TEST (?:HTTP |tier |mix tracked=|PASS (?:scrub reverbStrength|pointer collectorReverb))')
    extract('paths',[p+'pathsear'],r'CV_TEST (?:HTTP |tier |mix tracked=|PASS pointer pathTracing|DO trace(?:Begin|End))')
    extract('paths-hrtf',[p+'hrtfpathsear'],r'CV_TEST (?:HTTP |mix tracked=|openal playing=|PASS pointer (?:pathTracing|collectorReverb)|DO longframe|DONE longframe)')
    extract('alignment',[p+'alignment'+n for n in ('0','1')],r'CV_TEST (?:HTTP |clock id=900001 |openal playing=|DO directional )')
    extract('ceiling',[p+'ceiling',p+'ceilingear'],
            r'CV_TEST (?:DO array |heads=|HTTP |tier |mix tracked=|DO directional |DO losevoice |PASS pointer pathTracing)')
    extract('hall-loops',[hall,hall+'ear'],
            r'CV_TEST (?:DO array |heads=|HTTP |openal playing=|DO audio|mix tracked=|debug=|DO longframe|DONE longframe|DO use |deck=|slot=)')
    extract('pulse',[p+'pulse',p+'pulseear'],r'CV_TEST (?:HTTP |mix tracked=|openal playing=|ticksToPulse=|stallBegin=|stallEnd=|pulse=)')
    extract('workers',[p+'workersear'],r'CV_TEST (?:HTTP |mix tracked=|openal playing=|workerHoldMs=|clock id=|pulse=|refillThreads=)')
    extract('listeners',[p+'listeners'+n for n in ('a','b')],
            environment+r'|CV_TEST (?:HTTP |mix tracked=|openal playing=|PASS pointer (?:pathTracing|bassCompensation))')
    extract('path-examples',[p+'examples'+n for n in ('plain','hrtf')],
            environment+r'|CV_TEST (?:HTTP |mix tracked=|openal playing=|PASS pointer pathTracing)')
    extract('trial',[p+'trial'+n for n in ('client','clientear','server','serverear')],
            environment+r'|Registry entry \(cloudvinyl:\w+\) is missing|CV_TEST (?:HTTP |mix tracked=|openal playing=|pulse=|state=null op=true)')
    extract('stations',[p+'stations'+n for n in ('','a','b')],
            r'CV_TEST (?:tray |deck=|slot=|HTTP |mix tracked=|box x=|jade (?:station|box)=|PASS bound box|DO (?:use|sneakuse|attack))')
    extract('master-transport',[remote['instance']+n for n in ('-first','','a','b')],
            r'CV_MASTER_|448, 128, 448 has the following block data|CV_TEST (?:deck=|HTTP |mix tracked=)')
    extract('master-bank',[reports['master-bank']['instance']+n for n in ('','a','b')],
            r'CV_TEST (?:deck=|slot=|discs=|tray |panel=|HTTP |mix tracked=|DO (?:use |sneakuse )|openal playing=|heads=)')
    extract('wall-taps',[p+'walltaps'+n for n in ('plain','hrtf')],
            r'CV_TEST (?:HTTP |openal playing=|mix tracked=)')
    extract('station-restart',[p+'jobrestore'+n for n in ('-before','-playing','')],
            r'CV_JOB_CHUNK_UNLOADED|Sprint completed with|CV_TEST (?:tray |deck=|slot=|discs=|PASS bound box)')
    extract('station-policy',[p+'permissions'+n for n in ('','op','guest')],
            r'CV_TEST (?:tray |slot=|notice=|panel=|jade station=|DO (?:use |sneakuse |request allowStandard|tap allowStandard|shot station-policy))')
    extract('wall',[p+n+'ear' for n in ('wall','hrtfwall','wallstart','hrtfwallstart')],
            r'CV_TEST (?:HTTP |openal playing=|mix tracked=|PASS pointer (?:pathTracing|nativeAcceleration))')
    extract('materials',[p+'materialsear'],r'CV_TEST (?:HTTP |debug=|DO pathKey|PASS pointer pathTracing)')
    extract('path-keys-pack',[p+'pathkeysear'],environment+r'|^\s+- (?:betterf3|meshelium|sodium) |CV_TEST (?:HTTP |debug=|panel=.*声路显示|DO shot acoustic-pack)')
    extract('bass',[p+'bassear'],r'CV_TEST (?:HTTP |static playing=|DO directional |openal playing=|PASS pointer bassCompensation)')
    extract('sound-cost',[p+'soundcostear'],
            r'CV_TEST (?:HTTP |mix tracked=|openal playing=|PASS pointer (?:nativeAcceleration|pathTracing|collectorReverb)|DO trace(?:Begin|End))')
    extract('jade',[p+n for n in ('jadea','jadeb','packjadea')],
            r'^\s+- jade |CV_TEST (?:jade (?:length|box|station|lamp)=|engraver=(?:true|false) jukebox=|PASS pointer jadeSettings)')
    extract('zstdnet',[p+n for n in ('zstdabsent','zstdabsenta','zstdoff','zstdoffa','zstd','zstda','zstdb')],
            r'^\s+- zstdnet |raw vanilla login passthrough: disabled|云胶同步 ·|网易云与直链由客户端访问，上传文件经游戏连接读取|ZstdNet · |CV_TEST (?:network route=|HTTP |mix tracked=|machine phase=|drops blank=)')
    extract('filter',[p+'filter'],r'CV_TEST (?:filtered=|HTTP |PASS pointer filter)')
    extract('preview-focus',[p+'soloclient',p+'solopeer'],r'CV_TEST (?:levels=|HTTP |mix tracked=|preview=)')
    extract('library',[p+'libraryop-before',p+'libraryguest',p+'libraryop'],
            r'CV_TEST (?:launcher visible=|PASS (?:inventory launch|launcher clear|one inventory|recipe book via|pointer (?:favorite|like|tab\.|clearList|history|menu\.|more\.|enqueue|queue|locate))|HTTP )')
    extract('playback',[p+'lead',p+'peer'],r'CV_TEST (?:sound pos=|openal playing=|HTTP |preview channels=|audio active=)')
    extract('pause',[p+'pause'],r'CV_TEST (?:paused=|clock id=|refillThreads=|HTTP |screen PauseScreen|DO reloadsound)|Saving and pausing game')
    extract('focus',[p+n for n in ('plainfocus','focus','packfocus')],
            r'^\s+- dynamic_fps |CV_TEST (?:focused=|paused=|clock id=|mix tracked=|stopped native voice|DO single stop|HTTP )')
    extract('recovery',[p+'repairclient'],
            r'^\s+- dynamic_fps |CV_TEST (?:focused=|paused=|clock id=|mix tracked=|stopped native voice|preview=|HTTP )')
    extract('retry',[p+'retryear'],
            r'CV_TEST (?:HTTP |resume id=|empty native voice|mix tracked=|jade box=)|唱片 #\d+ · ')
    base_recipe=r'(?:blank|engraver|binder|channel|spotlight|unsealer)Recipe'
    extract('workbench',[p+n for n in ('table','tableop','tableguest')],
            rf'GuestTest has the following entity data|CV_TEST (?:DO request (?:{base_recipe}|toggleRecipe|crafting)|DO pickslot|screen CraftingScreen|inv GuestTest)')
    extract('cabinet',[p+n for n in ('cabinetop','cabinetguest','cabinetrestart','packcabinetop')],
            r'^\s+- sodium |CV_TEST (?:cabinet |box x=|HTTP |PASS pointer collectorJukebox|panel=.*OP 等级 2|records=)')
    extract('subtitles',[p+'subsclient',p+'subs'],
            r'CV_TEST (?:captions enabled=|caption=|vanilla=|paused=|clock id=|HTTP |PASS (?:vanilla togglecaptions|returned in a single tick))')
    extract('many-boxes',[p+'bankclient',p+'bank'],
            r'CV_TEST (?:mix tracked=|HTTP |play failure|sound pos=|openal playing=|reserved=|audience snapshot=|PASS (?:7 live|stale clocks))')
    extract('levels',[p+'plainlevelslistener',p+'hrtflevelslistener'],
            r'CV_TEST (?:mix tracked=|HTTP |sound pos=|openal playing=)')
    extract('frame-stalls',[p+'framesclient'],
            r'CV_TEST (?:DO longframe|DONE longframe|mix tracked=|HTTP |sound pos=|openal playing=|preview channels=|preview=)')
    extract('direction',[p+n for n in ('deviceVinylTest','deviceGuestTest','plainearsGuestTest','hrtfearsGuestTest')],
            r'CV_TEST (?:openal playing=|directional=|PASS vanilla |preview channels=|preview=已暂停|sound pos=)')
    extract('disconnect',[p+'netclient'],r'CV_TEST connected=')
    extract('recipes',[p+'adminVinylTest',p+'adminGuestTest',p+'peer'],
            rf'CV_TEST (?:PASS pointer (?:{base_recipe}|toggleRecipe|defaults|crafting|load|save)|grid=|panel=.*(?:配方|OP 等级)|DO (?:pickgrid|request {base_recipe}))')
    extract('jei',[p+'jeiclient',pack_jei+'client',pack_jei+'rejoin',options.older_jei+'client'],
            rf'CV_TEST (?:JEI (?:recipes|all)=|DO request (?:{base_recipe}|toggleRecipe)|tab=|vanilla search=|PASS pack cache)')
    print(f'{len(reports)} results, {len(manifest)} in-game captures for {sha}')
if __name__=='__main__':main()
