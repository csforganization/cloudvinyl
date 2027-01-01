"""Verify the exact tested artifact and create portable, repeatable release files."""
from hashlib import sha256
from base64 import b64decode
from html.parser import HTMLParser
from io import BytesIO
from itertools import product
from pathlib import Path
from tempfile import TemporaryDirectory
from urllib.parse import quote, unquote, urlsplit
from xml.etree import ElementTree as ET
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo
import json
import math
import re
import shutil
import statistics
import struct
import wave

from acoustic_profiles import FROZEN_105, PROFILES
from artifacts import ROOT, VERSION, JAR, SERVER_JAR, PROBE, OPTIONAL_PROBES, PRESETS_BASELINE, PREVIOUS_RELEASE, probe_entries
from build_native import TARGETS,LIBS,JAVA,filename,registry
DOCS = ROOT / 'docs'
EVIDENCE = DOCS / 'evidence'
BASE = f'CloudVinyl-{VERSION}'
SIDES = {JAR: 'client', SERVER_JAR: 'server'}
DIST = ROOT / 'dist' / VERSION
WRAPPER = ROOT / 'gradle/wrapper/gradle-wrapper.jar'
NATIVE = ('.dll','.so','.dylib','.jnilib','.exe')
SOUND = ('.flac', '.ogg', '.mp3', '.m4a', '.wav', '.pcm', '.aac', '.mid', '.opus')


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def digest(path):
    return sha256(path.read_bytes()).hexdigest()


def check_inlay(jar):
    base = 'assets/cloudvinyl/'
    cube = json.loads(jar.read(base + 'models/block/collector_jukebox.json'))
    require(cube['parent']=='minecraft:block/jukebox' and
            cube['textures']=={'brass':'cloudvinyl:block/collector_inlay'}, 'Retain the vanilla texture references')
    require(jar.read(base+'textures/block/collector_inlay.png')[16:24]==bytes.fromhex('0000004000000040'),
            '64px rivet and slot inlay')
    # Check all 6,144 half-pixel cells. Every face must have one layer with full coverage,
    # including where the brass meets the unmodified grille and record slot.
    faces={name:{} for name in ('north','south','west','east','up','down')}
    for part in cube['elements']:
        x,y,z=part['from']
        X,Y,Z=part['to']
        require(0<=x<X<=16 and 0<=y<Y<=16 and 0<=z<Z<=16,part)
        for name,face in part['faces'].items():
            require(face=={'texture':face['texture'],'cullface':name},name)
            a,b,c,d,outer={
                'north':(16-X,16-Y,16-x,16-y,z==0),'south':(x,16-Y,X,16-y,Z==16),
                'west':(z,16-Y,Z,16-y,x==0),'east':(16-Z,16-Y,16-z,16-y,X==16),
                'up':(x,z,X,Z,Y==16),'down':(x,16-Z,X,16-z,y==0)
            }[name]
            require(outer, name+' inlay must be flush')
            require(all(int(2*i)==2*i for i in (a,b,c,d)), 'Non-aligned inlay')
            a,b,c,d=(int(i*2) for i in (a,b,c,d))
            for cell in product(range(a,c),range(b,d)):
                require(cell not in faces[name], name+' overlapping regions')
                faces[name][cell]=face['texture']
    for name,actual in faces.items():
        expected={point:'#top' if name=='up' else '#side' for point in product(range(32),repeat=2)}
        if name=='up':
            expected.update({(x,z):'#brass' for x,z in product(range(13,19),range(5,27))
                             if x in (13,18) or z in (5,26)})
        elif name!='down':
            expected.update({(x,y):'#brass' for x,y in product((2,3,28,29),repeat=2)})
        require(expected==actual,'Unexpected changes on '+name)


def check_machine(jar):
    base='assets/cloudvinyl/'
    variants=json.loads(jar.read(base+'blockstates/engraver.json'))['variants']
    require(len(variants)==16,'Four phases in four directions')
    for phase in ('empty','bound','working','ready'):
        for index,facing in enumerate(('north','east','south','west')):
            v=variants['facing='+facing+',phase='+phase]
            model='engraver'+('' if phase=='empty' else '_'+phase)
            require(v=={'model':'cloudvinyl:block/'+model,'y':index*90},v)
            require(base+'models/block/'+model+'.json' in jar.namelist(),model)
        for part in ('deck','front'):
            path=base+'textures/block/engraver_'+part+'_'+phase+'.png'
            raw=jar.read(path)
            width,height=(int.from_bytes(raw[i:i+4],'big') for i in (16,20))
            anim=path+'.mcmeta'
            if phase=='working':
                require(height>width and height%width==0 and
                    json.loads(jar.read(anim))['animation']['frametime']==2,path)
            else: require(width==height and anim not in jar.namelist(),path)
    for name in ('EngraverBlockEntity','client/RoomReverb','client/RoomSampler','music/PlaybackPlan',
                 'client/VoxelRay','client/AcousticField','client/AcousticScene','client/AcousticPaths',
                 'client/ClientPlatform','client/PlaybackQueue','client/PlaybackRetry'):
        require('dev/limao/cloudvinyl/'+name+'.class' in jar.namelist(),name)

def check_tables(jar):
    from PIL import Image
    base='assets/cloudvinyl/'
    paths=set(jar.namelist())
    for name in ('binder','channel_station','unsealer'):
        models=json.loads(jar.read(base+'blockstates/'+name+'.json'))['variants']
        require(len(models)==16,name+' states')
        for phase in ('empty','loaded','working','ready'):
            which=name+('' if phase=='empty' else '_'+phase)
            require(base+'models/block/'+which+'.json' in paths,which)
            for i,face in enumerate(('north','east','south','west')):
                require(models[f'facing={face},phase={phase}']==dict(model='cloudvinyl:block/'+which,y=i*90),which)
            for side in ('deck','front'):
                file=base+f'textures/block/{name}_{side}_{phase}.png'
                with Image.open(BytesIO(jar.read(file))) as pic:
                    if phase=='working':
                        frames=[pic.crop((0,y,16,y+16)).tobytes() for y in range(0,256,16)]
                        require(pic.size==(16,256) and len(set(frames))>=2 and
                                json.loads(jar.read(file+'.mcmeta'))['animation']['frametime']==2,file)
                    else:
                        require(pic.size==(16,16) and file+'.mcmeta' not in paths,file)
        require(base+'items/'+name+'.json' in paths and 'data/cloudvinyl/loot_table/blocks/'+name+'.json' in paths,name)
    lights=json.loads(jar.read(base+'blockstates/spotlight.json'))['variants']
    require(len(lights)==12, 'Spotlight mounts')
    for face,(x,y) in zip(('up','down','north','east','south','west'),((0,0),(180,0),(90,0),(90,90),(90,180),(90,270))):
        for lit,suffix in [('false',''),('true','_lit')]:
            model='spotlight'+suffix
            require(lights['facing='+face+',lit='+lit]==dict(model='cloudvinyl:block/'+model,x=x,y=y),face)
            textures=json.loads(jar.read(base+'models/block/'+model+'.json'))['textures']
            require(textures['indicator']=='cloudvinyl:block/spotlight_indicator'+suffix,'Lamp indicator')
            for part in ('indicator','base','lens','pivot','vents'):
                texture=base+'textures/'+textures[part].split(':')[1]+'.png'
                with Image.open(BytesIO(jar.read(texture))) as img:
                    require(img.size==(16,16),texture)
    require(base+'items/spotlight.json' in paths and 'data/cloudvinyl/loot_table/blocks/spotlight.json' in paths,'Lamp item')
    for name in ('shaft','mist','glow','pool','spotlight'):
        with Image.open(BytesIO(jar.read(base+'textures/entity/'+name+'.png'))) as img:
            require(img.size==((64,16) if name=='spotlight' else (128,128)),name)
            if name!='spotlight':
                lo,hi=img.convert('RGBA').getchannel('A').getextrema()
                require(lo==0 and hi>0,name+' fade')
    for filename in ('airlight.vsh','airlight.fsh','projector.vsh','projector.fsh','layer.fsh'):
        name=base+'shaders/core/'+filename
        shader=jar.read(name)
        require(shader==(ROOT/'client/src/main/resources'/name).read_bytes()
                and b'void main()' in shader and b'#version 330' in shader,name)
        if filename.endswith('.fsh'):
            require(b'<cloudvinyl:stage_depth.glsl>' in shader,name+' missing depth filter')
    depth=base+'shaders/include/stage_depth.glsl'
    require(jar.read(depth)==(ROOT/'client/src/main/resources'/depth).read_bytes(),depth)
    for item in ('record','collector'):
        name=item+'_master'
        baked=json.loads(jar.read(base+'items/'+name+'.json'))['model']
        model=json.loads(jar.read(base+'models/item/'+name+'.json'))
        require(baked['model']=='cloudvinyl:item/'+name and len(baked['tints'])==3
                and baked['tints'][1]['type']=='minecraft:custom_model_data'
                and model['textures']=={'layer0':'cloudvinyl:item/'+item,'layer1':'cloudvinyl:item/label',
                                        'layer2':'cloudvinyl:item/master'},name)
    with Image.open(BytesIO(jar.read(base+'textures/item/master.png'))) as crown:
        require(crown.size==(32,32) and crown.convert('RGBA').getchannel('A').getextrema()==(0,255),'Master crown')
    receiver=json.loads(jar.read(base+'items/receiver.json'))['model']
    require(receiver['model']=='cloudvinyl:item/receiver' and base+'models/item/receiver.json' in paths,'Receiver model')
    with Image.open(BytesIO(jar.read(base+'textures/item/receiver.png'))) as chain:
        require(chain.size==(32,32) and chain.convert('RGBA').getchannel('A').getextrema()==(0,255),'Receiver link')
    for m in (1,3,4,5,7,20,21,23):
        for bit in (0,8):
            model=json.loads(jar.read(base+f'models/block/marked_{m+bit}.json'))
            expected={key for k,key in [(1,'lock'),(2,'loop'),(4,'master' if m&16 else 'link')] if m&k}
            require(model['parent']=='minecraft:block/jukebox' and set(model['textures'])==
                expected|({'brass'} if bit else set()),'Unexpected jukebox marks')
            for key in expected:
                require(model['textures'][key]=='cloudvinyl:block/mark_'+key and
                        base+'textures/block/mark_'+key+'.png' in paths,key)
                directions=[face for piece in model['elements'] for face,v in piece['faces'].items() if v['texture']=='#'+key]
                require(sorted(directions)==['east','north','south','west'],key)
    for lang in ('zh_cn','en_us'):
        labels=json.loads(jar.read(base+'lang/'+lang+'.json'))
        require(all(labels.get(key) for key in ('item.cloudvinyl.receiver','cloudvinyl.channel.receiver',
            'cloudvinyl.receiver_binding','cloudvinyl.receiver_owner','cloudvinyl.break_warning')),lang+' receiver')
        for key,title in [('binder','铭刻台'),('channel_station','调谐台'),('unsealer','解印台'),('spotlight','射灯')]:
            require(labels['config.jade.plugin_cloudvinyl.'+key] and
                    (lang!='zh_cn' or labels['block.cloudvinyl.'+key]==title),title)
    for key in ('StationEntity','StationBlock','DiscProtection','ChannelClocks','Stamp','BaseRecipe',
                'Receiver','TuningPlan','TuningPanel','MasterSessions','client/TunerScreen','client/PlaybackRetry',
                'AudioFiles','AudioStore','AudioWire','SpotlightBlock','SpotlightEntity','music/AudioRef',
                'client/CustomMedia','client/AudioClient','client/CustomMusicScreen','client/DirectAudio','client/WaveFile',
                'client/EquipmentScreen','client/StageSettingsScreen','client/LightFootprint','client/StageOptics','client/FragmentedAac',
                'client/SpotlightRenderer','client/BeamShader','client/BeatTrack','client/DanceStage','compat/OpenYsmHud',
                'client/LightGrid','client/LampMesh','client/AacBits','client/StageDepth','client/BeamView','client/ReceiverPlane',
                'client/AcousticMaterial','client/AcousticDebug','client/BlockAcoustics','client/DirectionalBass',
                'client/TunedAudio','client/TunedAudio$Group','client/TunedAudio$Pages'):
        require('dev/limao/cloudvinyl/'+key+'.class' in paths,key)

