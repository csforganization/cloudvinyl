"""Loopback acoustic materials and real keyboard routing. Synthetic noise only."""
import json,re,shutil,time,subprocess
from qa import JAR,SERVER_JAR,WORK,Instance,digest,fresh
from multiplayer import extra_operators, options, profile
from renditions import until,http
from path_tracing import sample

def run(o):
    name=o.prefix+'materials'
    world=fresh(name)
    assert 'eula=true' in open(o.eula_file).read().splitlines()
    shutil.copyfile(o.eula_file,world/'eula.txt')
    (world/'ops.json').write_text(json.dumps([profile('VinylTest',2),*extra_operators(o.owner)]))
    ear=fresh(name+'ear')
    out=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),instance=name,checks=[],readings={},levels={},views={})
    def ok(t):print('PASS',t,flush=True);out['checks'].append(t)
    signal=ear/'lossless.flac'
    subprocess.run(['ffmpeg','-loglevel','error','-nostdin','-f','lavfi','-i',
        'anoisesrc=d=158:sample_rate=48000:amplitude=0.045:seed=202612:color=white',str(signal)],check=True)
    wave=ear/'mix.wav'
    flags=['--fixture','--stage','duo']
    with Instance(name,'server',*flags,port=o.port).ready() as s,Instance(name+'ear','client',*flags,
        '--menu','20.0.5','--capture-noise','--connect','--height','960',port=o.port).ready(True) as c:
        c.do('focus','clear','mouse 4 4','slot 2')
        for cmd in ['gamerule random_tick_speed 0','gamerule advance_time false','gamerule send_command_feedback false',
            'time set noon','weather clear','tp VinylTest 0.5 -60 -4.5 22 -8',
            'fill -8 -60 -10 8 -52 7 minecraft:smooth_stone hollow','fill -7 -60 -9 7 -60 6 oak_planks',
            'fill -7 -60 -9 7 -60 6 air','fill -7 -52 -9 7 -52 6 sea_lantern']:
            s.console(cmd)
        def wall(block,z=0):s.console(f'fill -7 -60 {z} 7 -53 {z} minecraft:{block}')
        s.do('bank 3:31:c')
        c.check('mix','tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0',timeout=15)
        first=http(c)
        def read(name,kind,route='TRANSMITTED',verify=lambda v:True):
            def good(d):
                v=d['voices']['0']
                return v.get('route')==route and v.get('first')==kind and v['dsp'] and not d['building'] and verify(v)
            val=until(c,good,timeout=8)['voices']['0']
            out['readings'][name]=val
            time.sleep(.98)
            start=wave.stat().st_size
            time.sleep(1.19)
            value=out['levels'][name]=sample(wave,start)
            print(name,kind,route,val['loss'],value['highLowDb'],flush=True)
            return val
        def view(name,on):
            msg=c.check('pathView',r'debug='+str(on).lower()+' slot=2 lines='+('[1-9]\\d* labels=1' if on else '0 labels=0')+' overlay=false',timeout=6)
            out['views'][name]=msg
        view('off',False)
        read('air','UNTAGGED','DIRECT')
        c.do('pathKey')
        view('on',True)
        c.do('third true','wait .7')
        c.shot('acoustic-direct',2.4)
        wall('stone')
        read('stone','STONE')
        c.shot('acoustic-through')
        s.console('fill 3 -60 0 3 -58 0 air')
        read('opening','STONE','EDGE')
        c.shot('acoustic-edge')
        s.console('fill -7 -57 0 7 -53 0 air')
        s.console('fill 3 -60 0 3 -58 0 stone')
        read('reflection','STONE','REFLECTED')
        c.shot('acoustic-reflect')
        c.do('third false','pathKey')
        view('offAgain',False)
        ok('F3+8 consumes held repeats once, no slot or debug overlay changes, published direct, blocked, corner and reflected gizmos')
        for block,kind in [('oak_planks','TIMBER'),('glass','GLASS'),('white_wool','FABRIC'),('iron_block','METAL'),
                            ('bookshelf','BOOKS'),('honey_block','GEL'),('sand','SAND'),('packed_ice','ICE')]:
            wall(block);read(block,kind)
        v=out['readings'];db=lambda key:out['levels'][key]['highLowDb']
        assert 0<v['glass']['loss']<v['stone']['loss']<v['oak_planks']['loss']<v['white_wool']['loss']
        assert db('glass')>db('stone')>db('oak_planks')>db('white_wool')
        assert v['bookshelf']['absorption']>v['stone']['absorption']
        ok('Material-dependent treble loss verified in the physical OpenAL mix, with different absorption for books and stone')
        wall('glass');wall('white_wool',-1)
        both=read('woolGlass','FABRIC',verify=lambda r:r['layers']==2)
        assert both['loss']>v['white_wool']['loss']
        wall('glass',-1);wall('white_wool')
        swapped=read('glassWool','GLASS',verify=lambda r:r['layers']==2)
        assert abs(both['loss']-swapped['loss'])<.002
        ok('Two crossed materials both contribute, with no first-voxel bias')
        # Contain liquids with glass on both sides. No flowing out to the player or jukebox.
        wall('glass',1)
        wall('water')
        water=read('water','GLASS',verify=lambda r:r['liquidMetres']>.95 and r['layers']==3)
        c.do('pathKey','third true','wait .7')
        view('wet',True)
        c.shot('acoustic-water')
        c.do('third false','pathKey')
        wall('air')  # drain completely before pouring lava, or vanilla makes obsidian
        time.sleep(.4)
        wall('lava')
        lava=read('lava','GLASS',verify=lambda r:r['liquidMetres']>.95 and r['directHF']<water['directHF']*.70)
        assert db('lava')<db('water')
        wall('air')
        dry=read('glassAir','GLASS',verify=lambda r:r['liquidMetres']==0 and r['layers']==2)
        assert dry['loss']<water['loss']
        ok('Enclosed flowing media change the actual spectrum, glass paths restore after fluid removal')
        wall('air',-1);wall('air',1)
        read('clearAgain','UNTAGGED','DIRECT')
        assert abs(db('clearAgain')-db('air'))<.85
        c.do('menu','wait .45','tap pathTracing','tap done','pathKey')
        c.check('pathView','debug=true slot=2 lines=0 labels=0')
        c.do('pathKey')
        assert http(c)==first and 'CV_TEST HTTP' not in s.read()
        out['requests']=first
        ok('No extra network work or drawing when path tracing is disabled')
    out['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(out,ensure_ascii=False,indent=2)+'\n')
    signal.unlink();wave.unlink()
if __name__=='__main__':run(options())
