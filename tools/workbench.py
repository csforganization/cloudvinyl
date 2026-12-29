"""Hold a real survival crafting table open as a second player changes server recipes."""
import json, shutil, re, time
from qa import SERVER_JAR, JAR, WORK, Instance, digest, fresh
from multiplayer import options, profile

def run(opt):
    name=opt.prefix+'table'
    folder=fresh(name)
    shutil.copyfile(opt.eula_file,folder/'eula.txt')
    assert 'eula=true' in (folder/'eula.txt').read_text().splitlines()
    ops=[profile('VinylTest',2)]
    if opt.owner: ops.append(profile(opt.owner,4))
    (folder/'ops.json').write_text(json.dumps(ops))
    info=dict(instance=name,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),checks=[],updates=[])
    def ok(what):
        info['checks'].append(what)
        print('PASS',what,flush=True)
    def join(tag,user):
        fresh(name+tag)
        return Instance(name+tag,'client',*stage,'--connect','--user',user,'--height','960',port=opt.port)
    stage=['--fixture','--stage','smoke']
    with Instance(name,'server',*stage,port=opt.port) as server:
        server.ready()
        assert all(op in json.loads((folder/'ops.json').read_text()) for op in ops)
        with join('op','VinylTest') as op, join('guest','GuestTest') as guest:
            for c in (op,guest):
                c.ready(True)
                c.do('focus','wait 0.3','clear','mouse 8 8')
            op.check('screen','op=true')
            guest.check('screen','op=false')
            def inventory():
                start=len(server.read())
                server.console('data get entity GuestTest Inventory')
                end=time.monotonic()+4
                while time.monotonic()<end:
                    for line in server.read()[start:].splitlines():
                        if 'entity data' in line or '实体数据' in line:
                            return sorted(re.findall(r'id: "([a-z0-9_]+:[a-z0-9_./-]+)"',line))
                    time.sleep(.1)
                raise AssertionError(server.read()[start:][-600:])
            def unchanged():
                guest.check('screen','CraftingScreen.*op=false')
            def change(action):
                cfg=folder/'config/cloudvinyl/server.json'
                prev=json.loads(cfg.read_text())['revision']
                op.do('request '+action)
                for c in (op,guest):
                    c.check('config','"revision":'+str(prev+1)+',')
                unchanged()
                time.sleep(.38)
                info['updates'].append([prev+1,action.split()[0]])
            def move(*pairs):
                for a,b in pairs:
                    guest.do('pickslot '+str(a),'pickslot '+str(b))
                time.sleep(.5)
            server.console('time set day')
            server.console('weather clear')
            server.console('tp GuestTest 1.5 -60 1.5 0 24')
            server.console('setblock 1 -60 2 minecraft:crafting_table')
            server.console('clear GuestTest')
            initial=['diamond_block','amethyst_block','jukebox','emerald','redstone']
            for i,item in enumerate(initial):
                server.console('item replace entity GuestTest hotbar.'+str(i)+' with minecraft:'+item)
            assert inventory()==sorted('minecraft:'+x for x in initial)
            guest.do('wait 0.6','use')
            unchanged()
            # 26.2 CraftingMenu: result 0, input 1..9, hotbar 37..45.
            move((37,4),(38,6))
            blank='blankRecipe 0 ,,,diamond_block,,amethyst_block,,,'
            change(blank)
            guest.shot('workbench-off')
            move((0,45))
            server.check('status',r'inv GuestTest op=false blank=0 ')
            assert inventory()==sorted('minecraft:'+x for x in initial[2:])
            ok('the disabled custom blank has no claimable result; survival inputs stay in the grid')
            change('crafting 0')
            guest.shot('workbench-blank')
            change('blankRecipe 0 ,,,diamond_block,,gold_block,,,')
            guest.shot('workbench-retired')
            move((0,45))
            server.check('status',r'inv GuestTest op=false blank=0 ')
            change(blank)
            move((0,45))
            server.check('status',r'inv GuestTest op=false blank=1 ')
            assert inventory()==sorted(['cloudvinyl:blank_record',*['minecraft:'+x for x in initial[2:]]])
            unchanged()
            ok('live toggle and two edits retire the prior output, then give exactly one blank without moving the ingredients')
            move((39,4),(40,5),(41,8))
            change('engraverRecipe 0 ,,,jukebox,emerald,,,redstone,')
            guest.shot('workbench-engraver')
            move((0,44))
            unchanged()
            results=['cloudvinyl:blank_record','cloudvinyl:engraver']
            assert inventory()==results
            for code,action,part,station in [('-2','binderRecipe','ender_pearl','binder'),('-3','channelRecipe','ender_eye','channel_station'),
                    ('-4','spotlightRecipe','spyglass','spotlight'),('-5','unsealerRecipe','echo_shard','unsealer')]:
                server.console('item replace entity GuestTest hotbar.0 with minecraft:gold_ingot')
                server.console('item replace entity GuestTest hotbar.1 with minecraft:'+part)
                move((37,4),(38,6))
                change(action+' '+code+' ,,,gold_ingot,,'+part+',,,')
                move((0,45+int(code)))
                assert inventory()==results
                change('toggleRecipe '+code)
                guest.shot('workbench-'+station)
                move((0,45+int(code)))
                results=sorted(results+['cloudvinyl:'+station])
                assert inventory()==results
                unchanged()
                change('toggleRecipe '+code)
            ok('All four additional devices consume their own materials once behind independent recipe switches')
            guest.do('close','wait 0.6')
            assert inventory()==results
            info['finalInventory']=results
            ok('the same table immediately crafts the custom engraver and returns no spent materials on close')
            assert not any('CV_TEST HTTP' in x.read() for x in (op,guest,server))
            ok('two roles, one continuous table session, no catalogue, authorization or media traffic')
    info['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(info,ensure_ascii=False,indent=2)+'\n')
    print('PASS',name)

if __name__=='__main__':run(options())
