"""Two OPs edit the same catalogue via real mouse/keyboard input on a private server."""
import json, re, shutil
from multiplayer import options, profile
from qa import SERVER_JAR, WORK, JAR, Instance, digest, fresh
from settings_layout import bounds, wheel

def run(opt):
    name=opt.prefix+'admin'
    path=fresh(name)
    shutil.copyfile(opt.eula_file,path/'eula.txt')
    assert 'eula=true' in (path/'eula.txt').read_text().splitlines()
    ops=[profile('VinylTest',2),profile('GuestTest',2)]
    if opt.owner:ops.append(profile(opt.owner,4))
    (path/'ops.json').write_text(json.dumps(ops))
    report=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),instance=name,checks=[])
    def ok(text):
        print('PASS',text,flush=True)
        report['checks'].append(text)
    stage=['--fixture','--stage','smoke']
    def client(user):
        n=opt.prefix+'admin'+user
        fresh(n)
        return Instance(n,'client',*stage,'--height','960','--connect','--user',user,port=opt.port)
    with Instance(name,'server',*stage,port=opt.port) as server:
        server.ready()
        assert all(op in json.loads((path/'ops.json').read_text()) for op in ops)
        with client('VinylTest') as a,client('GuestTest') as b:
            for c in (a,b):
                c.ready(True)
                c.do('focus','wait 0.3','clear','command cloudvinyl','mouse 8 8')
                c.check('screen','ShopScreen.*op=true')
                c.check('songs','selection=900001')
            a.do('scale 4')
            a.check('screen','size=320x240')
            def state(c):
                return json.loads(c.do('config').split('config=',1)[1].splitlines()[0])
            def commit(c,action,previous=None):
                if previous is None:previous=state(c)['revision']
                c.do(action)
                for dest in (a,b):
                    dest.check('config','"revision":'+str(previous+1)+',')
                c.do('wait 0.26')
                return state(c)
            def grid(c,expected):
                c.check('grid','grid='+re.escape(','.join(expected))+r'(?:$|\n)')
            for i in range(3):
                a.do('tap row.'+str(i))
                assert len(commit(a,'tap collection')['collection'])==i+1
            a.do('tap tab.COLLECTION','press 70 2','type 琥珀','wait 0.45')
            a.check('songs','songs=1 .*selection=900002')
            a.do('tap clear','wait 0.4')
            a.check('songs','songs=3 .*selection=900002')
            a.do('field 0 900001','press 257')
            a.check('songs','songs=1 .*selection=900001')
            a.shot('filtered')
            ok('compact live title and ID filter, retains selection on clear')
            a.do('tap recipe')
            b.do('tap recipe')
            a.check('screen','RecipeScreen')
            b.check('screen','RecipeScreen')
            for c,w,h in [(a,320,240),(b,640,480)]:
                rects=bounds(c,w,h)
                assert {'eraser','item.0','more','find'}<=rects.keys() and 'prior' not in rects
                assert sum(key.startswith('item.') for key in rects)>=(54 if w==320 else 153)
                wheel(c,rects['item.0'],-.25)
                assert 'prior' not in bounds(c,w,h)
                wheel(c,rects['item.0'],-.75)
                assert 'prior' in bounds(c,w,h)
                wheel(c,rects['item.0'],1)
                assert 'prior' not in bounds(c,w,h)
            a.do('press 267')
            assert 'prior' in bounds(a,320,240)
            a.do('press 266')
            assert 'prior' not in bounds(a,320,240)
            a.do('field 0 missing:does_not_exist','tap clearSearch')
            a.check('fieldvalue 0','field= focused=true')
            a.do('type diamond','press 264','press 265','press 257','press 257')
            grid(a,['']*4+['minecraft:diamond']+['']*4)
            a.do('tap undo','press 70 2','type 钻石块','press 257','paint 0 2 8 6 0')
            diamond='minecraft:diamond_block'
            ring=[diamond]*9
            ring[4]=''
            grid(a,ring)
            a.do('tap sample.1','paint 4')
            grid(a,ring[:4]+['minecraft:diamond']+ring[5:])
            a.do('tap undo','tap sample.1')
            grid(a,ring)
            a.do('erase 0 2')
            grid(a,['','','']+ring[3:])
            a.do('press 90 2')
            grid(a,ring)
            # Touch-friendly left-button eraser. Each drag remains a single undo transaction.
            a.do('tap eraser','paint 0 2')
            grid(a,['','','']+ring[3:])
            for redo in ('tap redo','press 89 2','press 90 3'):
                a.do('tap undo')
                grid(a,ring)
                a.do(redo)
                grid(a,['','','']+ring[3:])
            a.do('press 90 2','pickgrid 1','tap empty')
            assert 'redo' not in bounds(a,320,240)
            grid(a,['']*9)
            a.do('tap undo','field 0 cloudvinyl:blank_record','tap item.0','paint 4')
            filled=ring.copy()
            filled[4]='cloudvinyl:blank_record'
            grid(a,filled)
            a.do('scale 3','mouse 4 4')
            assert {'save','empty','undo','item.0'}<=bounds(a,427,320).keys()
            a.check('fieldvalue 0','field=cloudvinyl:blank_record ')
            grid(a,filled)
            a.shot('recipe-three')
            a.do('scale 4','tap close')
            a.check('notice','配方尚未保存')
            a.shot('recipe-compact')
            ok('Three scales, keyboard material search and paging, interpolated paint, right and touch erase, undo/redo, clear and unsaved prompt')
            cfg=commit(a,'press 83 2')
            assert cfg['recipes']['900001']==filled
            b.do('press 83 2')
            b.check('notice','配方已被其他管理员更新')
            b.shot('recipe-conflict')
            b.do('tap load')
            grid(b,filled)
            b.do('erase 0')
            assert commit(b,'tap save')['recipes']['900001'][0]==''
            a.do('tap load')
            grid(a,['']+filled[1:])
            a.do('tap disable')
            a.check('notice','再次确认')
            a.do('twice disable')
            assert '900001' in state(b)['recipes']
            assert '900001' not in commit(a,'tap disable')['recipes']
            a.do('tap undo')
            grid(a,['']+filled[1:])
            assert '900001' in commit(a,'tap save')['recipes']
            ok('two competing recipe editors, reload on both sides, disable confirmation and recover with undo')
            for c in (a,b):
                c.do('tap close','tap lists')
                c.check('screen','PolicyScreen')
                c.check('fieldvalue 7','field=900001')
            assert commit(a,'tap deny')['deny']==[900001]
            cfg=commit(a,'tap allow')
            assert cfg['allow']==[900001] and not cfg['deny']
            assert commit(a,'tap allowOnly')['allowListOnly']
            a.shot('policy-compact')
            assert not commit(a,'tap delete.900001')['allow']
            ok('song prefill, deny and allow move instead of duplication, allow-only switch and individual deletion')
            # A basic recipe is a separate transaction. Uncommitted policy fields must survive it.
            defaults=state(a)
            assert not defaults['crafting']
            blank=defaults['blankRecipe']
            machine=defaults['engraverRecipe']
            assert blank[4]=='minecraft:amethyst_shard' and machine[4]=='minecraft:jukebox'
            a.do('field 6 4','tap blankRecipe')
            b.do('tap blankRecipe')
            for c in (a,b):
                c.check('screen','RecipeScreen')
                grid(c,blank)
            a.do('pickgrid 1','paint 4')
            grid(a,blank[:4]+[blank[1]]+blank[5:])
            a.do('tap undo','press 70 2','type minecraft:diamond','press 257','paint 4')
            grid(a,blank[:4]+['minecraft:diamond']+blank[5:])
            a.do('tap undo')
            grid(a,blank)
            ok('middle-click copies a material without changing the original, exact registry ID wins over partial matches')
            a.do('tap empty','field 0 minecraft:diamond_block','tap item.0','paint 3',
                 'field 0 minecraft:amethyst_block','tap item.0','paint 5','mouse 8 8')
            custom=['']*9
            custom[3],custom[5]=diamond,'minecraft:amethyst_block'
            grid(a,custom)
            a.shot('custom-blank')
            a.do('tap defaults')
            grid(a,blank)
            a.do('tap undo')
            grid(a,custom)
            cfg=commit(a,'press 83 2')
            a.check('notice','基础配方仍关闭')
            assert not cfg['crafting'] and cfg['blankRecipe']==custom and cfg['engraverRecipe']==machine
            b.do('press 83 2')
            b.check('notice','其他管理员更新')
            b.do('tap load')
            grid(b,custom)
            for c in (a,b): c.do('tap close')
            a.check('fieldvalue 6','field=4 ')
            assert state(b)['stock']==1
            ok('custom blank, undo defaults, save with switch off, stale editor reload and unsaved policy field retained')
            b.do('tap engraverRecipe')
            grid(b,machine)
            b.do('tap empty','field 0 minecraft:diamond_block','tap item.0','paint 0',
                 'field 0 minecraft:amethyst_block','tap item.0','paint 2','tap save')
            b.check('notice','刻录机与空白唱片的配方重复')
            assert state(a)==cfg
            b.do('tap defaults','field 0 minecraft:nether_star','tap item.0','paint 1','field 0 minecraft:',
                 'mouse 8 8')
            edited=machine.copy()
            edited[1]='minecraft:nether_star'
            grid(b,edited)
            assert commit(a,'tap crafting')['crafting']
            cfg=commit(b,'tap save')
            assert cfg['crafting'] and cfg['engraverRecipe']==edited and cfg['blankRecipe']==custom
            b.do('tap close','tap engraverRecipe','mouse 8 8')
            b.shot('custom-engraver')
            saved=json.loads((path/'config/cloudvinyl/server.json').read_text())
            assert saved==cfg
            server.console('cloudvinyl reload')
            a.check('config','"revision":'+str(cfg['revision']+1)+',')
            a.do('tap blankRecipe')
            grid(a,custom);grid(b,edited)
            assert state(a)['engraverRecipe']==edited and state(b)['blankRecipe']==custom
            report['patterns']={'blank':custom,'engraver':edited}
            ok('translated collision rejected, independent engraver edit, enable, disk persistence and command reload')
            a.do('tap defaults')
            assert state(b)['blankRecipe']==custom
            cfg=commit(a,'tap save')
            assert cfg['blankRecipe']==blank and cfg['engraverRecipe']==edited
            b.do('tap defaults')
            cfg=commit(b,'tap save')
            assert cfg['engraverRecipe']==machine and cfg['blankRecipe']==blank
            assert cfg['recipes']==defaults['recipes'] and cfg['crafting']
            for c in (a,b): c.do('tap close')
            a.do('field 6 1')
            assert not commit(a,'tap crafting')['crafting']
            ok('reset each base recipe independently without changing collectors or the crafting switch')
            switches=['blankCrafting','engraverCrafting','binderCrafting','channelCrafting']
            for i,key in enumerate(switches):
                c=a if i%2==0 else b
                action=key.replace('Crafting','Recipe')
                c.do('tap '+action)
                cfg=commit(c,'tap toggleRecipe')
                assert [bool(cfg[k]) for k in switches]==[j==i for j in range(4)]
                if i>=2:
                    grid(c,cfg[action])
                    c.do('field 0 minecraft:nether_star','tap item.0','paint 4','mouse 4 4')
                    original=cfg[action]
                    cfg=commit(c,'tap save')
                    assert cfg[action]==original[:4]+['minecraft:nether_star']+original[5:]
                    c.shot('custom-'+key[:-8])
                    c.do('tap defaults')
                    cfg=commit(c,'tap save')
                    assert cfg[action]==original
                cfg=commit(c,'tap toggleRecipe')
                assert not any(cfg[k] for k in switches)
                c.do('tap close')
            saved=json.loads((path/'config/cloudvinyl/server.json').read_text())
            assert saved==cfg
            # Concurrent radius edits can be reloaded and the local draft recovered without publishing it.
            for c in (a,b):
                c.do('tap equipment')
                c.check('screen','EquipmentScreen')
            radius=cfg['spotlightRange']
            a.do('field 0 29')
            b.do('field 0 30')
            assert commit(a,'press 83 2')['spotlightRange']==29
            b.check('buttons',r'\bload\b')
            b.do('press 83 2')
            b.check('notice','其他管理员已修改半径')
            b.check('fieldvalue 0','field=30 ')
            assert state(a)['spotlightRange']==29
            b.do('tap load')
            b.check('fieldvalue 0','field=29 ')
            b.do('tap undoRange')
            b.check('fieldvalue 0','field=30 ')
            b.do('press 90 2')
            b.check('fieldvalue 0','field=29 ')
            assert state(a)['spotlightRange']==29
            b.do('field 0 '+str(radius))
            cfg=commit(b,'tap spotlightRange')
            assert cfg['spotlightRange']==radius
            a.check('fieldvalue 0',f'field={radius} ')
            for c in (a,b):
                c.do('tap return')
                c.check('screen','PolicyScreen')
            ok('Four independent recipe toggles, edited and restored station patterns, concurrent radius drafts and server reload')
            a.do('field 0 0.00001' ,'field 5 0','tap save')
            a.check('notice','交易价格需为 1 至 64')
            a.do('field 5 35')
            b.do('field 0 3.125')
            cfg=commit(a,'press 83 2')
            assert cfg['chances'][0]==.00001 and cfg['emeralds']==35
            b.do('press 83 2')
            b.check('notice','参数已被其他管理员更新')
            b.shot('policy-conflict')
            b.do('tap load')
            b.check('fieldvalue 0',r'field=0\.00001 ')
            b.do('tap undo')
            b.check('fieldvalue 0',r'field=3\.125 ')
            b.check('fieldvalue 5','field=35 ')
            b.do('tap undo')
            b.check('fieldvalue 0',r'field=0\.00001 ')
            b.check('fieldvalue 5','field=35 ')
            b.do('field 6 2')
            cfg=commit(b,'tap save')
            assert cfg['chances'][0]==.00001 and cfg['stock']==2
            a.do('tap load','field 6 4','tap return')
            a.check('notice','有未保存的参数')
            a.do('tap return')
            assert state(b)['stock']==2
            ok('price validation, simultaneous edits, reload, small decimal probability roundtrip and discard protection')
            a.check('songs','selection=900001')
            a.do('tap collection')
            a.check('notice','移出后将删除此歌配方')
            # Read the peer once so screenshot I/O does not spend the four-second confirmation window.
            pending=state(b)
            assert '900001' in pending['recipes'] and pending['revision']==cfg['revision']
            a.shot('remove-confirm',delay=0)
            cfg=commit(a,'tap collection',pending['revision'])
            assert '900001' not in cfg['collection'] and '900001' not in cfg['recipes']
            ok('removing a collector with a saved recipe requires a second action')
    report['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
    print('PASS',len(report['checks']),name)

if __name__=='__main__':run(options())