def check_jar():
    with ZipFile(JAR) as jar:
        require(jar.testzip() is None, 'Damaged jar')
        meta = json.loads(jar.read('fabric.mod.json'))
        require((meta['id'], meta['version'], meta['environment']) == ('cloudvinyl', VERSION, 'client'), meta)
        require(meta['depends'] == {'fabricloader': '>=0.19.3', 'minecraft': '26.2',
                                    'java': '>=25', 'fabric-api': '*'}, meta['depends'])
        require(meta['suggests'] == {x: '*' for x in ('modmenu', 'ftbquests', 'ftblibrary', 'jade', 'jei', 'zstdnet')}, meta['suggests'])
        for entry in ('main', 'client', 'modmenu', 'jei_mod_plugin', 'jade'):
            for name in meta['entrypoints'][entry]:
                path = name.replace('.', '/') + '.class'
                require(int.from_bytes(jar.read(path)[6:8], 'big') == 69, path)
        libs = {'META-INF/jars/jlayer-1.0.1.4.jar':'javazoom/jl/decoder/Decoder.class',
                'META-INF/jars/jaad-0.9.4.jar':'net/sourceforge/jaad/aac/Decoder.class',
                'META-INF/jars/jflac-codec-1.5.2.jar':'org/jflac/FLACDecoder.class'}
        require(sorted(j['file'] for j in meta['jars']) == sorted(libs), meta['jars'])
        notice = 'META-INF/licenses/cloudvinyl/'
        require(all(name in jar.read(notice + 'NOTICE.txt') for name in (b'JLayer',b'JAAD',b'jFLAC')), 'Decoder notice absent')
        require(b'Apache License' in jar.read(notice + 'Apache-2.0.txt'), 'Apache license absent')
        require(b'Version 2.1' in jar.read(notice + 'LGPL-2.1.txt'), 'LGPL absent')
        mixins = json.loads(jar.read('cloudvinyl.mixins.json'))
        require({'JukeboxMixin','VillagerMixin','JukeboxUseMixin'} == set(mixins['mixins']), 'Server mixins')
        require({'SoundEngineMixin', 'CreativeTabsAccessor', 'ContainerAccessor', 'PauseMixin', 'ChannelMixin', 'ChunkForgetMixin',
                 'AcousticBlockMixin','AcousticKeysMixin','RecordTitleMixin','LibraryMixin','StaticSoundMixin','SubtitleLayoutMixin','SubtitleRowAccessor','SubtitleOverlayAccessor','HudSubtitleAccessor',
                 'StageRenderMixin','StagePipelineMixin','StageDepthMixin','DanceModelMixin','DanceCameraMixin','DanceHudMixin',
                 'AacLookupMixin'} <= set(mixins['client']), 'Client mixins')
        for name in mixins['mixins'] + mixins['client']:
            require(mixins['package'].replace('.', '/') + '/' + name + '.class' in jar.namelist(), name)
        for lang in ('zh_cn','en_us'):
            text=json.loads(jar.read(f'assets/cloudvinyl/lang/{lang}.json'))
            require('config.jade.plugin_cloudvinyl.engraver' in text and all('cloudvinyl.jade.'+k in text
                for k in ('empty','bound','working','time','ready','failed','retry','voice_retry')),lang+' Jade text')
            require(all(text.get('cloudvinyl.route.'+k) for k in
                    ('light','direct','edge','reflected','transmitted','unknown')),lang+' paths')
            for key in ('jukebox','preview'):
                value=text['subtitles.cloudvinyl.'+key]
                require('%1$s' in value and '%2$s' in value,lang+' subtitles')
        require('assets/cloudvinyl/textures/gui/controls.png' in jar.namelist(), 'UI icon sheet')
        check_inlay(jar)
        check_machine(jar)
        check_tables(jar)
        resources=ROOT/'client/src/main/resources'
        table='dev/limao/cloudvinyl/acoustics/channel.csv'
        notices='META-INF/licenses/cloudvinyl/'
        coefficients=jar.read(table)
        require(sha256(coefficients).hexdigest()=='0a4e4347a4352e8ca05a715b4a907027024b1e74fd68a8cf8195af5a12b2d03e'
                and sum(1 for line in coefficients.splitlines() if not line.startswith(b'#'))==122,'Channel data')
        for resource in (table,notices+'Channel.txt',notices+'GPL-3.0.txt',notices+'NOTICE.txt'):
            require(jar.read(resource)==(resources/resource).read_bytes(),resource)
        require(b'257ba0c2a2787f78df7703f6d6333be6add574f7' in jar.read(notices+'Channel.txt')
                and b'GNU GENERAL PUBLIC LICENSE' in jar.read(notices+'GPL-3.0.txt')
                and b'Channel.txt' in jar.read(notices+'NOTICE.txt'),'Material origin and licence')
        relative='dev/limao/cloudvinyl/natives/'
        approved={relative+filename(k) for k in TARGETS}
        require(len(approved)==8 and approved=={n for n in jar.namelist() if n.lower().endswith(NATIVE)},'DSP allowlist')
        hashes={k:digest(LIBS/filename(k)) for k in TARGETS}
        require(JAVA.read_text()==registry(hashes),'Stale DSP registry')
        table=jar.read('dev/limao/cloudvinyl/client/NativeBinaries.class')
        for k in TARGETS:
            require(jar.read(relative+filename(k))==(LIBS/filename(k)).read_bytes() and hashes[k].encode() in table,k)
        # Compare the actual classes as well as screening for test-only names.
        test_classes = {key for key in probe_entries(PROBE) if key.endswith('.class')} | OPTIONAL_PROBES
        require(test_classes.isdisjoint(jar.namelist()), 'Game test classes in client')
        for name in jar.namelist():
            if name in approved:continue
            require(not name.lower().endswith(SOUND + NATIVE + ('.java', '.log', '.zip')), name)
            require(not name.endswith('.jar') or name in libs, name)
            if name.endswith('.class'):
                # AcousticPaths.Probes counts world reads in the production path tracer.
                production_sampler = name == 'dev/limao/cloudvinyl/client/AcousticPaths$Probes.class'
                require(name.startswith('dev/limao/cloudvinyl/') and (production_sampler or not any(
                    token in name for token in ('/test/', 'Probe', 'LoopbackAudio', 'GrantCheck', 'Fixture', 'RoomLab', 'ReverbBenchmark'))), name)
            if name.endswith(('.json', '.mcmeta')):
                json.loads(jar.read(name))
        for lib, decoder in libs.items():
            with ZipFile(BytesIO(jar.read(lib))) as nested:
                require(decoder in nested.namelist(), lib)
                require(not any(n.lower().endswith(SOUND + NATIVE) for n in nested.namelist()), lib)
        with ZipFile(SERVER_JAR) as server:
            require(server.testzip() is None,'Damaged server jar')
            require(test_classes.isdisjoint(server.namelist()), 'Game test classes in server')
            require(table not in server.namelist() and not any('/acoustics/' in n for n in server.namelist()),
                    'Only the client needs the acoustic table')
            host=json.loads(server.read('fabric.mod.json'))
            require((host['id'],host['version'],host['environment'])==('cloudvinyl', VERSION, 'server'),host)
            require(host['depends']==meta['depends'] and host['entrypoints']=={'main':meta['entrypoints']['main']}
                    and not host.get('jars'),host)
            require(host['suggests']=={k:'*' for k in ('ftbquests','ftblibrary','zstdnet')},host)
            for required in ('compat/ZstdNetLink','AudioStore','AudioFiles','AudioWire','SpotlightEntity','SpotlightBlock','StationEntity','music/AudioRef'):
                require('dev/limao/cloudvinyl/'+required+'.class' in server.namelist(),required)
            common=json.loads(server.read('cloudvinyl.mixins.json'))
            require(common['mixins']==mixins['mixins'] and 'client' not in common,common)
            require('data/cloudvinyl/jukebox_song/stream.json' in server.namelist(),'Missing server data')
            for name in server.namelist():
                require(not name.startswith('assets/') and not name.lower().endswith(
                    SOUND+NATIVE+('.jar','.zip','.log','.java')),name)
                if name.startswith('data/') or name.endswith('.class'):
                    require(server.read(name)==jar.read(name),'Integrated server drift '+name)
                if name.endswith('.class'):
                    require(name.startswith('dev/limao/cloudvinyl/') and not any(token in server.read(name) for token in
                        (b'/client/',b'snownee/jade',b'mezz/jei',b'song/enhance/player/url',b'connectMedia',
                         b'javazoom/',b'jflac/',b'net/sourceforge/jaad',b'org/lwjgl/')),name)
    for file in SIDES:
        print('Verified',file.name,digest(file))


def check_examples(reports,embedded):
    """Match every button and drawing to its own OpenAL recording and routing observations."""
    lab=reports['room-lab']['samples']
    record=reports['path-examples']
    stereo=record['clips']
    expected={'open':'DIRECT','closed':'TRANSMITTED','solid':'TRANSMITTED','over':'REFLECTED',
              'east':'EDGE','west':'EDGE','corner':'EDGE','blockedCorner':'TRANSMITTED'}
    require(record['sourceSha256']==lab['personalOff']['sha256'] and record['strength']==.65 and
            record['sampleRate']==48000 and len(record['checks'])==4,'Offline dry source')
    require(record['geometry']==dict(floor=-60,ceiling=-52,wallTop=-57,source=[.5,-59.5,2.5]),
            'Matched room and side view')
    require(len(lab)==23 and len(stereo)==32 and len(embedded)==55 and
            {c['key'] for c in embedded}==set(lab)|set(stereo),'Offline comparison count')
    for hrtf,name in [(False,'plain'),(True,'hrtf')]:
        requests=record['requests'][name]
        require(requests['/signal/900033/pulse.flac']==requests['/api/song/enhance/player/url']==1 and
                all(v==1 for v in requests.values()) and sum(k.startswith('/signal/') for k in requests)==1,name)
        cursors=set()
        for tracing,scene in product((False,True),expected):
            key=scene+('' if tracing else 'Light')+('Hrtf' if hrtf else '')
            clip=stereo[key]
            route=expected[scene] if tracing else None
            cursors.add(clip['cursor'])
            require((clip['scene'],clip['hrtf'],clip['tracing'],clip['route'])==(scene,hrtf,tracing,route) and
                    (clip['turn'] is not None)==(route in ('EDGE','REFLECTED')),key+' geometry')
            require(clip['listener']==stereo[scene]['listener'] and abs(clip['radius']-clip['physical'])<.001,
                    key+' co-located listeners and gain')
            if scene in ('east','west'):
                pan=clip['panDb']*(1 if scene=='west' else -1)
                require(pan>1 if tracing else abs(pan)<.6,key+' pan')
            if route=='REFLECTED':
                require(abs(clip['turn'][1]-record['geometry']['ceiling'])<.01 and clip['extraMs']>10,
                        'Ceiling reflection')
        require(len(cursors)==1,name+' changed cursor')
    log=(EVIDENCE/'path-examples.txt').read_text()
    require(log.count('directional=true hrtf=true hrtfStatus=1')==16 and
            log.count('directional=false hrtf=false hrtfStatus=0')==16 and
            log.count('PASS pointer pathTracing')==2,'Comparison device states')
    for item in embedded:
        key=item['key']
        path=key in stereo
        encoded=item['wav']+'A'*item['silence']
        pcm=b64decode(encoded+'='*(-len(encoded)%4),validate=True)
        require(bool(item.get('path'))==path and
                sha256(pcm).hexdigest()==(stereo if path else lab)[key]['sha256'],key)
        with wave.open(BytesIO(pcm)) as w:
            require(w.getparams()[:4]==(2 if path else 1,2,48000,144000),key+' sample format')
            if path:
                entry=stereo[key]
                require(all(item[k]==entry[k] for k in ('scene','tracing','hrtf','listener','turn')),
                        key+' scene selector')
                left=right=peak=0
                for x,y in struct.iter_unpack('<hh',w.readframes(w.getnframes())):
                    left+=x*x
                    right+=y*y
                    peak=max(peak,abs(x),abs(y))
                sealed=entry['tracing'] and entry['scene']=='blockedCorner'
                if sealed:
                    require(peak<stereo[key.replace('blockedCorner','corner')]['peak']*.1,key+' sealed corner')
                require((16 if sealed else 900)<peak==entry['peak']<32767 and item['left']==round(100*left/(left+right)) and
                        entry['stereo']==[round((v/144000)**.5,4) for v in (left,right)],key+' stereo energy')

def check_rooms(reports):
    quality=reports['quality']
    rows=quality['samples']
    levels=quality['output']
    lab=reports['room-lab']['samples']
    demo=(DOCS/'环境试听.html').read_text(encoding='utf8')
    require(quality['sha256'] in demo and 'media-src data:' in demo,'Matching offline page')
    embedded=json.loads(re.search(r'const rows=(\[.+?\]);\n',demo)[1])
    check_examples(reports,embedded)
    require(len(quality['checks'])==13,'Missing quality or room checks')
    def voice(key):return rows[key]['voices']['0']
    stable=voice('outside')['cursor']
    for k,scene in {'outside':'FIELD','forest':'FOREST','cliff':'CLIFF','hall':'HALL',
                    'cave':'CAVE','tunnel':'TUNNEL','wood':'ROOM','stone':'ROOM','wool':'ROOM','dive':'WATER'}.items():
        v=voice(k)
        require(v['dsp'] and v['room']['space']==scene and v['cursor']==stable,k)
        if k!='dive':
            require(abs(levels[k]['peak']/levels['outside']['peak']-1)<.03,k+' direct path')
    for key in ('skylight','beam','glassDoor','hallJava','hallNative','hallFull','hallReset'):
        require(voice(key)['room']['space']=='HALL' and voice(key)['cursor']==stable and voice(key)['dsp'],key)
    require(all(voice(k)['materialRoom']['space']==voice(k)['processedSpace']=='HALL'
                and rows[k]['strength']==.65 and voice(k)['room']['wet']==voice('hall')['room']['wet']
                for k in ('hall','hallJava','hallNative','hallReset')),'Stable emitter, listener and reset response')
    require(voice('hallJava')['backend']=='Java' and voice('hallNative')['backend'] in ('AVX2','NEON','SSE2') and
            abs(levels['hallJava']['lateEnergy']/levels['hall']['lateEnergy']-1)<.01 and
            levels['hallFull']['lateEnergy']>2*levels['hall']['lateEnergy'] and
            abs(levels['hallFull']['peak']-levels['hall']['peak'])<=1,'Same direct sound with stronger reflections')
    comparison=reports['room-lab']['comparison']
    reference=json.loads((ROOT/'tools/dsp/hall-reference.json').read_text())
    require(comparison['previousJar']==reference['jarSha256'] and comparison['windowMs']==[240,580] and
            all(lab[name]['sha256']==p['wavSha256'] for name,p in reference['profiles'].items()) and
            all(comparison[k]['energyRatio']>4 for k in ('synthetic65','synthetic100','inGame65')),'Hall comparison')
    require(voice('hallCorner')['room']['space']=='HALL' and
            voice('hallCorner')['room']['pattern']['a']<voice('hall')['room']['pattern']['a'],'Early returns')
    require(levels['underwater']['peak']<levels['outside']['peak']*.35,'Immersion')
    require(levels['outside']['after40ms']==0 and levels['cliff']['after40ms']>levels['forest']['after40ms']>0,
            'Open-air returns')
    require(levels['wool']['tailEnergy']<levels['wood']['tailEnergy']<levels['stone']['tailEnergy'],'Material order')
    require(lab['cave']['midSeconds']>lab['hall']['midSeconds']>lab['stone']['midSeconds'],'Decay order')
    require(levels['cave']['lateEnergy']>levels['hall']['lateEnergy']>levels['tunnel']['lateEnergy']
            and voice('cave')['materialRoom']['space']=='CAVE' and voice('cave')['materialRoom']['depth']==43,
            'Late rock energy and matching source survey')
    hall=lab['hall']
    require(hall['lowSeconds']>hall['midSeconds']>hall['highSeconds'] and
            1.5<hall['midSeconds']<2.4,'Hall spectral decay')
    require(levels['personalOff']['tailPeak']<3 and not voice('personalOff')['dsp'],'Local bypass')
    for client in ('a','b'):
        require(not voice('serverOff'+client)['dsp'] and voice('serverOn'+client)['dsp'],'Server policy')
        mixed=rows['mixedSeven'+client]['voices'].values()
        require(len(mixed)==7 and len({r['window'] for r in mixed})==1 and
                sum(r['dsp'] for r in mixed)==5 and all(r['dsp']==r['collector'] for r in mixed),'Seven channels')
        multi=rows['editions'+client]['voices'].values()
        require({(r['collector'],r['codec'],r['bitrate']) for r in multi}==
                {(True,'MP3',320000),(False,'M4A',64000)},'Edition tier selection')
        require(len({r['session'] for r in rows['sameFile'+client]['voices'].values()})==1,'Collapsing duplicate files')
    bench=reports['reverb-benchmark']
    require(bench['result']=='pass' and {(r['hz'],r['channels']) for r in bench['runs']}==
        set(product([44100,48000,96000,192000],[1,7])),'DSP benchmark')
    require(all(0<r['medianMs']<=r['p95Ms']<bench['pageMs'] for r in bench['runs']),'PCM processing deadline')
    machine=reports['engraver']
    require(len(machine['times'])>=4 and all(0<t<=300 for t in machine['times']),'Observed engraving timers')
    require(all(any(s.startswith(k) for s in machine['states']) for k in ['EMPTY','BOUND','WORKING','READY']),'Phases')
    detail=reports['screenshots']['engraverDetail']
    require(detail['sha256']==digest(EVIDENCE/'engraver-detail.png') and
            len({reports['screenshots']['images'][k]['sha256'] for k in detail['sources']})==4,'Machine appearance')

def phase_spread(reading,keys=None):
    times=[1000*v['sample']/v['rate'] for x,v in reading.items() if keys is None or int(x) in keys]
    return round(max(times)-min(times),5)

def check_ceiling(reports):
    before=json.loads((EVIDENCE/'baseline/ceiling-previous.json').read_text())
    after=reports['ceiling']
    require(before['result']=='baseline' and before['fixture']==after['fixture'] and
            before['sha256']!=after['sha256'] and before['serverSha256']!=after['serverSha256'],
            'Ceiling comparison must use two distinct builds of the same scenario')
    old=before['scenes']['face']['ear']
    require(old['space']=='ROOM' and old['height']==1 and before['arrays']['seven']['spreadMs']>5
            and abs(before['arrays']['late']['stereoLagMs'])>5,'Ceiling/array regression baseline')
    for scene in ('face','ground','high','embedded','under','shade','open','room'):
        row=after['scenes'][scene]
        space,height={'shade':('CLIFF',14),'open':('FIELD',None),'room':('ROOM',4)}.get(scene,('HALL',14))
        require(row['ear']['space']==space and (height is None or row['ear']['height']==height)
                and len(row['voices'])==1 and all(v['dsp'] and v['processedSpace']==space for v in row['voices'].values()),
                'Listener and actual DSP '+scene)
    source=after['scenes']['embedded']['voices']['0']['materialRoom']
    require((source['width'],source['height'],source['space'])==(31,14,'HALL'),'Flush ceiling room')
    cost=after['cost']
    require(cost['ticks']>=35 and 0<cost['maxReads']<=2048 and cost['idle']>0 and len(after['checks'])>=7,
            'Ceiling sampling budget')
    log=(EVIDENCE/'ceiling.txt').read_text()
    measured=[json.loads(line.split('CV_TEST heads=',1)[1]) for line in log.splitlines() if 'CV_TEST heads=' in line]
    counts=dict(late=2,seven=7,six=6,reinsert=7,headphones=7,recovery=7,light=7,tracing=7,plain=7,
                **{'return':2},other=5,mixedFlac=2,mixedMp3=2,mixedRecovery=2)
    require(set(after['arrays'])==set(counts) and len(measured)==3*len(counts)+1,'Array coverage')
    for k,n in counts.items():
        record=after['arrays'][k]
        rows=record['readings']
        if k=='mixedRecovery':
            pre=measured.pop(0)
            end=rows[-1]
            require(end['19']['silence']>200 and end['-5']['silence']==0 and
                    end['-5']['sample']-pre['-5']['sample']>44100*5 and
                    all(end[x]['cursor']==pre[x]['cursor'] for x in pre),'Isolated stream interruption')
        require(len(rows)==3 and rows==measured[:3] and all(len(r)==n for r in rows),k+' source observations')
        del measured[:3]
        require(all(v['state']==4114 and 0<=v['offset']<v['queued'] and
                    (k=='mixedRecovery' or v['silence']==0) for r in rows for v in r.values()),k+' mixer state')
        require(max(phase_spread(r,{4,11} if k=='other' else None) for r in rows)==record['spreadMs']<1,k+' source phase')
        if k=='other':
            require(all(phase_spread(r,{-5,19})<1 and phase_spread(r,{-5,4})>2000 and phase_spread(r,{4,-10})>400
                        for r in rows),'Independent tuned and untuned voices')
        if k in ('late','return','mixedFlac','mixedMp3','mixedRecovery'):
            require(abs(record['stereoLagMs'])<=1 and record['correlation']>.60 and record['frames']>48000,
                    k+' stereo output')
    one={'/api/v3/song/detail':1,'/api/song/enhance/player/url':1,'/signal/900031/lossless.flac':1}
    require(after['requests']==before['requests']==one,'Seven emitters share the same audio')
    two={**one,'/api/song/enhance/player/url':2,'/signal/900031/low.m4a':1}
    all_files={**two,'/api/v3/song/detail':3,'/api/song/enhance/player/url':6,
               **{f'/signal/{song}/{name}':1 for song in (900026,900034) for name in ('low.m4a','high.mp3')}}
    # The last array is removed before a new, independent song 31 run is
    # started in the ceiling. Keep that new authorization separate.
    gap_log,separator,embedded_log=log.rpartition('CV_TEST heads=')
    require(after['mixedRequests']==two and after['afterGap']==all_files and separator and
            all(gap_log.count('CV_TEST HTTP '+path+' ')==n for path,n in all_files.items()) and
            all(embedded_log.count('CV_TEST HTTP '+path+' ')==n for path,n in one.items()) and
            log.count('CV_TEST HTTP ')==sum(all_files.values())+sum(one.values()),'Quality streams and recovery')

