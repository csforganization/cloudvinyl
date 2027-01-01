"""Local production classpath harness for disposable 26.2 test instances (Linux)."""
from pathlib import Path
import argparse, os, subprocess, sys
from artifacts import ROOT,JAR,SERVER_JAR,PROBE,isolated_copy
CACHE=Path(os.getenv('GRADLE_USER_HOME',Path.home()/'.gradle'))/'caches'
LIB=CACHE/'modules-2/files-2.1'
LOOM=CACHE/'fabric-loom'
INSTALL=Path(os.getenv('CV_INSTANCE',Path.home()/'.local/share/SJMCL/.minecraft/versions/洌泉'))
RUN=ROOT/'.work'
args=argparse.ArgumentParser()
args.add_argument('kind',choices=['game','client','server'])
args.add_argument('directory',type=str)
args.add_argument('--loader',default='0.20.1')
args.add_argument('--api',default='0.161.2')
args.add_argument('--menu',default='')
args.add_argument('--ftb',action='store_true')
args.add_argument('--zstdnet',action='store_true',help='add the local optional transport')
args.add_argument('--jade',action='store_true',help='add the optional Jade overlay')
args.add_argument('--browser',action='store_true',help='JEI + ModernFix from the local installation')
args.add_argument('--jei-version',choices=['30.35.0.223'],help='exercise the older optional JEI API from the Gradle cache')
args.add_argument('--pack',action='store_true')
args.add_argument('--fixture',action='store_true')
args.add_argument('--trial-jar',type=Path,help='archived build for isolated interoperability and save upgrade tests')
args.add_argument('--capture-noise',action='store_true',help='record the isolated synthetic fixture through the OpenAL Soft Wave writer')
args.add_argument('--kick',action='store_true',help='original synthetic 2 Hz bass transients for stage checks')
args.add_argument('--directional',action='store_true')
args.add_argument('--minimal-particles',action='store_true',help='exclude notes from block texture comparison shots')
args.add_argument('--user',default='VinylTest')
args.add_argument('--width',type=int,default=1280)
args.add_argument('--height',type=int,default=800)
args.add_argument('--port',type=int,default=25862)
args.add_argument('--stage',default='')
args.add_argument('--connect',action='store_true')
args.add_argument('--singleplayer',action='store_true',help='open the disposable flat world in saves/pause')
args.add_argument('--dynamic-fps',action='store_true',help='copy only Dynamic FPS for the isolated focus test')
o=args.parse_args()
if o.singleplayer and (o.kind!='client' or not o.fixture or o.stage!='duo' or o.connect):
    args.error('Singleplayer is only available for the isolated client fixture')
if o.capture_noise and (o.kind!='client' or not o.fixture or o.stage!='duo' or o.pack and not o.singleplayer):
    args.error('Only the isolated synthetic signal fixture supports mixer analysis')
if o.kind=="client" and not os.getenv("DISPLAY"): args.error("An isolated display is required")
assert o.directory.isascii() and o.directory.replace('-','').replace('_','').isalnum()
d=RUN/o.directory
d.mkdir(parents=True,exist_ok=True)
mods=d/'mods'
mods.mkdir(exist_ok=True)
if o.kind=='client' and o.fixture and o.stage not in ('','metadata'):
    signal=RUN/'signal.mp3'
    if not signal.exists():
        # The matrix may start several clients simultaneously in an empty checkout.
        temp=RUN/f'signal-{os.getpid()}.mp3'
        try:
            subprocess.run(['ffmpeg','-loglevel','error','-f','lavfi','-i','anoisesrc=duration=166:sample_rate=44100:amplitude=0.01:seed=9912:color=pink','-ac','2','-ar','44100','-codec:a','libmp3lame','-b:a','96k',str(temp)],check=True)
            temp.replace(signal)
        finally:
            temp.unlink(missing_ok=True)
    if o.kick:
        # Non-musical, periodic decaying test pulses; no external media.
        wave='aevalsrc=0.63*sin(2*PI*65*t)*exp(-25*mod(t\\,0.5))+0.018*sin(2*PI*3100*t)*exp(-60*mod(t\\,0.25)):d=165:s=44100'
        subprocess.run(['ffmpeg','-loglevel','error','-f','lavfi','-i',wave,'-ac','2','-codec:a','libmp3lame','-b:a','96k',str(d/'signal.mp3')],check=True)
    else: isolated_copy(signal,d/'signal.mp3')
def first(paths):
    return next(iter(paths))
def cp(p):
    target=mods/p.name
    if not target.is_file() or target.stat().st_mtime_ns!=p.stat().st_mtime_ns: isolated_copy(p,target)
