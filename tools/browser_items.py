"""Client-facing item visibility and search with real JEI and ModernFix on a test server."""
import argparse, json, re, shutil, time
from qa import SERVER_JAR, WORK, JAR, Instance, fresh, digest
from multiplayer import profile

def run(o):
    path=fresh(o.prefix+'server')
    shutil.copyfile(o.eula_file,path/'eula.txt')
    assert 'eula=true' in (path/'eula.txt').read_text().splitlines()
    ops=[profile('VinylTest',2)]
    if o.owner:ops.append(profile(o.owner,4))
    (path/'ops.json').write_text(json.dumps(ops))
    stage=['--fixture','--stage','smoke']
    extras=['--pack'] if o.pack else ['--browser']
    if o.jei_version:
        assert not o.pack
        extras+=['--jei-version',o.jei_version]
    info=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),instance=o.prefix,pack=o.pack,checks=[],snapshots={})
    def ok(message):
        print('PASS',message,flush=True)
        info['checks'].append(message)
    def verify(client, label, query, pattern):
        if o.baseline:
            time.sleep(.6)
            msg=client.do(query)
        else:
            try: msg=client.check(query,pattern,timeout=10)
            except AssertionError:
                client.shot('mismatch-'+label)
                raise
        info['snapshots'][label]=msg
    def observe(c, count, label):
        ids=[900001+i for i in range(count)]
        if label in ('removed','restored'): ids=[900001,900003]
        values=re.escape('['+', '.join('c'+str(i) for i in ids)+']')
        verify(c,label+'_tab','currenttab',r'tab=云胶唱片 size='+str(count+6)+' slots='+values)
        verify(c,label+'_jei','jei','JEI all='+values+' filtered='+values+' visible='+values+' displayed=true')
    def join(tag):
        n=o.prefix+tag
        fresh(n)
        return Instance(n,'client',*stage,*extras,'--connect',port=o.port)
    with Instance(o.prefix+'server','server',*stage,*(['--pack'] if o.pack else []),port=o.port) as s:
        s.ready()
        assert all(op in json.loads((path/'ops.json').read_text()) for op in ops)
        def init(c):
            if o.pack:
                c.ready()
                for _ in range(3):
                    if 'net.lopymine.mossylib.announcement.AnnouncementScreen' not in c.do('screen'): break
                    c.do('wait 7','click 320 292','wait 0.5')
            c.ready(True)
            c.wait('JEI observer ready',timeout=45)
            info['jei']=re.search(r'- jei ([^\s]+)',c.read())[1]
            info['modernfix']=re.search(r'- modernfix ([^\s]+)',c.read())[1]
            if o.jei_version: assert info['jei']==o.jei_version
            c.do('focus','wait 0.35','clear','mouse 20 20')
            s.console('gamemode creative VinylTest')
            c.do('wait 0.7','creativetab','wait 0.5','jei filter @cloudvinyl','wait 0.5')
            # The pack queues first-run notifications in the top-right JEI area.
            # Let Minecraft display them normally before capturing that area.
            if o.pack and c.name == o.prefix+'client':
                time.sleep(38)
        def change(c, action):
            rev=json.loads(c.do('config').split('config=',1)[1].splitlines()[0])['revision']
            c.do('request '+action)
            c.check('config','"revision":'+str(rev+1)+',')
            time.sleep(.36)
        with join('client') as c:
            init(c)
            observe(c,0,'before')
            c.shot('empty')
            if o.baseline:
                c.do('clear','command cloudvinyl')
            else:
                c.check('launcher','launcher visible=true active=true')
                c.do('launchadmin')
            c.check('screen','ShopScreen')
            c.check('songs','selection=900001')
            if o.baseline:
                c.do('click 500 270')
            else:
                c.do('tap collection')
            c.check('screen','tracks=1')
            c.do('close')
            if o.baseline: c.do('creativetab')
            else: c.check('screen','CreativeModeInventoryScreen')
            c.do('mouse 16 20','wait 0.6')
            observe(c,1,'first')
            c.shot('first')
            for song in [900002,900003]: change(c,'collect '+str(song))
            observe(c,3,'open')
            c.shot('three')
            c.do('vsearch 松林夜航','jei filter 松林夜航','wait 0.5')
            verify(c,'title','currenttab',r'slots=\[c900001\]')
            c.shot('title')
            c.do('clear','creativetab','wait 0.5')
            verify(c,'title_jei','jei',r'filtered=\[c900001\] visible=\[c900001\]')
            c.shot('jei-title')
            if o.baseline: info['result']='observed';return info
            ok('first addition, updates while open, exact title in both visible searches')
            c.do('vsearch 典藏版','jei filter @cloudvinyl')
            verify(c,'edition','currenttab',r'slots=\[c900001, c900002, c900003\]')
            change(c,'remove 900002')
            verify(c,'search_remove','currenttab',r'slots=\[c900001, c900003\]')
            c.do('clear','creativetab','wait 0.35')
            observe(c,2,'removed')
            change(c,'collect 900002')
            observe(c,3,'readded')
            # Keep the overlay open with an unchanged filter and no screen resize.
            # On older JEI builds an obsolete grid could survive a cache update.
            for round_id in range(3):
                change(c,'remove 900003')
                observe(c,2,'pair'+str(round_id))
                change(c,'collect 900003')
                observe(c,3,'trio'+str(round_id))
            ok('remove while searching, re-add without duplicate or stale items')
            for code,action,part in [('-2','binderRecipe','ender_pearl'),('-3','channelRecipe','ender_eye'),
                                     ('-4','spotlightRecipe','spyglass'),('-5','unsealerRecipe','echo_shard')]:
                c.check('jei recipe '+code,'count=0')
                change(c,'toggleRecipe '+code)
                verify(c,action+'_default','jei recipe '+code,'count=1 shape=3x3 .*minecraft:'+part)
                c.shot('jei-'+action)
                c.do('clear','creativetab')
                change(c,action+' '+code+' ,,,diamond_block,,'+part+',,,')
                verify(c,action+'_changed','jei recipe '+code,r'count=1 shape=3x1 grid=\[minecraft:diamond_block, -, minecraft:'+part+r'\]')
                c.do('clear','creativetab')
                change(c,'toggleRecipe '+code)
                for id in ('0','-1','-2','-3','-4','-5'):c.check('jei recipe '+id,'count=0')
            ok('Separate binder, tuner, spotlight and unsealer recipes added, edited and hidden live')
            change(c,'crafting 0')
            c.check('jei recipe 0','count=1')
            c.shot('blank-recipe')
            c.do('clear','creativetab')
            c.check('jei recipe -1','count=1')
            c.do('clear','creativetab')
            change(c,'blankRecipe 0 ,,,diamond_block,,amethyst_block,,,')
            verify(c,'custom_blank','jei recipe 0',
                   r'count=1 shape=3x1 grid=\[minecraft:diamond_block, -, minecraft:amethyst_block\]')
            c.shot('jei-custom-blank')
            c.do('clear','creativetab')
            change(c,'engraverRecipe 0 ,,,jukebox,emerald,,,redstone,')
            verify(c,'custom_machine','jei recipe -1',
                   r'count=1 shape=2x2 grid=\[minecraft:jukebox, minecraft:emerald, -, minecraft:redstone\]')
            c.shot('jei-custom-engraver')
            c.do('clear','creativetab')
            change(c,'crafting 0')
            c.check('jei recipe 0','count=0')
            c.check('jei recipe -1','count=0')
            change(c,'crafting 0')
            verify(c,'unhide_blank','jei recipe 0',r'count=1 shape=3x1')
            c.do('clear','creativetab')
            verify(c,'unhide_machine','jei recipe -1',r'count=1 shape=2x2')
            c.do('clear','creativetab')
            # Restore both patterns using canonical material IDs. JEI should reuse the previous views.
            change(c,'blankRecipe 0 resin_clump,obsidian,resin_clump,obsidian,amethyst_shard,obsidian,resin_clump,obsidian,resin_clump')
            change(c,'engraverRecipe 0 iron_block,diamond,iron_block,copper_block,jukebox,copper_block,redstone,comparator,redstone')
            verify(c,'reset_blank','jei recipe 0',r'count=1 shape=3x3 grid=\[minecraft:resin_clump, .*minecraft:amethyst_shard,')
            c.do('clear','creativetab')
            verify(c,'reset_machine','jei recipe -1',r'count=1 shape=3x3 grid=\[minecraft:iron_block, .*minecraft:jukebox,')
            c.do('clear','creativetab')
            ok('both custom base grids, empty slots, hide, unhide, and reset with no stale default recipes')
            c.check('jei recipe 900001','count=0')
            change(c,'recipe 900001 diamond_block,,diamond_block,,cloudvinyl:blank_record,,diamond_block,,diamond_block')
            c.check('jei recipe 900001','count=1')
            c.shot('jei-recipe')
            c.do('clear','creativetab')
            c.check('jei recipe 900002','count=0')
            change(c,'recipe 900001 ,,,,amethyst_shard,,,,')
            c.check('jei recipe 900001','count=1')
            c.do('clear','creativetab')
            change(c,'recipe 900001')
            c.check('jei recipe 900001','count=0')
            change(c,'crafting 0')
            c.check('jei recipe 0','count=0')
            c.check('jei recipe -1','count=0')
            ok('JEI recipes respect tools, independent collector ingredients, replacement and disable')
            change(c,'remove 900002')
            s.console('cloudvinyl reload')
            c.do('clear','creativetab','wait 0.6')
            observe(c,2,'restored')
            c.do('hoverdisc true')
            c.shot('creative-jei')
            if o.pack: c.do('clear','leave','wait 2','retirebaritone')
        with join('rejoin') as peer:
            init(peer)
            observe(peer,2,'restored')
            change(peer,'remove 900001')
            change(peer,'remove 900003')
            observe(peer,0,'end')
            if o.pack: peer.do('clear','leave','wait 2','retirebaritone')
            ok('reload, populated catalogue on join and removing the last entry')
    info['result']='pass'
    return info

if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--prefix',required=True)
    parser.add_argument('--port',type=int,default=25872)
    parser.add_argument('--eula-file',required=True)
    parser.add_argument('--owner')
    parser.add_argument('--baseline',action='store_true')
    parser.add_argument('--pack',action='store_true')
    parser.add_argument('--jei-version',choices=['30.35.0.223'])
    options=parser.parse_args()
    data=run(options)
    (WORK/(options.prefix+'.json')).write_text(json.dumps(data,ensure_ascii=False,indent=2)+'\n')
    print('RESULT',data['result'])