def check_hall_loops(reports):
    data=reports['hall-loops']
    log=(EVIDENCE/'hall-loops.txt').read_text()
    server,client=log.split('['+data['instance']+'ear]\n')
    rounds=data['rounds']
    requests={'/api/v3/song/detail':1,'/api/song/enhance/player/url':2,
              '/signal/900031/lossless.flac':1,'/signal/900031/low.m4a':1}
    require(len(rounds)==3 and data['periodMs']==20000 and len(data['checks'])==4 and
            server.count('CV_TEST DO array ')==2 and server.count(':81:20000')==7 and
            server.count(':81:20000:masterloop')==1 and server.count(':81:20000:follow')==6,
            'Three cycles with one looping master and six followers')
    require(data['requests']==requests and 'CV_TEST HTTP ' not in server and
            all(client.count('CV_TEST HTTP '+path+' 200 id=900031')==n for path,n in requests.items())
            and client.count('CV_TEST HTTP ')==sum(requests.values()),'Reuse both renditions in all cycles')
    require(data['overlay'] in client and 'labels=5 overlay=false' in data['overlay'] and
            reports['screenshots']['images']['tuned-hall.png']['instance']==data['instance']+'ear',
            'Collector-only path display')
    start,*epochs=client.split('CV_TEST DO audio')
    require(len(epochs)==3 and 'tracked=7 ready=7 channels=7 feeds=2 windows=2' in start and
            'CV_TEST DONE longframe' in epochs[0] and 'CV_TEST DO use -11' in epochs[2] and
            'id=900031 edition=true owner=VinylTest loop=true' in server and
            'deck=-11 disc=empty playing=false' in server and 'deck=11 disc=900031 playing=true' in server and
            'tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0 failed=0' in epochs[2].split('CV_TEST DO use -11')[1],
            'Stall, inventory return and final stop')
    before,after=data['beforeStop'],data['afterStop']
    ticks=[int(t) for t in re.findall(r'playing=true ticks=(\d+)',before)]
    require(len(ticks)==2 and 0<ticks[0]==ticks[1]<330 and before.count('role=MASTER')==1 and
            before.count('role=FOLLOWER')==1 and 'deck=-11 disc=empty playing=false' in after and
            'deck=11 disc=900031 playing=false ticks=0' in after and 'role=FOLLOWER' in after and
            all('CV_TEST '+line in server for line in (before+'\n'+after).splitlines()) and 0<data['stopCheckMs']<3000,
            'Stopping a master mid-cycle must leave its followers inserted and silent')
    positions={'-11','-9','-4','0','4','9','11'}
    previous={}
    for row,part in zip(rounds,epochs,strict=True):
        ids=row['cursors']
        require(row['height']==14 and set(ids)==positions and
                all(value!=previous.get(k) for k,value in ids.items()),'Each cycle uses fresh cursors')
        previous=ids
        require(part.count('relative=0 directional=true hrtf=true hrtfStatus=1')==row['hrtfVoices']==7,
                'All remaining voices use directional sound')
        rows=[json.loads(line.split('CV_TEST heads=',1)[1]) for line in part.splitlines() if 'CV_TEST heads=' in line]
        require(rows==row['readings'] and len(rows)==12 and all(set(r)==positions for r in rows),
                'Mixed-rate speaker count and observations')
        require(all(v['cursor']==ids[k] and v['rate']==(44100 if k in ('-4','9') else 48000)
                    and v['state']==4114 and 0<=v['offset']<v['queued'] and v['silence']==0
                    for r in rows for k,v in r.items()),'Active mixed-rate sources and no underrun')
        require(all(b[k]['sample']>a[k]['sample'] for a,b in zip(rows,rows[1:]) for k in positions) and
                max(map(phase_spread,rows))==row['spreadMs']<1,'Progress and phase through loop boundaries')

def check_paths(reports):
    desktop=json.loads((DOCS/'examples/client.defaults.json').read_text())
    for name in ('desktop','pojav'):
        data=reports['platforms']['runs'][name]
        require(data['fresh']['pathTracing'] and data['migrate']['pathTracing'] and
                not data['reopen']['pathTracing'] and not data['saved']['pathTracing'] and
                data['reset']==dict(desktop,beamShader=name=='desktop'),name+' preferences')
    paths=reports['paths']
    routes={'open':'DIRECT','closed':'TRANSMITTED','solid':'TRANSMITTED','east':'EDGE',
            'west':'EDGE','corner':'EDGE','blockedCorner':'TRANSMITTED'}
    readings=paths['readings']
    def voice(k):return readings[k]['voices']['0']
    levels=paths['levels']
    require(set(paths['clips'])==set(routes) and all(
        paths['clips'][k]['route']==voice(k)['route']==voice('tap'+k)['route']==r
        for k,r in routes.items()),'Stereo paths and actual routes')
    require(len({voice('tap'+k)['cursor'] for k in routes})==1 and
            len({voice(k)['cursor'] for k in readings if not k.startswith('tap')})==1,
            'Geometry change reopened audio')
    require(readings['open']['pathTracing'] and readings['restored']['pathTracing'] and
            not readings['light']['pathTracing'] and not voice('light').get('route') and
            voice('light')['room']['wet']>0,'Path toggle and fallback')
    high=lambda key:levels[key]['highLowDb']
    require(0<paths['doorMs'] and high('open')-high('closed')>1.45 and
            high('closed')-high('solid')>3 and abs(high('reopened')-high('open'))<1.2,'Door response')
    a,b=(levels[k]['panDb'] for k in ('east','west'))
    require(a*b<0 and abs(a-b)>3 and abs(levels['light']['panDb'])<.5 and
            voice('corner')['extraMs']>3,'Directionality')
    require(all(levels[k]['minRms']>12 for k in levels if k!='blockedCorner'),'Unexpected silence')
    blocked=levels['blockedCorner']
    seal=voice('blockedCorner')
    require(seal['wallMetres']>4 and seal['returnGain']==seal['room']['wet']==0 and
            blocked['decodedBytes']>96000 and 1<blocked['minRms']<=blocked['rms']<levels['corner']['rms']*.05
            and 16<paths['clips']['blockedCorner']['peak']<paths['clips']['corner']['peak']*.1,'Sealed corner')
    require(all(abs(voice(k)['radius']-voice(k)['physical'])<.001 for k in ('east','west')),
            'Acoustic path changed vanilla attenuation radius')
    times=paths['timings']
    require(all(t['ticks']>=35 and t['maxReads']<=2048 for t in times.values()) and
            times['moving']['sources']>times['stationary']['sources'] and
            times['idle']['sumReads']==times['light']['sources']==times['light']['fields']==0,
            'Acoustic sampling limits')
    require(times['moving']['p95Us']<600 and times['stationary']['p95Us']<500 and
            times['stationary']['idle']>times['stationary']['ticks']*.4,'Acoustic scheduling')
    delayed=paths['staggered']['voices'].values()
    require(len(delayed)==7 and len({v['window'] for v in delayed})==2 and
            paths['http']['/signal/900031/lossless.flac']==1 and all(n==1 for n in paths['http'].values())
            and len(paths['checks'])>=8,'Shared audio and network')
    geometry=reports['geometry']
    hw,java=geometry['hardware'],geometry['java']
    require(hw['result']==java['result']=='pass' and hw['gridBytes']==131072 and hw['samples']>=100,
            'Device measurements')
    require({r['rays'] for r in java['firstHits']}=={r['rays'] for r in hw['tests']}=={4,24,84,256,1024,2048}
            and all(0<r[k]['median']<=r[k]['p95'] for r in hw['tests'] for k in ('resident','updated','cpu')),
            'GPU comparison')
    require({(r['sources'],r['moving'],r['tracing']) for r in java['scheduler']}==
            set(product([1,7],[True,False],[True,False])) and
            all(r['maxReads']<=2048 for r in java['scheduler']),'Geometry load coverage')
    directional=reports['paths-hrtf']
    rows=directional['readings']
    require({k:r['route'] for k,r in rows.items()}==
            dict(open='DIRECT',over='REFLECTED',closed='TRANSMITTED',east='EDGE',west='EDGE')
            and len({r['cursor'] for r in rows.values()})==1 and rows['over']['extraMs']>10,
            'Real reflection path')
    require(directional['levels']['east']['panDb']<0<directional['levels']['west']['panDb'] and
            all(abs(r['radius']-r['physical'])<.001 for r in rows.values()),'Vanilla HRTF routing')
    for side,sign in [('east',-1),('west',1)]:
        on,off=(directional[group][side] for group in ('levels','withoutShelf'))
        require(off['panDb']*sign>1 and abs(on['treblePanDb']-off['treblePanDb'])<.6 and
                abs(on['rightDelayFrames']-off['rightDelayFrames'])<=1, 'HRTF compensation '+side)
        for audio in (on,off):
            require(audio['treblePanDb']*sign>3 and audio['midPanDb']*sign>1 and
                    audio['rightDelayFrames']*sign<=-3, 'HRTF direction '+side)
    require(len(directional['cursors'])==7 and directional['requests']['/api/song/enhance/player/url']==3,
            'Seven collectors and three files')
    for key,(paths,dsp) in dict(tracing=(7,7),switchToLight=(0,7),resumePaths=(7,7),bypass=(0,0),restore=(7,7)).items():
        case=directional['stalls'][key]
        require(case['cursors']==directional['cursors'] and case['requests']==directional['requests']
                and case['output']['minSectionRms']>5 and (case['paths'],case['dsp'])==(paths,dsp),key)
    log=(EVIDENCE/'paths-hrtf.txt').read_text()
    require(log.count('directional=true hrtf=true hrtfStatus=1')>=43 and log.count('DONE longframe')==5,
            'Missing real directional output')
    pulse=reports['pulse']
    prev=json.loads((EVIDENCE/'baseline/pulse-previous.json').read_text())
    require(prev['sha256']!=pulse['sha256'] and prev['result']=='baseline' and
            prev['runs'][0]['replaced']==7 and max(prev['runs'][0]['positionErrorsMs'].values()) < -1500,
            'Missing clock rollback baseline')
    require(pulse['result']=='pass' and len(pulse['runs'])==3 and pulse['windowMs']==20 and
            pulse['stallMs']==2600 and pulse['requests']['/api/song/enhance/player/url']==3 and
            sum(n for p,n in pulse['requests'].items() if p.startswith('/signal/'))==3,'Real pulse counts')
    for row in pulse['runs']:
        require(row['stallMs']>=2590 and row['queuedMs']>1500 and
                row['receiptAfterStartMs']+row['queuedMs']==row['stallMs'] and row['receiptAfterStartMs']>0
                and len(row['positionErrorsMs'])==7 and max(map(abs,row['positionErrorsMs'].values()))<60 and
                row['progress'] and row['windows']>160 and row['replaced']==row['silentWindows']==0 and
                row['minRms']>5 and row['requests']==pulse['requests'],'Pulse stalled playback')
    sample=reports['path-benchmark']
    require(sample['repeats']>=3 and sample['hz']==48000 and sample['backend']=='AVX2' and
            sample['inputs']=={k:digest(EVIDENCE/(k+'.json')) for k in ['paths','paths-hrtf']} and
            len(sample['order'])==12,'DSP profile provenance')
    require(len(sample['runs'])==5 and {(r['voices'],r['moving'],r['reserve']) for r in sample['runs']}==
            {(1,False,False),(1,True,False),(7,False,False),(7,True,False),(7,True,True)},'Short page coverage')
    for row in sample['runs']:
        require(row['frames']==sample['hz']//(8 if row['reserve'] else 14)
                and row['checked']==row['frames']*row['voices']*(sample['iterations']+sample['warmup'])*sample['repeats'],
                'Incomplete PCM comparison')
        for key in ['java','native']:
            b=row[key]
            require(len(b['trials'])==sample['repeats'] and 0<b['medianUs']<=b['p95Us']<=b['p99Us']<
                    row['frames']*1e6/sample['hz'] and b['heapBytesPerBatch']>=0,'Short DSP deadline')

def check_probes():
    manifest = json.loads((EVIDENCE/'gametest/probes.json').read_text())
    entries = manifest['entries']
    actual = digest(PROBE)
    require(OPTIONAL_PROBES <= entries.keys() and manifest['full'] != manifest['withoutFtb'], 'FTB probes')
    # Both hashes are recorded from tested builds. The optional test classes
    # are the only permitted difference and never enter either release JAR.
    if actual == manifest['withoutFtb']:
        entries = {n:h for n,h in entries.items() if n not in OPTIONAL_PROBES}
    else:
        require(actual == manifest['full'], 'Unverified game test archive')
    require(probe_entries(PROBE) == entries, 'Game test entry mismatch')
    return manifest['full']