def cached(group,module,version):
    return first((LIB/group/module/version).glob('*/'+module+'-'+version+'.jar'))
side='client' if o.kind=='client' else 'server'
if o.trial_jar:
    import hashlib,json
    if o.kind not in ('client','server') or o.stage!='duo' or not o.fixture or o.pack:
        args.error('Trial comparison requires an isolated two-sided fixture')
    expected=json.loads((ROOT/'tools/dsp/hall-reference.json').read_text())['jarSha256']
    last_split={'client':'50999402052579a61c0072bf7504a2685ba06556ed97525fc704aea70b331aaa',
                'server':'f970bd0cd7841d40e138324f0ee128e197b7dda5d48e463790b34a6a2acc3b44'}
    from artifacts import ROLLING_RELEASES
    if hashlib.sha256(o.trial_jar.read_bytes()).hexdigest() not in (expected,last_split[side],*(r[side] for r in ROLLING_RELEASES.values())):
        args.error('Trial build mismatch')
    cp(o.trial_jar)
else:
    cp(JAR if side=='client' else SERVER_JAR)
loader=RUN/('fabric-loader-'+o.loader+'.jar')
if not loader.is_file(): loader=cached('net.fabricmc','fabric-loader',o.loader)
def base(p):
    return all(s not in p for s in ('/net.fabricmc.fabric-api/','/fabric-loader/','/jlayer/','/jaad/','/jflac-codec/','/minecraftMaven/','/mixinextras-fabric/', '/dev-launch-injector/', '/junit/'))
classpath=[str(loader),*(p for p in (ROOT/side/'build/test-runtime.txt').read_text().split(':') if base(p))]
game=LOOM/'26.2'/('minecraft-client.jar' if o.kind=='client' else 'minecraft-extracted_server.jar')
classpath.append(str(game))
if not o.pack: cp(cached('net.fabricmc.fabric-api','fabric-api',o.api+'+26.2'))
else:
    import json,zipfile
    # Match the gameplay mods that require a dedicated-server handshake in the local pack.
    server_ids = {'fabric-api','farmersdelight','touhoulittlemaid-liequan','ballsports-liequan',
                  'forgeconfigapiport','architectury','ftblibrary','ftbquests','ftbteams','hpslib',
                  'zstdnet','quest_enhance','modernfix','jei','geckolib','cloth-config','baiqian_titles'}
    for jar in (INSTALL/'mods').glob('*.jar'):
        if 'cloudvinyl' in jar.name.lower(): continue
        if o.kind=='server':
            try:
                with zipfile.ZipFile(jar) as archive: mid=json.loads(archive.read('fabric.mod.json'))['id']
            except (KeyError,ValueError): continue
            if not mid.startswith('kaleidoscope_') and mid not in server_ids: continue
        cp(jar)
if o.zstdnet:
    cp(first((INSTALL/'mods').glob('zstdnet-*.jar')))
if o.kind=='server' and (o.pack or o.zstdnet):
    # Never let the addon's auto takeover or public listener defaults escape a disposable test.
    config=d/'config/zstdnet-server.properties'
    config.parent.mkdir(exist_ok=True)
    if not config.exists():
        config.write_text('enabled=false\nauto_takeover=false\nvoice_chat_passthrough=false\n')
if o.jade:
    cp(first((INSTALL/'mods').glob('*Jade-mc26.2-Fabric-*.jar')))
if o.ftb:
    for jar in (INSTALL/'mods').glob('*.jar'):
        if jar.name.startswith(('ftb-library-', 'ftb-teams-', 'ftb-quests-', 'architectury-', 'quest_enhance-', 'hpslib-')): cp(jar)
if o.browser:
    assert o.kind == 'client'
    cp(cached('mezz.jei','jei-26.2-fabric',o.jei_version) if o.jei_version else
       first((INSTALL/'mods').glob('*jei-26.2-fabric-*.jar')))
    cp(first((INSTALL/'mods').glob('modernfix-*.jar')))
if o.dynamic_fps:
    assert o.kind=='client' and o.fixture and not o.pack
    cp(first((INSTALL/'mods').glob('*dynamic-fps-*-fabric.jar')))
if o.menu:
    installed=list((INSTALL/'mods').glob('*modmenu-20.0.5.jar'))
    if o.menu=='20.0.5' and installed: cp(first(installed))
    else: cp(cached('maven.modrinth' if o.menu=='20.0.0' else 'com.terraformersmc','modmenu',o.menu))
