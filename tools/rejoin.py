"""Reopen a copy of a completed multiplayer.py fixture, correct its rejected FTB reward."""
import argparse, json, re, shutil
from qa import SERVER_JAR, WORK, JAR, Instance, digest, fresh

def run(args):
    assert re.fullmatch('[a-zA-Z0-9_-]+',args.source)
    origin=WORK/(args.source+'ds')
    record=json.loads(origin.with_suffix('.json').read_text())
    expected='e62d721a0af9a7b44fd23e0a45d04c1546534687e04a371bb53dbe70912cca70' if args.upgrade_from_100 else digest(JAR)
    assert record['result']=='pass' and record['sha256']==expected
    if args.upgrade_from_100:
        log=origin.with_suffix('.log').read_text(errors='replace')
        assert 'cloudvinyl 1.0.0+mc26.2' in log and 'All dimensions are saved' in log
    assert 'eula=true' in (origin/'eula.txt').read_text().splitlines()
    name=args.prefix+'restore'
    folder=fresh(name)
    for sub in ('config','world'):
        shutil.copytree(origin/sub,folder/sub)
    for item in ('ops.json','eula.txt'):
        shutil.copy2(origin/item,folder/item)
    catalog=json.loads((folder/'config/cloudvinyl/server.json').read_text())
    for group in ('recipes','collection','natural'):
        assert '900001' not in catalog[group]
    chapter=folder/'config/ftbquests/quests/chapters/cloudvinyl_test.json5'
    data=chapter.read_text()
    # Only change the item in the failed node. Keep its original reward ID.
    start=data.rindex('        {\n',0,data.index('id: "00000000EA002102"'))
    second=data.rindex('        {\n',0,data.index('id: "00000000EA002103"'))
    end=data.index('\n        },\n      ],',second)+12
    reward=data[second:end]
    assert reward.endswith(',\n') and 'collector: true' in reward and 'collector: false' in data[start:second]
    chapter.write_text(data[:start]+reward.replace('EA002103','EA002102')+data[second:])
    confirmations=[]
    def passed(label):
        confirmations.append(label)
        print('PASS',label,flush=True)
    common=['--fixture','--stage','duo','--ftb']
    with Instance(name,'server',*common,port=args.port) as s:
        s.ready()
        assert json.loads((origin/'ops.json').read_text())==json.loads((folder/'ops.json').read_text())
        def join(user):
            record=args.prefix+user
            fresh(record)
            return Instance(record,'client',*common,'--connect','--user',user,port=args.port)
        with join('VinylTest') as lead:
            lead.ready(True)
            lead.check('screen','op=true tracks=2')
            live=json.loads(lead.do('config').split('config=',1)[1].splitlines()[0])
            if args.upgrade_from_100:
                defaults=json.loads((WORK.parent/'docs/examples/server.defaults.json').read_text())
                # Include defaults added by every version since the original world was saved.
                assert {'blankRecipe', 'engraverRecipe', 'binderRecipe', 'channelRecipe', 'allowBlankTuner',
                        'spotlightRecipe', 'unsealerRecipe', 'custom'} <= defaults.keys() - catalog.keys()
                for field in sorted(defaults.keys() - catalog.keys() - {'blankCrafting','engraverCrafting'}):
                    assert field not in catalog and live[field]==defaults[field]
                    catalog[field]=defaults[field]
                for field in ('blankCrafting','engraverCrafting'):
                    assert field not in catalog and live[field]==catalog['crafting']
                    catalog[field]=catalog['crafting']
                passed('older files get both original recipes in memory without rewriting server.json')
            else:
                assert all(live[k]==v==catalog[k] for k,v in record['basicRecipes'].items())
                passed('custom blank and engraver grids restored intact after dedicated server restart')
            assert {k:v for k,v in live.items() if k!='revision'}=={k:v for k,v in catalog.items() if k!='revision'}
            if args.upgrade_from_100:
                passed('1.0.0 catalogue, two collector entries, natural list, policies, trade prices and probabilities unchanged')
            s.do('verify-inventory VinylTest true 2')
            lead.do('wait 12')  # Wait for vanilla and FTB join toasts before taking screenshots.
            lead.do('focus','clear','wait 0.5','inventory','wait 0.45','hoverdisc true')
            lead.shot('collector')
            lead.do('close','clear')
            passed('both collector stacks still identical after delisting and server restart')
            s.do('ftb-retry','verify-inventory VinylTest true 3')
            passed('FTB previously rejected reward corrected with same ID, available and claimed once')
            passed('previously granted FTB reward still claimed, all components persisted')
            lead.do('creative','ftb','wait 0.3','mouse 489 383')
            lead.shot('ftb-hover')
            lead.do('mouse 485 330')
            lead.shot('ftb-category')
            lead.do('clear')
            s.console('gamemode creative VinylTest')
            lead.do('wait 11','creativetab','wait 0.4','hoverdisc true')
            lead.shot('creative-hover')
        with join('GuestTest') as peer:
            peer.ready(True)
            peer.check('screen','op=false tracks=2')
            s.do('verify-inventory GuestTest false 1')
            passed('ordinary record still identical after delisting and server restart')
            peer.do('wait 12')
            peer.do('focus','clear','wait 0.6','inventory','wait 0.45','hoverdisc false')
            peer.shot('ordinary')
            peer.do('hoverdisc true')
            peer.shot('guest-collector')
    result={'sha256':digest(JAR),'serverSha256':digest(SERVER_JAR),'source':origin.name,'instance':name,'checks':confirmations,'result':'pass'}
    if args.upgrade_from_100:
        result['originalSha256']=expected
        assert digest(origin/'config/cloudvinyl/server.json')==digest(folder/'config/cloudvinyl/server.json')
    (WORK/(name+'.json')).write_text(json.dumps(result,indent=2)+'\n')
    print(result)

if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('--source',required=True,help='completed multiplayer test prefix')
    p.add_argument('--upgrade-from-100',action='store_true',help='use an isolated fixture created by the previous release')
    p.add_argument('--prefix',required=True)
    p.add_argument('--port',type=int,default=25864)
    run(p.parse_args())