def check_workers(reports):
    latest=reports['workers']
    old=json.loads((EVIDENCE/'baseline/workers-previous.json').read_text())
    require(old['result']=='baseline' and old['sha256']!=latest['sha256'] and latest['result']=='pass' and
            old['sha256']=='433bd587931a86fa3ed6787323863a236fc65d32ffbf037d7b8f6ee8217347e6' and
            old['serverSha256']=='17dbb01cb83fb5365f4b197c93111e9a8eb843e1a4f44420f6038e4f799cee37' and
            old['testSha256']=='3605e13d72aa2731d4b867aafdf1e6a5b6a439eb8586d7ebb360051a5e3251e0' and
            latest['serverSha256']==digest(SERVER_JAR) and
            latest['testSha256']==reports['geometry']['testSha256']==check_probes(),'Worker regression inputs')
    for data in (latest,old):
        require([r['targetMs'] for r in data['runs']]==[540,1750,2600],'Worker stall lengths')
        for row in data['runs']:
            n=2 if row['targetMs']==540 else 7
            require(row['voices']==len(row['states'])==len(row['bytesAdded'])==n and
                    row['collectors']==(1 if n==2 else n) and row['heldMs']>=row['targetMs'] and
                    row['workers']==2 and row['waiting']==row['delayed']==1 and
                    row['windows']>row['targetMs']//20,'Worker stress settings')
            if data is old:
                require(row['threads']==0 and all(state==('playing' if n==2 and song=='900001' else 'idle')
                    for song,state in row['states']) and (n==2 or row['silentWindows']>0) and
                    row['replaced']==row['collectors'],'Pre-fix stream starvation')
            else:
                require(row['threads']==1 and row['silentWindows']==row['replaced']==0 and
                        row['minRms']>5 and min(row['bytesAdded'].values())>0 and
                        all(state=='playing' for _,state in row['states']),'Independent PCM timer')
    for before,after in zip(old['runs'],latest['runs'],strict=True):
        require(before['requests']==after['requests'],'Worker test repeated requests')
    logs=(EVIDENCE/'workers.txt').read_text()
    require(logs.count('workerHoldMs=')==3 and logs.count('refillThreads=0')==2 and
            reports['pause']['refillThreads']==[1,0,1] and
            re.findall(r'refillThreads=(\d+)',(EVIDENCE/'pause.txt').read_text())==['1','0','1'],
            'Idle, pause and resume thread counts')

def check_cost(reports):
    data=reports['sound-cost']
    modes={'native','light','dry','java'}
    rows=data['samples']
    order=data['order']
    require(len(order)==4 and all(set(r)==modes for r in order)
            and all(set(c)==modes for c in zip(*order,strict=True)) and
            len({(a,b) for r in order for a,b in zip(r,r[1:])})==12,'Sound thread test order')
    require([r['mode'] for r in rows]==sum(order,[]) and len(rows)==16 and len(data['cursors'])==7 and
            data['requests']['/api/song/enhance/player/url']==3 and
            sum(n for k,n in data['requests'].items() if k.startswith('/signal/'))==3,'Live test coverage')
    for r in rows:
        mode=r['mode']
        traced=mode in {'native','java'}
        engine='' if mode=='dry' else 'Java' if mode=='java' else data['backend']
        g=r['geometry']
        require(r['elapsedNs']>=3_600_000_000 and r['soundCpuNs']>0 and
                r['oneCorePercent']==round(r['soundCpuNs']*100/r['elapsedNs'],5) and
                r['backend']==engine and r['routes']==(7 if traced else 0) and
                r['output']['minSectionRms']>5 and (g['sources']>0)==traced and
                (g['sumReads']>0)==(mode!='dry') and g['maxReads']<=2048 and g['ticks']>=35,mode+' live')
    for mode in modes:
        samples=[r for r in rows if r['mode']==mode]
        require(data['summary'][mode]==dict(
            oneCorePercent=round(statistics.median(r['oneCorePercent'] for r in samples),4),
            sampleUs=round(statistics.median(r['geometry']['meanUs'] for r in samples),3),
            maxReads=max(r['geometry']['maxReads'] for r in samples)),mode+' summary')
    logs=(EVIDENCE/'sound-cost.txt').read_text()
    require(logs.count('directional=true hrtf=true hrtfStatus=1')==17*7 and
            logs.count('DO traceBegin')==logs.count('DO traceEnd')==16,'Sound thread audio checks')

def check_peers(reports):
    listeners=reports['listeners']
    peers=('desktop','pojav')
    expected={'defaults':('EDGE','EDGE'),'phoneOff':('EDGE',None),'both':('EDGE','EDGE'),
              'oneClosed':('TRANSMITTED','EDGE'),'swapped':('EDGE','EDGE'),'rawWest':('EDGE','EDGE'),'rawEast':('EDGE','EDGE'),'localOnly':(None,'EDGE')}
    require(len(listeners['checks'])==7 and set(listeners['scenes'])==set(expected),'Listener scenarios')
    for idx,key in enumerate(peers):
        rows=[listeners['scenes'][k][key] for k in expected]
        require([r['route'] for r in rows]==[pair[idx] for pair in expected.values()] and
                all(abs(r['physical']-7.089)<.01 and abs(r['radius']-r['physical'])<.001
                    and r['audio']['minRms']>4 for r in rows) and
                len({r['cursor'] for r in rows})==1,'Listener position and route '+key)
        requests=listeners['requests'][key]
        require(requests['/signal/900001']==requests['/api/song/enhance/player/url']==1 and
                sum(n for url,n in requests.items() if url.startswith('/signal/'))==1,'Listener requests '+key)
    def pan(k):
        return [listeners['scenes'][k][key]['audio']['panDb'] for key in peers]
    first,second=pan('defaults')
    other,light=pan('phoneOff')
    a,b=pan('both')
    c,d=pan('oneClosed')
    e,f=pan('swapped')
    off,on=pan('localOnly')
    require(first<0 and second>2 and abs(other-first)<1 and abs(light)<.6 and
            a<0 and abs(a-first)<1 and b>2 and abs(b-second)<1 and
            abs(c)<.6 and abs(b-d)<1 and e>0 and f< -2 and abs(off)<.6 and abs(on-f)<1,
            'Independent OpenAL stereo measurements')
    for raw,enabled,sign in [('rawEast','both',-1),('rawWest','swapped',1)]:
        require(pan(raw)[0]*sign>1 and abs(pan(raw)[1]-f)<1,'Uncompensated stereo reference')
        u,v=[listeners['scenes'][k]['desktop']['audio'] for k in (raw,enabled)]
        for clip in (u,v):
            require(clip['treblePanDb']*sign>3 and clip['midPanDb']*sign>1 and
                    clip['rightDelayFrames']*sign<=-3,'Directional cues')
        require(abs(u['treblePanDb']-v['treblePanDb'])<.6 and
                abs(u['rightDelayFrames']-v['rightDelayFrames'])<=1,'Bass correction preserves localization')
    logs=(EVIDENCE/'listeners.txt').read_text()
    require('directional=true hrtf=true' in logs and 'directional=false hrtf=false' in logs and
            logs.count('PASS pointer pathTracing')==3 and logs.count('PASS pointer bassCompensation')==2,'Independent HRTF devices')
    trial=reports['trial']
    previous=json.loads((ROOT/'tools/dsp/hall-reference.json').read_text())['jarSha256']
    require(trial['previous']==previous!=trial['sha256'] and set(trial['pairs'])=={'client','server'}
            and len(trial['checks'])==2,'Previous universal build')
    for side,pair in trial['pairs'].items():
        if side=='client':
            expected=[['cloudvinyl:'+key,'minecraft:'+registry] for key in ('binder','channel_station','spotlight','unsealer') for registry in ('item','block')]
            expected.append(['cloudvinyl:station','minecraft:block_entity_type'])
            expected.append(['cloudvinyl:receiver','minecraft:data_component_type'])
            expected.append(['cloudvinyl:spotlight','minecraft:block_entity_type'])
            expected.append(['cloudvinyl:spotlight_channel','minecraft:data_component_type'])
            require(pair['compatibility']=='rejected' and pair['missing']==sorted(expected) and
                    'requests' not in pair,'Old client must not join without the new registries')
            continue
        require(pair['compatibility']=='joined','New client joining trial server')
        require(pair['requests']['/signal/900001']==pair['requests']['/signal/900002']==1 and
                set(pair['start'])==set(pair['end'])=={'-1','0'},'Two trial streams '+side)
        for key,start in pair['start'].items():
            end=pair['end'][key]
            require(start['cursor']==end['cursor'] and start['sync']<end['sync'] and
                    start['pos']+5000<end['pos'] and start['bytes']<end['bytes'],'Trial clocks '+side)
    trial_log=(EVIDENCE/'trial.txt').read_text()
    require(len(re.findall(r'Registry entry \(cloudvinyl:\w+\) is missing',trial_log))==len(trial['pairs']['client']['missing']) and
            trial_log.count('openal playing=true distance=64.0')==2 and
            trial_log.count('tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0')>=1,
            'Trial independent sources and cleanup')

def check_alignment(reports):
    test=reports['alignment']
    require(test['sampleRate']==48000 and test['order']==[False,True,True,False] and
            len(test['samples'])==16 and len(test['requests'])==2,'Reentry test design')
    for calls in test['requests']:
        require(calls['/signal/900001']==calls['/api/song/enhance/player/url']==1
                and all(n==1 for n in calls.values()),'Reentry duplicate request')
    for i,row in enumerate(test['samples']):
        require(row['directional']==test['order'][i//4] and row['late']==(i+i//4)%2,'Reentry order')
    for row in [test['first'],*test['samples']]:
        require(row['sessions']==test['first']['sessions'] and len(row['sessions'])==2 and
                .45<row['correlation']<=1 and 0<=row['clockDifferenceMs']<750 and
                0<=row['differenceMs']<750 and row['frames']>1.85*48000 and row['observations']>=60,
                'Reentry sample')
        require(abs(abs(row['rawLagMs']-row['writerOffsetMs'])-row['differenceMs'])<.002,
                'Reentry writer phase correction')
    for enabled,mode in enumerate(['plain','hrtf']):
        rows=[r for r in test['samples'] if r['directional']==bool(enabled)]
        lags=[r['differenceMs'] for r in rows]
        require(len(rows)==8 and sum(r['late'] for r in rows)==4 and
                test['summary'][mode]==dict(medianMs=statistics.median(lags),minMs=min(lags),maxMs=max(lags),
                    medianClockMs=statistics.median(r['clockDifferenceMs'] for r in rows),
                    medianRawMs=statistics.median(abs(r['rawLagMs']) for r in rows)),'Reentry table '+mode)
    log=(EVIDENCE/'alignment.txt').read_text()
    require(log.count('directional=true hrtf=true hrtfStatus=1')==16 and
            log.count('directional=false hrtf=false hrtfStatus=0')==18 and
            log.count('clock id=900001 ')==34 and
            log.count('HTTP /signal/900001 200')==log.count('HTTP /api/song/enhance/player/url 200')==2,
            'Reentry log and device settings')


def check_footprint(reports):
    test=reports['room-footprint']
    require(test['inputSha256']==digest(EVIDENCE/'quality.json') and test['voices']==7 and
            test['order']==['outside','forest','cliff','wool','wood','stone','hall','cave','tunnel','dive'] and
            test['backend']==reports['path-benchmark']['backend'],'Memory test input')
    require([r['rate'] for r in test['runs']]==[44100,48000,96000,192000],'Memory sample rates')
    for row in test['runs']:
        hz=row['rate']
        require(row['cycles']==(18 if hz==48000 else 3) and row['pages']==row['cycles']*14*10 and
                row['checked']==row['pages']*(hz//14)*7 and
                row['seconds']==row['pages']*(hz//14)/hz,'Processed duration')
        for mode,stage in product(('java','native'),('Open','Wet','Switch')):
            group=row[mode+stage]
            require(group['total']==group['arrays']+group['direct'] and
                    (group['direct']>0)==(mode=='native' or stage=='Switch') and group['arrays']>0,
                    mode+' '+stage+' buffers')
        for mode in ('native','java'):
            require(row[mode+'Open']['total']<row[mode+'Wet']['total'],'Outdoor release')
            require(row[mode+'Switch']['total']==row['javaWet']['total']+row['nativeWet']['total']+
                    2*7*round(hz*.088),'Fade buffers')

def check_integrations(reports):
    native=reports['native-health']
    require(set(native['libraries'])==set(TARGETS),'Native platforms')
    for key,data in native['libraries'].items():
        require(data['sha256']==digest(LIBS/filename(key)) and len(data['exports'])==2,key)
    for run,backend in dict(hardware='AVX2',off='Java',denied='Java',unwritable='Java',corrupt='Java').items():
        status=native['checks'][run]
        require(status['backend'].upper()==backend.upper() and status['identicalSamples']==96000,run)
    cross=reports['native-cross']['checks']
    require(set(cross)=={k for k in TARGETS if not k.startswith('macos')}|{'linux-x86-sse2'},'Execution coverage')
    for k,trial in cross.items():
        require(trial['matchingSamples']==65536 and
                trial['librarySha256']==native['libraries'][k.removesuffix('-sse2')]['sha256'],k)
    bench=reports['native-benchmark']
    require(bench['repeats']>=3 and any(r['voices']==7 and r['hz']==48000 for r in bench['runs']),'DSP experiment')
    for row in bench['runs']:
        for k in ('scalar','sse2','avx2'):
            require(row[k]['maxError']==row[k]['different']==0 and row['checked']>65536,k)
    for name,pack in [('jade',False),('jade-pack',True)]:
        j=reports[name]
        require(j['pack']==pack and j['overlayRequests']==j['jukeboxExtraRequests']==0,name)
        require(all('云胶唱片/'+k in j['options'] for k in ('刻录机状态','唱片机播放信息')),name)
        text=j['states']
        require(all(fragment in text[state] for state,fragment in dict(empty='未绑定',bound='已绑定',working='还剩',
            ready='刻录完成',standard='标准版',collector='混响 65%',stopped='播放结束',localOff='本机已关闭').items()),
            name+' status')
        require('刻录完成' not in text['hiddenEngraver'] and '典藏版' not in text['hiddenBox'] and
                '典藏版' in text['bothOn'] and (pack or '播放结束' in text['restoredBox']),name+' settings')
    z=reports['zstdnet']
    require(z['audioSource']=='网易云与直链由客户端访问，上传文件经游戏连接读取'
            and (EVIDENCE/'zstdnet.txt').read_text().count(z['audioSource'])>=4,'Network audio sources')
    r=z['samples']
    for k,v in dict(vanilla='VANILLA',direct='DIRECT',directPeer='VANILLA',compressed='PROXY',disconnected='OFFLINE',
                    seven='PROXY',rejoined='PROXY').items():
        require(r[k]['network']['route']==v,k)
    require(len(z['checks'])>=6 and r['seven']['requests']==r['sevenRaw']['requests'] and
            r['seven']['requests']['/api/song/enhance/player/url']==3 and r['disconnected']['network']['packets']=='0',
            'ZstdNet and direct peer cleanup')
    require(all(r[k]['network']['mode']=='ZSTD' and int(r[k]['network']['wireDownBytes'])>0
                and int(r[k]['network']['wireUpBytes'])>0 for k in ('compressed','seven','rejoined')),'Real ZSTD session')

def historical_wall(key):
    # These pre-fix controls are archived with v1.0.3. Pin the measured
    # reports separately from the live server and probe digests.
    expected={
        'wall':'29dc9d381c4e0b188248483207e8899e031fbffb6e6f5b5b966b4ed493b305dc',
        'wall-hrtf':'e81072efadaf523ede54665f8cd3a7abca2f1b22425df73fab4971f18b1c5864',
        'wall-start':'6354ae4e7a96177c69e21385d282cbc79e154ae690aac70bd8c552dc2a79ef87',
        'wall-start-hrtf':'94af9d821eb7b808e1a6b5c6c8f74c91021491654935ee946b954c5f22a067cb',
        'wall-taps':'63f0d829515c150ce4121fa413032cae52c83c9519fc4e16d52790ec1c9c227d',
    }
    path=EVIDENCE/'baseline'/(key+'-previous.json')
    require(digest(path)==expected[key],key+' archive hash')
    result=json.loads(path.read_text())
    require(result['serverSha256']=='f970bd0cd7841d40e138324f0ee128e197b7dda5d48e463790b34a6a2acc3b44',
            key+' reference server')
    return result


def check_policy_and_walls(reports):
    for sample in ('server.defaults','server.demo'):
        data=json.loads((DOCS/'examples'/(sample+'.json')).read_text())
        require(data['allowStandardBinder'] is False and data['allowStandardTuner'] is False and
                data['allowBlankTuner'] is True,sample)
    policy=reports['station-policy']
    states=policy['states']
    switches=('allowStandardBinder','allowStandardTuner')
    require(len(policy['checks'])==4 and len(states)==8 and states[0]['source']=='legacy' and
            [(s['binder'],s['tuner']) for s in states]==[(False,False),(True,False),(True,True),(False,True),
                                                         (False,True),(False,False),(False,True),(False,False)]
            and all(b['revision']==a['revision']+1 for a,b in zip(states,states[1:]))
            and states[4]['source']=='reload','Independent station switches and reload')
    messages=policy['messages']
    require(all('需要 OP 等级 2' in messages[k] for k in switches)
            and '铭刻台仅允许典藏版唱片' in messages['bind']
            and '调谐台仅允许典藏版唱片' in messages['tune'] and '退回整组' in messages['loaded']
            and '含标准版，无法开始' in policy['blockedHint'] and '取消并退回' in policy['blockedHint'],
            'Station permissions and Jade')
    codes=re.findall(r'edition=false owner=(?:GuestTest)? loop=(?:true|false) code=([A-F0-9]{8})',policy['grouped'])
    require(policy['cancelled'].count('owner= loop=false code=\n')==2
            and 'edition=false owner=GuestTest loop=true code=\n' in policy['bound']
            and len(codes)==2 and len(set(codes))==1 and 'edition=false owner=GuestTest loop=true code='+codes[0] in policy['grouped']
            and 'edition=true owner= loop=false code=\n' in policy['grouped'],'Safe cancellation and in-flight jobs')
    for key in ('wall','wall-hrtf','wall-start','wall-start-hrtf'):
        case=reports[key]
        require(case['directional']==key.endswith('hrtf') and case['testSha256']==reports['workers']['testSha256']
                and case['serverSha256']==digest(SERVER_JAR) and case['sha256']==digest(JAR),key+' artifact')
        reference=key
        old=historical_wall(reference)
        require(old['result']=='baseline' and old['sha256']!=case['sha256']
                and all(old[k]==case[k] for k in ('signalSha256','fixture','scene','requests'))
                and old['directional']==reference.endswith('hrtf'),key+' matched scene')
        def queries(plays):
            return {'/api/v3/song/detail':1,'/api/song/enhance/player/url':plays,'/signal/900031/lossless.flac':plays}
        if 'start' in key:
            # A scheduling race need not reproduce on every insertion. Verify
            # the control input independently from the hard limits on release.
            require(len(case['starts'])==len(old['starts'])==3 and case['requests']==queries(3)
                    and all(r['windows']>90 and r['windowMs']==25 and r['steadyRms']>1
                            and r['requests']==queries(n) for n,r in enumerate(old['starts'],1)),key+' startup controls')
            if not case['directional']:
                require(any(r['over100']>0 and r['maxRms']>100*r['steadyRms'] for r in old['starts']),
                        'Reproduce initial unfiltered audio on the pre-roll baseline')
            for n,row in enumerate(case['starts'],1):
                require(row['peak']<350 and row['over100']==0 and row['windows']>90 and row['windowMs']==25
                        and row['maxRms']<4*row['steadyRms'] and row['steadyRms']>1 and row['requests']==queries(n),
                        key+' no bypass during bank startup')
            continue
        levels=case['levels']
        readings=case['readings']
        require(case['requests']==queries(1) and len(levels)==len(readings)==11 and
                len({r['cursor'] for r in readings.values()})==len({r['session'] for r in readings.values()})==1 and
                all(abs(r['physical']-r['radius'])<.002 for r in readings.values()),key+' reused cursor and distance')
        def delta(label,band='rms'):
            return levels[label]['deltaDb'][band]
        for n in (1,2,3,6):
            label='stone'+str(n)
            r=readings[label]
            wall=r['wallMetres']
            require(r['route']=='TRANSMITTED' and n<=wall<n+.04 and r['returnGain']==r['room']['wet']==0
                    and r['dsp'] and abs(r['directGain']-(.5*.25**.1)**wall)<1e-6
                    and abs(r['directHF']-.25**wall)<1e-6 and delta(label,'treble')<delta(label,'bass')-7,
                    key+' '+label+' sealed transmission')
        require(-18<delta('stone1')<-6 and delta('stone1')>delta('stone2')+4>delta('stone3')+8>delta('stone6')+17
                and delta('stone6')<-40 and delta('stone6')<old['levels']['stone6']['deltaDb']['rms']-30
                and delta('stone3','treble')<delta('stone1','treble')-13,key+' depth and spectral contrast')
        require(readings['java3']['backend']=='Java' and readings['side']['route']=='EDGE'
                and delta('side')>delta('stone1')+2 and readings['side']['returnGain']>0
                and all(abs(delta(k))<1 for k in ('clear','bore','off'))
                and all(abs(delta(k)-delta('stone3'))<1 for k in ('java3','restored3')),key+' open and fallback')


def check_wall_demo(reports):
    current=reports['wall-taps']
    old=historical_wall('wall-taps')
    demo=(DOCS/'隔墙试听.html').read_text(encoding='utf-8')
    require(current['sha256']==digest(JAR) and current['testSha256']==reports['workers']['testSha256']
            and current['serverSha256']==digest(SERVER_JAR) and old['result']=='baseline'
            and old['sha256']==json.loads((EVIDENCE/'baseline/wall-previous.json').read_text())['sha256']
            and old['sha256']!=current['sha256'] and old['sha256'] in demo and current['sha256'] in demo
            and "connect-src 'none'" in demo and 'media-src data:' in demo,'Offline wall recording builds')
    require(all(old[k]==current[k] for k in ('sourceSha256','signalSha256','geometry','sampleRate','strength',
                                            'requests'))
            and current['sampleRate']==48000 and current['strength']==.65
            and current['geometry']==dict(ear=[.5,-58.38,-8.5],source=[.5,-59.5,2.5],floor=-60,ceiling=-52),
            'Matched signal, listener, source and volume across verified server builds')
    rows=json.loads(demo.split('const rows=',1)[1].split(';\n',1)[0])
    clips={(r['version'],r['mode'],r['scene']):r for r in rows}
    require(len(clips)==len(rows)==28,'Wall recording count')
    labels=('air','stone1','stone2','stone3','stone6','bore','side')
    log=(EVIDENCE/'wall-taps.txt').read_text()
    for mode in ('plain','hrtf'):
        part=log.split('['+current['instance']+mode+']\n')[1].split('\n\n')[0]
        calls=current['requests'][mode]
        status='true hrtf=true hrtfStatus=1' if mode=='hrtf' else 'false hrtf=false hrtfStatus=0'
        require(calls=={'/api/v3/song/detail':1,'/api/song/enhance/player/url':1,'/signal/900033/pulse.flac':1}
                and part.count('CV_TEST HTTP ')==3 and all(part.count('CV_TEST HTTP '+k+' 200 id=900033')==1 for k in calls)
                and part.count('relative=0 directional='+status)==7
                and 'mix tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0' in part,mode+' playback log')
        for tag,data in (('old',old),('new',current)):
            bank=data['clips'][mode]
            require(set(bank)==set(labels) and len({r['cursor'] for r in bank.values()})==1
                    and abs(bank['bore']['deltaDb'])<1,mode+' playback continuity')
            if tag=='new':
                db=[bank[label]['deltaDb'] for label in labels]
                require(all(a-b>5 for a,b in zip(db[:4],db[1:5])) and db[4]<-42 and db[6]>db[1]+2,
                        mode+' thickness and side opening')
            for label in labels:
                row=clips[tag,mode,label]
                ref=bank[label]
                payload=b64decode(row['wav'],validate=True)
                route='EDGE' if label=='side' else 'TRANSMITTED' if label.startswith('stone') else 'DIRECT'
                require(sha256(payload).hexdigest()==ref['sha256'] and ref['route']==route,label+' WAV identity')
                if tag=='new' and route=='TRANSMITTED':
                    depth=int(label[-1])
                    require(depth<=ref['wall']<depth+.05,label+' ray thickness')
                with wave.open(BytesIO(payload)) as w:
                    require((w.getframerate(),w.getnchannels(),w.getsampwidth(),w.getnframes())==(48000,2,2,168000)
                            and ref['frames']==168000,label+' stereo format')
                    raw=w.readframes(168000)
                require(len(raw)==168000*4 and 10<max(abs(v) for v, in struct.iter_unpack('<h',raw))
                        ==ref['peak']==row['peak']<32767,label+' unscaled waveform')
                # Match wall_taps.save: RMS over .20–.95 s and all fifteen
                # 50 ms windows. No NumPy, scratch world or WAV needed here.
                energy=[sum(x*x for x, in struct.iter_unpack('<h',raw[i*9600:(i+1)*9600]))/4800 for i in range(4,19)]
                rms=round(math.sqrt(sum(energy)/len(energy)),4)
                require(rms==ref['rms'] and 4<round(math.sqrt(min(energy)),4)==ref['minRms']
                        and min(energy)>.45**2*max(energy)
                        and ref['deltaDb']==row['db']==round(20*math.log10(rms/bank['air']['rms']),2),
                        label+' audible body and relative level')


def check_master_bank(reports):
    data=reports['master-bank']
    log=(EVIDENCE/'master-bank.txt').read_text()
    host,clients=log.split('['+data['instance']+'a]\n')
    near,far=clients.split('['+data['instance']+'b]\n')
    control=re.findall(r'code=([0-9A-F]{8}) role=(MASTER|FOLLOWER)',data['inventory'])
    require(data['testSha256']==reports['workers']['testSha256'] and len(data['checks'])==4
            and 300<=data['durationTicks']<=600 and data['durationTicks']%20==0
            and len(control)==32 and len({item[0] for item in control})==1
            and [r for _,r in control]==['MASTER']+['FOLLOWER']*31
            and 'CV_TEST HTTP' not in host and 'tray 0 READY count=32' in host
            and '已放满 32 件' in near and '请再腾出 1 格背包空间' in near,
            'Capacity, all-or-nothing withdrawal and correct roles')
    code=control[0][0]
    age={}
    for label in ('waiting','started','active','stopped'):
        live=label in ('started','active')
        state=data['observations'][label]
        ticks=set(map(int,re.findall(r'ticks=(\d+)',state)))
        require(set(map(int,re.findall(r'deck=(-?\d+)',state)))==set(range(-16,16)) and len(ticks)==1
                and state.count('playing='+str(live).lower())==32 and state.count('role=MASTER')==int(live)
                and state.count('role=FOLLOWER')==31 and state.count('code='+code)==31+int(live)
                and all('CV_TEST '+line in host for line in state.splitlines()),'32-cabinet '+label)
        age[label]=ticks.pop()
    require(age['waiting']==age['stopped']==0<age['started']<age['active'],'All clocks start, advance and reset')
    for key,output,tracked,xs in [('near',near,32,range(-3,4)),('far',far,5,range(11,16))]:
        result=data['listeners'][key]
        samples=[json.loads(line.split('CV_TEST heads=',1)[1]) for line in output.splitlines() if 'CV_TEST heads=' in line]
        silent='mix tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0 failed=0'
        require(result['mix'] in output and f'tracked={tracked} ready={len(xs)} channels={len(xs)} feeds=1 windows=1' in result['mix']
                and output.count(silent)>=2 and output.count('relative=0 directional=true hrtf=true hrtfStatus=1')==len(xs)
                and result['requests']=={'/api/v3/song/detail':1,'/api/song/enhance/player/url':1,'/signal/900001':1}
                and output.count('CV_TEST HTTP ')==3 and output.index(silent)<output.index('CV_TEST HTTP ')<output.rindex(silent)
                and all(output.count('CV_TEST HTTP '+path+' 200 id=900001')==1 for path in result['requests']),
                key+' one response per listener')
        require(samples==result['heads'] and len(samples)==6 and all(set(map(int,r))==set(xs) for r in samples)
                and all(v['state']==4114 and v['silence']==0 and 0<=v['offset']<v['queued'] for r in samples for v in r.values())
                and all(b[k]['sample']>a[k]['sample'] for a,b in zip(samples,samples[1:]) for k in a)
                and result['spreadMs']==max(map(phase_spread,samples))<1,key+' sample progress')


def check_transport(reports):
    data=reports['master-transport']
    obs=data['observations']
    log=(EVIDENCE/'master-transport.txt').read_text()
    server,clients=log.split('['+data['instance']+'a]\n')
    require(len(data['checks'])==4 and data['testSha256']==reports['workers']['testSha256']
            and 'CV_TEST HTTP' not in server and all('CV_MASTER_'+s in server for s in ('BEGIN','GONE','RETURN','STOP')),
            'Nether controller, unloaded and reloaded, with fresh server process')
    def snapshot(key,running):
        text=obs[key]
        rows=re.findall(r'deck=(\d+) disc=900001 playing=(true|false) ticks=(\d+) .*role=FOLLOWER',text)
        on='true' if running else 'false'
        require(len(rows)==3 and [i for i,_,_ in rows]==['0','2','4'] and rows[0][1:]==rows[1][1:]
                and rows[0][1]==on and rows[2][1:]==('false','0') and (running or rows[0][2]=='0')
                and all('CV_TEST '+line in server for line in text.splitlines()),key+' follower state and channel isolation')
        return int(rows[0][2])
    for key in ('waiting','unloaded','stopped'):
        snapshot(key,False)
    for key in ('joined','reloaded','restart'):
        left,middle,right=obs[key]
        require(snapshot(key+'A',True)==left<=middle<=right==snapshot(key+'B',True)
                and f'448, 128, 448 has the following block data: {middle}L' in server,key+' remote clock')
    first,second=clients.split('['+data['instance']+'b]\n')
    for part,key in ((first,'reloaded'),(second,'restart')):
        calls=data['requests'][key]
        n=calls['/signal/900001']
        require(1<=n<=(2 if key=='reloaded' else 1)
                and calls=={'/api/v3/song/detail':1,'/api/song/enhance/player/url':n,'/signal/900001':n}
                and all(part.count('CV_TEST HTTP '+path+' 200 id=900001')==count for path,count in calls.items())
                and part.count('CV_TEST HTTP ')==1+n*2
                and 'mix tracked=2 ready=2 channels=2 feeds=1 windows=1 pool=1 failed=0' in part
                and 'mix tracked=0 ready=0 channels=0 feeds=0 windows=0 pool=0 failed=0' in part,
                key+' two simultaneous followers, one shared decode, complete stop')
    require(data['requests']['joined']==data['requests']['restart'] and
            'CV_TEST HTTP' not in first.split('CV_MASTER_BEGIN')[0],'Waiting must not fetch media')


def check_new_features(reports):
    check_policy_and_walls(reports)
    check_transport(reports)
    check_master_bank(reports)
    stations=reports['stations']
    stage=stations['readings']
    require(len(stations['checks'])==7 and stage['joinedTicks']>12 and len(stage['loops'])==2 and
            all(0<=b<a<=220 for a,b in stage['loops']),'Same-song late join and loop boundaries')
    for key,count in [('binding',1),('grouping',2)]:
        duration=int(re.search(r'total=(\d+)',stage[key])[1])
        require('WORKING count='+str(count) in stage[key] and 300<=duration<=600 and duration%20==0,key)
    codes=re.findall(r'code=([A-F0-9]{8})',stage['output'])
    require(len(codes)==2 and len(set(codes))==1 and stage['output'].count('owner=VinylTest loop=true')==1,
            'Shared channel retains independent owner marks')
    require(stage['output'].count('role=MASTER')==stage['output'].count('role=FOLLOWER')==1
            and stage['output'].splitlines()[0].endswith('code='+codes[0]+' role=MASTER')
            and stage['output'].splitlines()[1].endswith('code='+codes[0]+' role=FOLLOWER')
            and 'disc=900001 playing=false ticks=0' in stage['withdrawal']
            and stage['withdrawal'].endswith('code='+codes[0]+' role=FOLLOWER')
            and 'cloudvinyl:block/mark_master=4' in (EVIDENCE/'stations.txt').read_text(),
            'First disc controls playback and has a crown on each cabinet side')
    require(len(stations['requests'])==2 and all(row['/signal/900001']==1 for row in stations['requests']),
            'Loop repeated media traffic')
    for k,part in [('binder-working','绑定并开启循环'),('tuner-loaded','已装入 2 张'),('tuner-working','编组中'),
                   ('tuner-ready',codes[0]),('tuner-empty','第一张唱片为主控'),('locked','循环播放'),('locked','主控'),
                   ('linked','同步频道'),('linked','跟随'),('waiting','等待主控播放'),('standard','标准版')]:
        require(part in stations['jade'][k],k)
    restored=reports['station-restart']
    trays=restored['trays']
    require(len(restored['checks'])==4 and trays['loaded']==trays['restored'] and 'READY' in trays['finished'] and
            'WORKING count=2' in trays['mixed'] and 'READY count=2' in trays['returned'],'Persistent station jobs')
    code=re.search(r'code=([A-F0-9]{8})',trays['returned'])[1]
    items=restored['mixedInventory']
    require('edition=true owner=VinylTest loop=true code='+code+' role=FOLLOWER' in items
            and 'edition=false owner= loop=false code='+code+' role=MASTER' in items,
            'Two editions of one song must keep their own data')
    stopped=restored['decks']
    require(stopped['waiting']==stopped['expired'].splitlines()[0] and
            stopped['expired']==stopped['finished'] and stopped['expired'].count('playing=false ticks=0')==2
            and 'loop=true owner=VinylTest code='+code+' role=FOLLOWER' in stopped['waiting']
            and 'loop=false owner= code='+code+' role=MASTER' in stopped['expired'],
            'A looping follower must wait for its non-looping master, including after expiry')
    ticks=[]
    for k in ('initial','afterRestart','active'):
        line=restored['decks'][k]
        progress=re.findall(r'playing=true ticks=(\d+)',line)
        require(len(progress)==2 and len(set(progress))==1 and line.count(code)==2,k)
        ticks.append(progress[0])
    log=(EVIDENCE/'station-restart.txt').read_text()
    require(ticks[1]!=ticks[2] and 'CV_JOB_CHUNK_UNLOADED' in log and 'Sprint completed with' in log,'Actual restart')
    materials=reports['materials']
    tones=materials['levels']
    paths=materials['readings']
    views=materials['views']
    require(len(materials['checks'])==5 and views['off']==views['offAgain'] and 'lines=0 labels=0' in views['off'] and
            all(re.fullmatch(r'debug=true slot=2 lines=[1-9]\d* labels=1 overlay=false',views[k]) for k in ('on','wet')),
            'F3+8 debug overlay')
    keys=reports['path-keys-pack']
    toggles=keys['views']
    require(keys['input']=='X11 XTest through GLFW' and keys['packMods']>0 and
            {'betterf3','sodium'}<=keys['mods'].keys() and
            toggles['before']==toggles['off']=='debug=false slot=2 lines=0 labels=0 overlay=false' and
            re.fullmatch(r'debug=true slot=2 lines=[1-9]\d* labels=1 overlay=false',toggles['on']) and
            toggles['hotbar']=='debug=false slot=7 lines=0 labels=0 overlay=false' and
            '声路显示已开启' in keys['enabledNotice'] and '声路显示已关闭' in keys['disabledNotice'] and
            keys['requests'].get('/signal/900031/lossless.flac')==1 and
            all(n==1 for n in keys['requests'].values()), 'F3+8 through the pack window')
    for k,route in [('air','DIRECT'),('opening','EDGE'),('reflection','REFLECTED'),('stone','TRANSMITTED')]:
        require(paths[k]['route']==route,k)
    for ordered in [('glass','stone','oak_planks','white_wool'),('glassAir','water','lava')]:
        for a,b in zip(ordered,ordered[1:]):
            require(tones[a]['highLowDb']>tones[b]['highLowDb'] and paths[a]['loss']<paths[b]['loss'],(a,b))
    require(all(paths[k]['liquidMetres']>.95 for k in ('water','lava')) and
            paths['lava']['directHF']<paths['water']['directHF']*.7 and
            abs(paths['woolGlass']['loss']-paths['glassWool']['loss'])<.002 and
            paths['woolGlass']['loss']>paths['white_wool']['loss'],'Liquid thickness and multiple media')
    bass=reports['bass']
    require(len(bass['checks'])==2 and len(bass['tonesHz'])==24 and bass['tonesHz'][:8]==[30,40,55,70,90,110,140,180],
            'Low frequency measurement grid')
    for mode,average in bass['meanBassDb'].items():
        values=bass['diffDb'][mode]
        require(sorted(map(int,values))==list(range(0,360,45)) and all(len(v)==24 for v in values.values()),mode)
        actual=statistics.mean(x for v in values.values() for x in v[:8])
        require(abs(actual-average)<.001 and (average<-4 if mode=='hrtf' else abs(average)<(2 if mode=='corrected' else .4)),mode)
    samples=bass['static']
    buffers={k:r['buffer'] for k,r in samples.items()}
    require(buffers['bee']==buffers['secondBee']!=buffers['beeOff'] and
            buffers['worldAgain']==buffers['stone']!=buffers['stoneOff']==buffers['interfaceOff']==buffers['sameFileUI']==buffers['musicBypass']
            and buffers['stereo']==buffers['stereoUI'] and samples['stereo']['active']=='false','HRTF world and UI caches')
    for case in (bass,materials):
        require(case['requests']=={'/api/v3/song/detail':1,'/api/song/enhance/player/url':1,
                                   '/signal/900031/lossless.flac':1},'Repeated requests')

def check_retry(data,paused,log):
    require(data['testSha256']==check_probes() and len(data['checks'])==15,'Retry coverage')
    require('503' in data['jade'] and '秒后自动重试' in data['jade'],'Jade recovery countdown')
    require(all(1000<=data[key]<4000 for key in ('initialDelayMs','detailDelayMs','grantDelayMs')),
            'First retry delay')
    require(data['rangeStart']>0 and 'resume id=900008 start=114688' in log and
            'resume id=900004 start='+str(data['rangeStart']) in log,'Byte-range recovery')
    require(all(data[k]['minSectionRms']>1 for k in ('output','continuousOutput')),'Retry audio output')
    loop=data['acrossLoop']
    require([s for s,t in loop]==[503,503,200] and loop[1][1]-loop[0][1]>=1000 and
            loop[2][1]-loop[1][1]>=2000,'Loop bypassed backoff')
    timeout=data['timeoutAttempts']
    require(len(timeout)==2 and timeout[1][1]-timeout[0][1]>=9900,'HTTP timeout')
    expected={'/signal/9000'+key:n for key,n in [('01',2),('02',1),('03',1),('04',2),('05',5),
        ('06',1),('07',1),('08',2),('11',2),('12',3),('23',2),('26/low.m4a',1),('26/high.mp3',1),('27/middle.mp3',2)]}
    require({k:n for k,n in data['requests'].items() if k.startswith('/signal/')}==expected and
            all(log.count('CV_TEST HTTP '+k+' ')==n for k,n in data['requests'].items()) and
            log.count('CV_TEST HTTP ')==sum(data['requests'].values()),'Unexpected retry requests')
    rows=data['snapshots']
    require(set(rows)=={'full','zero','grant','detail','beforeCut','afterCut','seamlessStart','seamlessEnd',
                        'highgrant','sameFile','headerTimeout','unmuted','returnToRange'},'Retry samples')
    for key,row in rows.items():
        voices=1 if key=='unmuted' else 7
        require(len(row['heads'])==3 and row['maxSpreadMs']<1 and 'failed=0' in row['mix'],key)
        for frame in row['heads']:
            pos=[v['sample']*1000/v['rate'] for v in frame.values()]
            require(len(pos)==voices and max(pos)-min(pos)<1 and all(v['state']==4114 and
                    not v['silence'] and v['queued']>v['offset']>=0 for v in frame.values()),key+' audio samples')
    def cursors(key):return {v['cursor'] for v in rows[key]['heads'][-1].values()}
    require(len(cursors('full') & cursors('zero'))==6 and rows['full']['requests']==rows['zero']['requests']
            and 'tracked=32 ' in rows['full']['mix'],'Local voice recovery')
    require(cursors('seamlessStart')==cursors('seamlessEnd') and
            not (cursors('beforeCut') & cursors('afterCut')),'Seamless vs restarted decode windows')
    retry=paused['retryPause']
    require(retry['attempts']==2 and retry['wave']['peak']<=1 and len(retry['restartPositions'])==2 and
            all(1000<=v<2500 for v in retry['restartPositions']),'Retry during singleplayer pause')

def check_tuning(reports):
    """Cross-check the physical items, effective lock, presentation and observed playback."""
    for name, size in [('tuner-panel',5),('receiver-hall',8),('receiver-locks',6),('receiver-restart',4),
                       ('receiver-pack',4),('tuning-upgrade',5),('pack-retry',5)]:
        r=reports[name]
        require(r['result']=='pass' and len(r['checks'])==size and r['sha256']==digest(JAR) and
                r['serverSha256']==digest(SERVER_JAR) and r['testSha256']==check_probes(),name)
    views=reports['tuner-panel']['views']
    require(len(views['blocked']['slots'])==18 and '禁用空白唱片' in views['blocked']['issue'] and
            300<=views['working']['total']<=600 and views['complete']['phase']=='READY' and
            len(views['complete']['slots'])==17,'Tuner policy and in-flight job')
    lock=reports['receiver-locks']
    obs=lock['observations']
    for key,owner in [('first','VinylTest'),('second','GuestTest'),('rejoin','GuestTest')]:
        require('随主控绑定 · '+owner in lock['jade'][key] and '直接拆机将销毁绑定唱片' in lock['jade'][key]
                and 'mark_lock=4' in lock['models'][key],key+' receiver owner')
    for key in ('idle','free','stop','after-break'):
        require('mark_lock' not in lock['models'][key] and 'mark_link=4' in lock['models'][key]
                and '销毁绑定唱片' not in lock['jade'][key],key+' unlocked receiver')
    require('count=16' in obs['merged'] and 'locked=true owner=VinylTest' in obs['hopper'] and
            'locked=false' in obs['masterRemoved'],'Receiver extraction')
    for key in ('explodedReceiver','explodedMaster','brokenReceiver','brokenMaster','survivalReceiver','survivalMaster'):
        require(obs[key].endswith('discs=0 blanks=0') and
                (not key.startswith('survival') or 'cabinets=1 ' in obs[key]),key)
    require(obs['survivalIdle']=='drops cabinets=1 discs=0 blanks=1','Unbound vanilla drops')
    hall=reports['receiver-hall']
    require([job['count'] for job in hall['jobs']]==[17,2] and
            all(300<=job['durationTicks']<=600 and job['ready'].endswith('code='+hall['code']) for job in hall['jobs'])
            and hall['masters'].count('code='+hall['code']+' role=MASTER')==4,'Channel extension')
    for key in ('late','B','withoutA','replaced'):
        ticks=re.findall(r'playing=true ticks=(\d+)',hall['observations'][key])
        require(len(ticks)==17 and len(set(ticks))==1,key+' shared receiver ticks')
    require('playing=true' not in hall['observations']['noFallback'] and len(hall['listeners'])==7 and
            all(0<=v['maxSpreadMs']<1 and 'feeds=1 windows=1' in v['mix'] for v in hall['listeners'].values()),
            'Receiver positions and no fallback')
    restored=reports['receiver-restart']['observations']
    require(restored['unloaded'].count('locked=false')==2 and restored['stale'].count('locked=true')==1 and
            restored['rechecked'].count('locked=false')==2,'Stale masters after restart')
    migrated=reports['tuning-upgrade']['observations']
    expected=[['cloudvinyl:'+item,'minecraft:'+kind] for item in ('spotlight','unsealer') for kind in ('block','item')]
    expected += [['cloudvinyl:spotlight','minecraft:block_entity_type'],
                 ['cloudvinyl:spotlight_channel','minecraft:data_component_type'],
                 ['cloudvinyl:receiver','minecraft:data_component_type']]
    require(sorted(migrated['missing'])==sorted(expected) and
            'role=RECEIVER locked=true' in migrated['restarted'] and
            'role=RECEIVER locked=false' in migrated['stopped'],'Legacy channel migration')
    pack=reports['receiver-pack']
    traffic=pack['network']
    require(pack['receivers']==96 and traffic['waiting']['requests']=={} and traffic['stopped']['active']==0 and
            all(traffic[k]['active']==97 and 'tracked=32 ready=7 channels=7 feeds=1 windows=1' in pack['profiles'][k]
                for k in ('first','second')) and
            {k:v for k,v in traffic['stopped']['requests'].items() if k.startswith('/signal/')}==
            {'/signal/900001':1,'/signal/900002':1},'Receiver array in the modpack')
    require(reports['pack-retry']['requests']['/signal/900001']==2,'One shared retry in the modpack')


def check_acoustic_settings(reports, probe):
    """Match the recorded settings, UI, signal and costs to the shipped release."""
    import acoustic_demo
    live = reports['acoustics']
    # The frozen 1.0.5 reproduction has its own measured three-column matrix.
    frozen = digest(JAR) == FROZEN_105
    presets = (dict(ECO=[12,1,24], LOW=[12,2,36], MEDIUM=[24,3,50], HIGH=[36,3,56], ULTRA=[48,4,64])
               if frozen else PROFILES)
    require(live['testSha256'] == probe and live['profiles'] == presets and
            live['serverSha256'] == digest(SERVER_JAR), 'Acoustic controls and inputs')
    require(set(live['timings']) == {'1', '7'}, 'Listener workload coverage')
    for voices, modes in live['timings'].items():
        require(modes.keys() == presets.keys(), 'Live presets')
        for name, runs in modes.items():
            require(len(runs) == 3 and all(r['fields'] > 0 and r['sources'] >= int(voices)
                    and r['ticks'] >= 35 and 0 < r['maxReads'] <= 2048 for r in runs), name)
    samples = live['samples']
    require(len(samples) == 8 and
            abs(samples['low-fixed']['room']['decaySec']-samples['high-fixed']['room']['decaySec']) < .01 and
            samples['high-adaptive']['room']['decaySec'] > 2*samples['low-adaptive']['room']['decaySec'] and
            samples['high-adaptive']['audio']['lateEnergy'] > samples['low-adaptive']['audio']['lateEnergy'] and
            samples['alley-adaptive']['room']['decaySec'] > samples['shelter-adaptive']['room']['decaySec'],
            'Courtyard, street and shelter measurements')
    page = (DOCS/'声学对比试听.html').read_text(encoding='utf8')
    scenes = json.loads(re.search(r'const scenes=(\[.+?\]);\n', page)[1])
    recordings = {s['key']+'-'+mode:b64decode(clip['wave'], validate=True) for s in scenes
                  for mode,clip in zip(('fixed','adaptive'),s['clips'],strict=True)}
    require(recordings.keys() == samples.keys() and
            acoustic_demo.render(live, recordings, handbook=True) == page, 'Eight game recordings and preset chart')
    compare = reports['preset-benchmark']
    require(compare['baselineSha256'] == PRESETS_BASELINE['client'] and
            compare['benchmarkSha256'] == digest(ROOT/'tools/dsp/PresetBenchmark.java') and
            compare['driverSha256'] == digest(ROOT/'tools/preset_bench.py') and
            compare['order'] == ['baseline','current','current','baseline']*2, 'Balanced preset benchmark')
    for key,version,modes in [('current',VERSION,['LIGHT',*presets]),('baseline','1.0.4+mc26.2',['LIGHT','BASELINE'])]:
        block = compare[key]
        cases = set(product(('PARTITION','COURT','FIELD'),(1,7),(True,False),modes))
        require(block['version'] == version and block['processes'] == 4 and block['warmupTicks'] == 691200
                and block['ticksPerPass'] == 800 and block['passes'] == 9 and len(block['rows']) == len(cases)
                and {(r['place'],r['voices'],r['moving'],r['mode']) for r in block['rows']} == cases, key)
        for row in block['rows']:
            require(len(row['cpuNsByProcess']) == 4 and row['maxReads'] <= 2048, 'Repeated measurements')
            for times,cpu in zip(row['cpuNsByProcess'],row['cpuUsByProcess'],strict=True):
                require(len(times) == 9 and min(times) > 0 and abs(statistics.median(times)/800000-cpu) < .000051,
                        'CPU time per tick')
            require(abs(row['cpuUsPerTick']-statistics.median(row['cpuUsByProcess'])) < .000006, 'Trial median')
    sweep = reports['pcm-sweep']
    benchmark = ('ed7e35ba59479672c505e5bbf09fa4324ab4d14e77cea9ceb8eec250ab62e1e0'
                 if frozen else digest(ROOT/'tools/dsp/TuningSweep.java'))
    combinations = 256 if frozen else 4 * 256 + 12
    count = (combinations + 5) * 12
    rates = [8000,44100,48000,96000,192000]
    require(sweep['benchmarkSha256'] == benchmark and
            sweep['backend'] == 'AVX2' and sweep['presets'] == 5 and sweep['customCombinations'] == combinations and
            sweep['syntheticScenes'] == 12 and sweep['profilesPerRate'] == count and
            sweep['sampleRates'] == rates and sweep['pcmFramesCompared'] == count * sum(hz//65 for hz in rates),
            'Native and Java PCM sweep')


def check_release_ui(reports, probe):
    layout = reports['library-layout']
    rows = {'640x360':7,'456x256':5,'640x480':7,'427x320':6,'427x300':6,'320x240':4,'854x480':8}
    require(layout['testSha256'] == probe and len(layout['checks']) == 8 and len(layout['cases']) == len(rows)
            and {r['screen']:r['rows'] for r in layout['cases']} == rows and
            abs(layout['transport']['delta']-5000) <= 2 and abs(layout['transport']['volume']-.60) < .001,
            'Library layout and playback controls')
    gui = reports['screenshots']['gui']
    expected = {'library.png', 'settings.png', 'stage.png', 'acoustics.png'}
    if 'settings' in reports:
        expected.update({'edges.png', 'returns.png', 'reverb.png', 'compact-edges.png',
                         'eight-turns.png', 'overhang.png', 'tuned-hall.png'})
    require(set(gui) == expected and gui == {f.name:digest(f) for f in (DOCS/'gui').glob('*.png')},
            'Current GUI images')
    library = next(r for r in layout['cases'] if r['screen'] == '640x360')
    settings = reports.get('settings') or json.loads((EVIDENCE/'release/settings.json').read_text())
    online = next(r for r in settings['additional'] if r['screen'] == 'online-640x360')
    require(library['scale'] == online['scale'] == 3 and gui['library.png'] == library['images']['library']
            and gui['settings.png'] == online['sha256'], '1080p gallery at 3x GUI scale')
    check_rolling(reports['rolling'], probe, PREVIOUS_RELEASE)


def check_rolling(rolling, probe, previous):
    require(rolling['previous'] == previous and rolling['testSha256'] == probe and
            rolling['serverSha256'] == digest(SERVER_JAR) and len(rolling['checks']) == 2 and
            rolling['pairs'].keys() == previous.keys(), 'Rolling upgrade inputs')
    for side,pair in rolling['pairs'].items():
        require(pair['compatibility'] == 'joined' and set(pair['start']) == set(pair['end']) == {'-1','0'} and
                pair['requests']['/signal/900001'] == pair['requests']['/signal/900002'] == 1, side)
        for voice, start in pair['start'].items():
            end = pair['end'][voice]
            require(start['cursor'] == end['cursor'] and start['sync'] < end['sync'] and
                    start['pos']+5000 < end['pos'] and start['bytes'] < end['bytes'], 'Mixed-version clock')


def check_evidence():
    expected = digest(JAR)
    # Evidence may include public catalogue names and synthetic fixture
    # identifiers. URLs, private paths and headers have no place in it.
    for path in EVIDENCE.rglob('*'):
        if path.suffix not in ('.json','.xml','.txt'):continue
        raw=path.read_text(encoding='utf-8')
        require(not re.search(r'(?i)(?:https?://|/home/|/Users/|accessToken|Authorization:|Cookie:|Bearer )',
                              raw),'Private or external reference '+path.name)
    reports = {path.stem: json.loads(path.read_text(encoding='utf8')) for path in EVIDENCE.glob('*.json')}
    for name, report in reports.items():
        require(report['sha256'] == expected, f'{name} was tested against a different jar')
        if 'serverSha256' in report or name in ('servers','verify-servers','minimal-server','http-multiplayer',
                                               'quality','jade','jade-pack','engraver','paths','paths-hrtf','pulse',
                                               'listeners','trial','workers','sound-cost','path-benchmark','path-examples',
                                               'room-footprint','alignment','stations','station-restart','materials','bass',
                                               'ceiling','hall-loops','path-keys-pack','retry'):
            require(report.get('serverSha256')==digest(SERVER_JAR),name+' server hash')
        if 'runs' not in report:
            require(report['result'] == 'pass', name)
    import release_extra
    probe = check_probes()
    release_extra.check(probe)
    check_acoustic_settings(reports, probe)
    check_release_ui(reports, probe)
    check_rooms(reports)
    check_wall_demo(reports)
    check_ceiling(reports)
    check_hall_loops(reports)
    check_paths(reports)
    check_workers(reports)
    check_peers(reports)
    check_cost(reports)
    check_alignment(reports)
    check_footprint(reports)
    check_integrations(reports)
    check_new_features(reports)
    check_tuning(reports)
    check_retry(reports['retry'],reports['pause'],(EVIDENCE/'retry.txt').read_text())
    for name in ('pack', 'metadata', 'live-server', 'minimal-server', 'spatial', 'grant'):
        require(name in reports, name)
    require(reports['grant']['mediaRequests'] == 0, 'Metadata-only consent check')
    for name, n in [('http-multiplayer', 23), ('local-multiplayer', 22), ('restart', 5), ('live-server',7),
                    ('upgrade', 6), ('interactions', 10), ('admin', 11), ('direction', 6), ('many-boxes',12),('library',8),
                    ('subtitles',9),('pause',6),('focus',8),('focus-plain',8),('focus-pack',8),
                    ('recovery',6),('workbench',5),('song-filter',5),('preview-focus',6),('engraver',6)]:
        require(len(reports[name]['checks']) == n, name)
    require(len(reports['interactions']['feedback']) == 8, 'Missing feedback samples')
    for name,pack in [('cabinet',False),('cabinet-pack',True)]:
        test=reports[name]
        require(test['pack']==pack and len(test['checks'])==(5 if pack else 7),name+' edition coverage')
        require(test['requests']['before']==test['requests']['after'] and min(test['requests']['before'])>0,
                name+' texture switch reopened audio')
        changed=test['changedPixels']
        require(max(200,4*changed['ordinary'])<changed['collector']<2200,name+' rendered image comparison')
        states=test['states']
        for key in ('collector','personalOn','serverOn','ended','chunkReturn','saved')+(() if pack else ('lateJoin','restart','guestOnMuted')):
            require('box x=0 edition=false sprite=minecraft:block/jukebox_side brass=0' in states[key] and
                    'box x=2 edition=true sprite=minecraft:block/jukebox_side brass=20' in states[key] and
                    'cloudvinyl:block/collector_inlay=20' in states[key],name+' '+key)
        for key in ('empty','replaced','ordinary','personalOff','serverOff'):
            require(states[key].count('sprite=minecraft:block/jukebox_side brass=0')==2,name+' '+key)
        if not pack:
            require('server=false personal=true' in states['guestLimited'] and
                    'server=true personal=false' in states['guestOff'] and
                    'server=true personal=true' in states['denied'],'cabinet permissions')
    patterns=reports['admin']['patterns']
    table=reports['workbench']
    require(table['finalInventory']==['cloudvinyl:binder','cloudvinyl:blank_record','cloudvinyl:channel_station','cloudvinyl:engraver','cloudvinyl:spotlight','cloudvinyl:unsealer'] and
            [v[1] for v in table['updates']]==['blankRecipe','crafting','blankRecipe','blankRecipe','engraverRecipe',
            'binderRecipe','toggleRecipe','toggleRecipe','channelRecipe','toggleRecipe','toggleRecipe',
            'spotlightRecipe','toggleRecipe','toggleRecipe','unsealerRecipe','toggleRecipe','toggleRecipe'],
            'Open survival crafting table and resulting inventory')
    require(patterns['blank'][3:6]==['minecraft:diamond_block','','minecraft:amethyst_block']
            and patterns['engraver'][1]=='minecraft:nether_star', 'Basic recipe editors')
    for name in ('http-multiplayer','local-multiplayer'):
        grids=reports[name]['basicRecipes']
        require(grids['blankRecipe']==patterns['blank'] and
                grids['engraverRecipe']==['','','','minecraft:jukebox','minecraft:emerald','','','minecraft:redstone',''],
                name+' guest recipe sync')
    library=reports['library']['samples']
    require(library['metadataKeys']==['favorites','history','version'],'Unexpected personal data')
    browse=library['browseAndReturn']
    require(browse['/signal/900001']==browse['/signal/900005']==1 and
            browse['/api/song/enhance/player/url']==2,'Repeated requests when returning to a track')
    subtitles=reports['subtitles']
    snapshots=subtitles['samples']
    for name,values in {
        'sameSong':('instances=2 range=64.0','rows=1 visible=1','arrow=>'),
        'rotated':('instances=2','arrow=<'), 'switched':('closest=3.5','arrow=<'),
        'partialEject':('instances=1','closest=-2.5 arrow=>'),
        'otherSounds':('vanilla=','rows=1 visible=1'), 'differentSongs':('rows=2 visible=2','arrow=<','arrow=>'),
        'preview':('正在试听','range=Infinity','arrow=-'), 'muted':('… · ','rows=1 visible=1'),
        'fastReturn':('rows=2 visible=2','range=64.0')
    }.items():
        require(all(value in snapshots[name] for value in values),name+' vanilla captions')
    fitted,raw,limit=map(int,re.search(r'width=(\d+) raw=(\d+) limit=(\d+)',snapshots['hotbar']).groups())
    require(140<fitted<=limit<raw and raw>800,'Long item title must fit the compact HUD')
    require(subtitles['requests']=={'900001':3,'900002':2},'Unexpected caption-only media requests')
    paused=reports['pause']
    require(paused['requests']=={'900001':1,'900002':1,'900022':1},'A pause reopened a stream')
    for name in ('bufferingPause','playingPause','devicePause'):
        require(paused[name]['wave']['peak']<=1,name+' leaked audio while paused')
    require(paused['bufferingPause']['end']['900022']['state']=='none','Delayed start while paused')
    session=paused['playingPause']
    for key,row in session['begin'].items():
        require(row['state']=='paused' and session['end'][key]['epoch']-row['epoch']>15000,'Long pause')
        for field in ('pos','sample','pipe','bytes'):
            require(row[field]==session['middle'][key][field]==session['end'][key][field],'Pause '+field)
        require(row['pipe']==session['resume'][key]['pipe']==session['checked'][key]['pipe'],'Clock rewind on resume')
    old_pause=json.loads((EVIDENCE/'baseline/pause-previous.json').read_text(encoding='utf8'))
    require(old_pause['sha256']!=expected and old_pause['bufferingPause']['wave']['peak']>1 and
            old_pause['bufferingPause']['end']['900022']['state']=='playing','Singleplayer regression baseline')
    old_focus=json.loads((EVIDENCE/'baseline/focus-previous.json').read_text(encoding='utf8'))
    require(old_focus['sha256']!=expected and old_focus['beforeSwitch']['peak']<=1 and
            old_focus['switches'][0]['wave']['peak']>1 and 'failed=1' in old_focus['loss']['state'],
            'Dynamic FPS and channel loss regression baseline')
    for name in ('focus','focus-plain','focus-pack'):
        focus=reports[name]
        require(focus['dynamicFPS']==(None if name=='focus-plain' else old_focus['dynamicFPS']),name+' mod selection')
        require(len(focus['switches'])==4 and focus['beforeSwitch']['peak']<=1 and
                focus['after']['minSectionRms']>1,name+' pause menu')
        for i,entry in enumerate(focus['switches']):
            require(('focused='+str(bool(i%2)).lower()+' ') in entry['window'] and 'paused=true' in entry['window']
                    and entry['wave']['peak']<=1,name+' focus change')
            for sid,start in focus['begin'].items():
                require(entry['voices'][sid]['state']=='paused' and
                        all(entry['voices'][sid][k]==start[k] for k in ('pos','bytes','pipe','sample')),
                        name+' sample advanced while paused')
        require(focus['autoPause']['background']['peak']<=1 and focus['autoPause']['foreground']['peak']<=1 and
                focus['pausedLoss']['wave']['peak']<=1 and focus['commandStop']['peak']<=1,name+' unexpected output')
        require('ready=2 channels=2' in focus['loss']['state'] and focus['reinsert']['wave']['minSectionRms']>1 and
                focus['requests']=={'900001':2,'900002':1} and focus['grants']==3,name+' replay')
    require(reports['focus-pack']['packMods']==reports['pack']['mods'],'Different packs used in menu and game')
    repair=reports['recovery']
    require(repair['grants']==5 and repair['previewRetry']['requestsBefore']==repair['previewRetry']['requestsAfter']
            ==repair['requests']=={'900001':4,'900002':1} and
            0<=repair['previewRetry']['resumed']-repair['previewRetry']['stopped']<1200,
            'Local preview retry reopened the media stream or rewound playback')
    require(repair['silence']['peak']<=1 and all(repair[k]['minSectionRms']>1 for k in
            ('backgroundWave','recoveredWave','reinsertWave','previewWave')),'Multiplayer channel recovery')
    for stage in ('background','foreground','loss1','loss2','loss3','all'):
        entry=repair['states'][stage]
        require('ready=3 channels=3 feeds=2 windows=2 pool=2 failed=0' in entry['mix'] and
                all(x['state']=='playing' for x in entry['rows']),stage+' failed to mix all voices')
    bank=reports['many-boxes']['samples']
    require(bank['fourDuplicates']['gains']==[4.0]*4,'Vanilla record sound instance volume')
    def media(key):
        return {p:n for p,n in bank[key]['requests'].items() if p.startswith('/signal/')}
    def total(key):
        return sum(media(key).values())
    require(total('catalog')==0 and total('fourDuplicates')==1 and total('mixed')==3,'Song reuse')
    require('channels=4 feeds=1 windows=1' in bank['fourDuplicates']['state'],'Decode sharing')
    require('channels=7 feeds=3' in bank['mixed']['state'],'Mixed playback')
    require(media('mixed')==media('hrtf') and total('plusPreview')==4,'HRTF and authorization isolation')
    require('channels=6 feeds=3' in bank['plusPreview']['state'] and '8/8' in bank['plusPreview']['state']
            and media('pausedWorld')==media('plusPreview'), 'Stream budget')
    for key in ['muted','unmuted','outside','reentered','ejected','lastCopyRemoved']:
        require(media(key)==media('plusPreview'),key+' reopened a media stream')
    require(media('dense')==media('denseMoved') and 'tracked=14' in bank['dense']['state'],'14-box handoff')
    require(total('forty')==total('dense')+7 and 'tracked=32 ready=7' in bank['forty']['state'],'40-box limit')
    require(total('fortyMoved')==total('forty')+1 and media('fortyMoved')==media('fortyBack'),'Handoff')
    require(bank['frontRow']['stableListener'] and 'tracked=14' in bank['frontRow']['state']
            and 'channels=7 feeds=1 windows=1' in bank['frontRow']['state'], 'Front row')
    require(len(bank['backRow']['playheadsMs'])==7 and min(bank['backRow']['playheadsMs'])>1000, 'Row continuity')
    for key in ('backRow','afterClock'):
        require('tracked=7 ready=7 channels=7 feeds=1 windows=1' in bank[key]['state']
                and bank[key]['requests']==bank['frontRow']['requests'],key)
    require('pool=0 ' in bank['emptyAfterRows']['state'],'Last row ejected')
    attempts=bank['failedAfterHeartbeat'].get('attemptsMs',[])
    require(media('failedGroup').get('/signal/900011')==1 and
            media('failedAfterHeartbeat').get('/signal/900011')==3 and
            len(attempts)==3 and attempts[1]-attempts[0]>=1000 and attempts[2]-attempts[1]>=2000 and
            'failed=20' in bank['failedAfterHeartbeat']['state'],'Retry storm')
    require('pool=0 ' in bank['disconnected']['state'],'Pool teardown')
    require(sorted(v['audio'] for v in reports['direction']['requests'].values())==[1,2],'Device reload')
    for k in ('http-multiplayer','local-multiplayer'):
        by_client=reports[k]['mixedOpenALGain']
        require(len(by_client)==2 and all(len(v)==2 and abs(v[0]-v[1])<.001 for v in by_client.values()),k)
        require(all(v==[1.,1.] for v in by_client.values()) and reports[k]['halfRecordsGain']==[.5,.5],
                k+' vanilla jukebox category and source gains')
    stalls=reports['frame-stalls']
    previous=(EVIDENCE/'baseline/frame-stalls-previous.txt').read_text(encoding='utf8')
    require(expected not in previous and 'ready=0 channels=0 feeds=0 windows=0 pool=0 failed=6' in previous,
            'Missing reference for exhausted audio queue')
    require(stalls['stallMs']==1750 and len(stalls['scenarios'])==2,'Long frames')
    for index,case in enumerate(stalls['scenarios']):
        require(case['directional']==case['preview']==bool(index),'Render gap coverage')
        before,after=case['before'],case['after']
        require(before['cursors']==after['cursors'] and case['output']['minSectionRms']>1,'Stall broke queued PCM')
        require(before['requests']==after['requests'] and
                before['requests']['/api/song/enhance/player/url']==3+index,'Long frame reopened a stream')
        require('ready=6 channels=6 feeds=3 windows=3 pool=3 failed=0' in after['state'] and
                len(after['positions'])==6 and all(after['positions'][key]-value>1750 for key,value in before['positions'].items()),
                'Did not resume all sources after long frame')
    cleanup=(EVIDENCE/'disconnect.txt').read_text(encoding='utf8')
    require(re.search('connected=true covers=[1-9]',cleanup) and
            cleanup.count('connected=false covers=0 pending=0 operator=false records=0 audio=0 preview=false')>=2,
            'Incomplete world teardown')
    old = json.loads((EVIDENCE/'baseline/items-1.0.0.json').read_text(encoding='utf8'))
    require(old['sha256']==reports['upgrade']['originalSha256']!=expected, 'Baseline source')
    require('slots=[]' in old['snapshots']['open_tab'] and 'visible=[]' in old['snapshots']['open_jei'],
            'Missing original failure')
    for name in ('items','items-pack','items-older'):
        record=reports[name]
        require(record['pack']==(name=='items-pack') and len(record['checks'])==6, name)
        for station,part in [('binderRecipe','ender_pearl'),('channelRecipe','ender_eye'),
                             ('spotlightRecipe','spyglass'),('unsealerRecipe','echo_shard')]:
            for phase,shape in [('default','3x3'),('changed','3x1')]:
                text=record['snapshots'][station+'_'+phase]
                require('count=1 shape='+shape in text and 'minecraft:'+part in text,name+' '+station)
        for target,custom in (('blank','3x1'),('machine','2x2')):
            for stage in ('custom','unhide','reset'):
                key=stage+'_'+target
                shape='3x3' if stage=='reset' else custom
                require('count=1 shape='+shape in record['snapshots'][key],name+' '+key)
        require(record['jei'] and record['modernfix'], name+' dependencies')
        require(record['jei']==('30.35.0.223' if name=='items-older' else '30.48.0.244'),name+' JEI version')
        states=[('first','c900001'),('open','c900001, c900002, c900003'),('removed','c900001, c900003'),
                ('readded','c900001, c900002, c900003'),('restored','c900001, c900003'),('end','')]
        for i in range(3):
            states.extend([(f'pair{i}','c900001, c900002'),(f'trio{i}','c900001, c900002, c900003')])
        for key,ids in states:
            require(f'slots=[{ids}]' in record['snapshots'][key+'_tab'] and
                    f'visible=[{ids}] displayed=true' in record['snapshots'][key+'_jei'], (name,key))
    for enabled,name in enumerate(['spatial','spatial-hrtf']):
        report=reports[name]
        require(report['directionalAudio']==bool(enabled) and report['alcHrtfStatus']==enabled
                and not report['sourceRelative'],name)
        windows=report['windows']
        left,right=windows['left']['moving'],windows['turned']['moving']
        require(left[0]>left[1]*1.5 and right[1]>right[0]*1.5, name+' rotation')
        require(max(max(windows[k]['moving']) for k in ('muted','outside','ejected'))<1, name+' silence')
        require(0 < windows['far']['relativeRms'] < windows['middle']['relativeRms'] < windows['near']['relativeRms'],
                name+' attenuation')
        require(all(.45 < windows[k]['correlation'] <= 1 and 0 <= windows[k]['signalLagMs'] < 750
                    for k in ('near','middle','far')), name+' playback alignment')
        levels=reports['levels-hrtf' if enabled else 'levels']
        require(levels['directionalAudio']==bool(enabled) and levels['sampleRate']==48000, name+' mix output')
        for key,voices,feeds,requests in [('single',1,1,1),('four',4,1,2),('seven',7,1,3),('mixed',7,3,5)]:
            reading=levels['samples'][key]
            require((reading['channels'],reading['feeds'])==(voices,feeds) and reading['minSectionRms']>1 and
                    sum(reading['requests'].values())==requests and reading['frames']>=96000,key)
            require(reading['openALGain']==[1.]*voices,name+' '+key+' vanilla gain per source')
        require(levels['samples']['ejected']['peak']<=1,name+' final silence')
    actual={f.name:digest(f) for f in (DOCS/'screenshots').glob('*.png')}
    require(actual=={n:o['sha256'] for n,o in reports['screenshots']['images'].items()}, 'Screenshot mismatch')
    from gather import jade_detail
    from PIL import Image
    with TemporaryDirectory() as tmp:
        copy=Path(tmp)/'jade-detail.png'
        panel=jade_detail(DOCS/'screenshots',copy)
        stored=reports['screenshots']['jadeDetail']
        with Image.open(copy) as a, Image.open(EVIDENCE/'jade-detail.png') as b:
            require(panel['sources']==stored['sources'] and list(panel['crop'])==stored['crop'] and
                    stored['sha256']==digest(EVIDENCE/'jade-detail.png') and a.size==b.size and
                    a.tobytes()==b.tobytes(),'Jade screenshots')
    detail=reports['screenshots']['cabinetDetail']
    require(detail['sha256']==digest(EVIDENCE/'cabinet-detail.png') and
            detail['sources']==['cabinet-pack.png','cabinet-pack-disabled.png'] and
            all(f in actual for f in detail['sources']), 'Missing inlay comparison')
    loaders = ['0.19.3', '0.19.4', '0.19.5', '0.20.1']
    apis = ['0.154.0', '0.161.2']
    menus = [None, '20.0.0', '20.0.4', '20.0.5']
    runs = reports['clients-full']['runs']
    combos = {(r['loader'], r['api'], r['modmenu']) for r in runs if r['result'] == 'pass'}
    require(len(runs) == 32 and combos == set(product(loaders, apis, menus)), 'Client matrix incomplete')
    for key in ('clients', 'servers'):
        def results(name):
            return [{k: v for k, v in r.items() if k != 'instance'} for r in reports[name]['runs']]
        require(results('verify-' + key) == results(key), 'Rebuild differs: ' + key)
    rows = reports['servers']['runs']
    passed = [row for row in rows if row['result'] == 'pass']
    require(len(passed) == 8 and {(r['loader'], r['api']) for r in passed} == set(product(loaders, apis)),
            'GameTest matrix incomplete')
    require(any(r['loader'] == '0.19.2' and r['result'] == 'expected rejection' for r in rows), 'Minimum loader')
    for row in passed:
        cases = ET.parse(EVIDENCE / 'gametest' / (row['instance'] + '.xml')).findall('.//testcase')
        names = {c.get('name') for c in cases}
        require(len(cases) == 38 and all(not len(c) for c in cases) and 'minecraft:always_pass' in names
                and sum(name.startswith('cloudvinyl_test:') for name in names) == 37
                and all(any(part in name.lower().replace('_','') for name in names) for part in
                        ('basicrecipes','stampcodecandrecipes','channeljoinandstop','restoredchannelorder','boundprotectionandloop',
                         'filefollowerkeepsaudioref','directfollowerkeepsaudioref','bindandtune','standardstationpolicy','mastergatesfollowers','masterloopandwithdrawal',
                         'masterisolationandbreak','channelrolecodec','receivercomponents','tuneandextend','bulkandpolicy',
                         'mixedtrayrestart','detachandretune','mastertakeover','latestinsertionwins','borrowedlock',
                         'destructiveremoval','rolechanges','tunelights','lampfollowsmaster','unsealreceiver','unsealowneronly')), row)
    count = 0
    for xml in (EVIDENCE / 'junit').glob('*.xml'):
        suite = ET.parse(xml).getroot()
        require(all(suite.get(k) == '0' for k in ('errors', 'skipped', 'failures')), xml.name)
        count += len(suite.findall('testcase'))
    expected_tests = 290 if expected == FROZEN_105 else 327
    require(count == expected_tests, f'Incorrect test count {count}, expected {expected_tests}')
    report = (DOCS / '测试报告.md').read_text(encoding='utf8')
    require(all(digest(f) in report and str(f.stat().st_size) in report for f in SIDES), 'Update test report')
    print(f'Verified {count} unit tests, 8 GameTest suites, 32 clients, upgrade, JEI, 40 jukeboxes and both HRTF states')


class GuideLinks(HTMLParser):
    def __init__(self):
        super().__init__()
        self.ids = set()
        self.refs = []
        self.trace = {}
        self.points = []

    def handle_starttag(self, tag, attrs):
        if tag=='button' and 'data-points' in dict(attrs):
            self.points.append([float(n) for n in dict(attrs)['data-points'].split()])
        if tag=='option':
            row=dict(attrs)
            if 'data-slots' in row:
                self.trace[row['value']]=(row['data-slots'],row['data-metrics'])
        for key, value in attrs:
            if key == 'id':
                require(value not in self.ids, f'Duplicate id {value}')
                self.ids.add(value)
            if key in ('src', 'href') and not value.startswith('data:image/png;base64,'):
                self.refs.append(value)


def check_manual(files):
    visible = {p.resolve() for p in files}
    from readme_art import badges
    readme = (ROOT / 'README.md').read_text(encoding='utf8')
    for path, graphic in badges():
        require(path.read_text(encoding='utf8') == graphic and path.relative_to(ROOT).as_posix() in readme,
                f'Stale or missing README badge: {path.name}. Run tools/readme_art.py')
    for jar in SIDES:
        require(f'`{jar.name}`' in readme, f'Update installation table for {jar.name}')
    # Only the README may link out, and only to the matching release and its actual artifacts.
    releases = 'https://github.com/csforganization/cloudvinyl/releases'
    tag = quote('v' + VERSION)
    downloads = {f'{releases}/download/{tag}/{quote(name)}'
                 for name in (JAR.name, SERVER_JAR.name, BASE + '-install.zip')}
    downloads.add(f'{releases}/tag/{tag}')
    linked = set()
    html = DOCS / 'index.html'
    guide = GuideLinks()
    guide.feed(html.read_text(encoding='utf8'))
    guide.close()
    geometry=json.loads((EVIDENCE/'geometry.json').read_text())
    bench=json.loads((EVIDENCE/'path-benchmark.json').read_text())
    java={r['rays']:r['medianUs'] for r in geometry['java']['firstHits']}
    points=[[java[r['rays']],*(r[k]['median'] for k in ('cpu','resident','updated'))]
            for r in geometry['hardware']['tests']]
    points.extend([r['java']['oneCorePercent'],r['native']['oneCorePercent']] for r in bench['runs'])
    live=json.loads((EVIDENCE/'sound-cost.json').read_text())
    modes=('dry','light','java','native')
    points.append([live['summary'][mode]['oneCorePercent'] for mode in modes])
    points.extend(list(row) for row in zip(*(
        [x['oneCorePercent'] for x in live['samples'] if x['mode']==key] for key in modes),strict=True))
    require(guide.points==points and {'ray-comparison','dsp-comparison','mixer-comparison','performance-help'}<=guide.ids,
            'Performance data must match hardware experiments and in-game observations')
    snapshots=json.loads((EVIDENCE/'many-boxes.json').read_text(encoding='utf8'))['samples']
    require(len(guide.trace)==27 and list(guide.trace)==list(snapshots),'Playback trace order')
    last=0
    for key,reading in snapshots.items():
        slots,metrics=guide.trace[key]
        values=[int(n) for n in metrics.split()]
        count=sum(n for path,n in reading['requests'].items() if path.startswith('/signal/'))
        state=reading['state']
        expected=[int(re.search(word+r'=(\d+)',state)[1]) for word in ('tracked','channels','feeds','windows')]
        require(values==[*expected,count-last] and len(slots)==8
                and sum(letter.isalpha() for letter in slots)==expected[1],key+' trace metrics')
        last=count
    targets = set()
    for page in files:
        if page.suffix not in ('.md', '.html'):
            continue
        text = page.read_text(encoding='utf8')
        if page.name=='环境试听.html':
            require(digest(JAR) in text and 'const rows=' in text,'Missing acoustic comparison')
            continue
        if page.name in ('隔墙试听.html','声学对比试听.html','楼下声路对比试听.html','声学调参.html'):
            require(page.name in {unquote(ref) for ref in guide.refs},
                    'Link the offline comparison in the handbook: '+page.name)
            continue
        require('{{' not in text, f'Placeholder in {page}')
        if page == html:
            require(digest(JAR) in text, 'Rebuild the handbook')
            links = guide.refs
        else:
            links = re.findall(r'\]\(([^)]+)\)', text)
        for ref in links:
            if page == ROOT / 'README.md' and ref in downloads:
                linked.add(ref)
                continue
            link = urlsplit(ref)
            require(not link.scheme and not link.netloc, ref)
            target = (page.parent / unquote(link.path)).resolve() if link.path else page.resolve()
            require(target in visible, f'Broken link in {page.name}: {ref}')
            if link.fragment:
                fragment=unquote(link.fragment)
                require((target == html and fragment in guide.ids) or
                        (target == DOCS/'安装与管理.md' and re.fullmatch(r'[\u4e00-\u9fff]+',fragment)
                         and '### '+fragment in target.read_text(encoding='utf8').splitlines()) or
                        (target == DOCS/'环境试听.html' and fragment=='paths' and 'id="paths"' in target.read_text()),ref)
            if page == html:
                targets.add(target)
    require(linked == downloads, f'Missing release links: {downloads - linked}')
    shots = set((DOCS / 'screenshots').glob('*.png'))
    extra_shots = {'retry-jade', 'workbench-spotlight', 'workbench-unsealer',
                   'jei-spotlightRecipe', 'jei-unsealerRecipe'}
    require(len(shots) == 182 and extra_shots <= {p.stem for p in shots} and shots <= targets, f'Missing screenshot links: {shots-targets}')
    for sample in (DOCS / 'examples').glob('*.json'):
        json.loads(sample.read_text(encoding='utf8'))
    print(f'Verified all Markdown links, {len(guide.refs)} offline HTML references and {len(shots)} screenshots')


def under(directory, allowed):
    return [p for p in directory.rglob('*') if p.is_file() and p.suffix in allowed]


def archive(output, files):
    entries = {}
    for path in files:
        require(not path.is_symlink() and path.is_file() and path.resolve().is_relative_to(ROOT), path)
        name = SIDES[path]+'/'+path.name if path in SIDES else path.relative_to(ROOT).as_posix()
        require(not name.lower().endswith(SOUND + ('.log', '.class', '.pyc')), name)
        require(not name.endswith('.jar') or path in SIDES or path==WRAPPER, name)
        if name.lower().endswith(NATIVE):
            require(path in {LIBS/filename(k) for k in TARGETS},name)
        require(name not in entries, f'Duplicate entry {name}')
        entries[name] = path
    with ZipFile(output, 'w') as package:
        for name, path in sorted(entries.items()):
            info = ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.external_attr = (0o100755 if name == 'gradlew' else 0o100644) << 16
            package.writestr(info, path.read_bytes(), compress_type=ZIP_DEFLATED, compresslevel=9)
    with ZipFile(output) as package:
        require(package.testzip() is None, output)
        if 'gradlew' in entries:
            require(package.getinfo('gradlew').external_attr >> 16 & 0o111, 'gradlew permissions')
        else:
            for file,side in SIDES.items():
                require(sha256(package.read(side+'/'+file.name)).hexdigest() == digest(file), 'Unexpected '+side+' jar')
    print(f'{output.name}: {len(entries)} files, {output.stat().st_size} bytes')


def project_files():
    project = [ROOT / f for f in ('.gitignore', '.gitattributes', 'settings.gradle', 'build.gradle', 'gradlew',
                                   'gradlew.bat', 'gradle.properties', 'gradle/wrapper/gradle-wrapper.properties')]
    project += [WRAPPER] + sorted((ROOT / 'tools').glob('*.py'))
    project += under(ROOT / 'tools/templates', {'.html'})
    project += under(ROOT / 'tools/dsp', {'.cpp','.java','.md','.c','.json'})
    for side in SIDES.values():
        project += [ROOT/side/'build.gradle']
        project += under(ROOT/side/'src', {'.java', '.md', '.json', '.png', '.mcmeta', '.txt', '.csv', '.vsh', '.fsh', '.glsl', '.c', '.dll', '.so', '.dylib'})
    return project


def main():
    check_jar()
    check_evidence()
    write_bundle()


def write_bundle():
    manual = [ROOT / 'README.md', ROOT / 'LICENSE'] + under(DOCS, {'.md', '.json', '.json5', '.xml', '.txt', '.png', '.jpg', '.svg', '.html'})
    check_manual(manual)
    project = project_files()
    DIST.mkdir(parents=True,exist_ok=True)
    with TemporaryDirectory(dir=DIST) as tmp:
        temp = Path(tmp)
        targets = [temp / jar.name for jar in SIDES]
        for jar,target in zip(SIDES,targets):
            shutil.copyfile(jar, target)
        install = temp / (BASE + '-install.zip')
        source = temp / (BASE + '-source.zip')
        archive(install, manual + list(SIDES))
        archive(source, manual + project)
        files = targets + [install, source]
        sums = temp / 'SHA256SUMS'
        sums.write_bytes(''.join(f'{digest(f)}  {f.name}\n' for f in files).encode('ascii'))
        for path in files + [sums]:
            path.replace(DIST / path.name)
    print('Release ready in', DIST)


if __name__ == '__main__':
    main()