if o.kind=='game' or o.fixture:
    cp(PROBE)
cpstring=':'.join(classpath)
j=['java','-Xmx'+('5G' if o.pack else '2304M'),'-XX:ActiveProcessorCount=4','-Dfile.encoding=UTF-8',
   '-Djava.awt.headless=true','-Dfabric.gameJarPath='+str(game),'-Dcloudvinyl.stage='+o.stage,
   '--enable-native-access=ALL-UNNAMED','-cp',cpstring]
if o.kind=='game':
    import xml.etree.ElementTree as ET
    pom=first((LIB/'net.fabricmc.fabric-api/fabric-api'/(o.api+'+26.2')).glob('*/*.pom'))
    module=next(n.findtext('{*}version') for n in ET.parse(pom).findall('.//{*}dependency') if n.findtext('{*}artifactId')=='fabric-gametest-api-v1')
    cp(cached('net.fabricmc.fabric-api','fabric-gametest-api-v1',module))
    j+=['-Dfabric-api.gametest','-Dfabric-api.gametest.report-file='+str(d/'report.xml')]
if o.kind!='client':
    (d/'server.properties').write_text(f'server-ip=127.0.0.1\nserver-port={o.port}\nonline-mode=false\nenforce-secure-profile=false\nlevel-type=minecraft:flat\ngenerator-settings={{"layers":[{{"block":"minecraft:bedrock","height":1}},{{"block":"minecraft:dirt","height":2}},{{"block":"minecraft:grass_block","height":1}}],"biome":"minecraft:plains"}}\ngenerate-structures=false\nview-distance=5\nsimulation-distance=4\nspawn-protection=0\nspawn-monsters=false\ndifficulty=peaceful\nmax-tick-time=120000\n')
    if o.kind=='server' and os.environ.get('CV_ACCEPT_EULA')=='true': (d/'eula.txt').write_text('eula=true\n')
    j+=['net.fabricmc.loader.impl.launch.knot.KnotServer','nogui']
else:
    if o.pack:
        j+=['-Dsun.net.client.defaultConnectTimeout=5000','-Dsun.net.client.defaultReadTimeout=10000']
    (d/'options.txt').write_text('lang:zh_cn\ntutorialStep:none\npauseOnLostFocus:false\nrenderDistance:5\nsimulationDistance:5\nguiScale:2\nmaxFps:30\nenableVsync:false\nonboardAccessibility:false\nskipMultiplayerWarning:true\nsoundCategory_music:0.0\n')
    if os.getenv("CV_MAX_FPS") and o.fixture:
        target=int(os.environ["CV_MAX_FPS"])
        settings=d/'options.txt'
        settings.write_text(settings.read_text().replace("maxFps:30","maxFps:"+str(target)))
    j+=['net.fabricmc.loader.impl.launch.knot.KnotClient','--version','26.2','--gameDir',str(d),'--assetsDir',str(LOOM/'assets'),
       '--assetIndex','26.2-32','--accessToken','0','--username',o.user,'--width',str(o.width),'--height',str(o.height)]
    if os.getenv("CV_GRAPHICS_API") and o.fixture:
        backend=os.environ["CV_GRAPHICS_API"].upper()
        if backend not in ("VULKAN","OPENGL"): raise ValueError("Unknown graphics API")
        j+=['--graphicsBackend',backend]
        if backend=='VULKAN' and os.getenv('CV_VK_VALIDATION')=='1':
            j+=['--vulkanValidation']
    if o.connect: j+=['--quickPlayMultiplayer',f'127.0.0.1:{o.port}']
    if o.singleplayer: j+=['--quickPlaySingleplayer','pause']
    if o.minimal_particles:
        with (d/'options.txt').open('a') as options: options.write('particles:2\n')
    if o.directional:
        with (d/'options.txt').open('a') as options: options.write('directionalAudio:true\n')
    os.environ['ALSOFT_DRIVERS']='null'
    if o.capture_noise:
        with (d/'options.txt').open('a') as options:
            for category in ('weather','block','hostile','neutral','player','ambient','voice','ui'):
                options.write(f'soundCategory_{category}:0.0\n')
        conf=d/'alsoft.conf'
        conf.write_text('[general]\nchannels = stereo\nfrequency = 48000\nsample-type = int16\ndither = false\n'
                        '[wave]\nfile = mix.wav\nbformat = false\n')
        os.environ.update(ALSOFT_CONF=str(conf),ALSOFT_DRIVERS='wave')
    os.environ.pop('WAYLAND_DISPLAY',None)
os.chdir(d)
os.execvp(j[0],j)
