"""Exercise public metadata over the network in a private dedicated world.
Does not start playback, request any audio, place jukeboxes or run a music fixture.
"""
import json,os,re,shutil
from multiplayer import options,profile
from qa import SERVER_JAR, WORK,Instance,digest,JAR,fresh

def run(opt):
    a=opt.prefix+'netds'
    b=opt.prefix+'netclient'
    d=fresh(a)
    fresh(b)
    if opt.eula_file:
        assert 'eula=true' in open(opt.eula_file).read().splitlines()
        shutil.copyfile(opt.eula_file,d/'eula.txt')
    else:assert os.getenv('CV_ACCEPT_EULA')=='true'
    ops=[profile('VinylTest',2)]
    if opt.owner:ops.append(profile(opt.owner,4))
    (d/'ops.json').write_text(json.dumps(ops,indent=2)+'\n')
    extra=['--loader','0.19.3','--api','0.154.0','--fixture','--stage','metadata']
    with Instance(a,'server',*extra,port=opt.port) as s:
        s.ready()
        assert all(op in json.loads((d/'ops.json').read_text()) for op in ops)
        with Instance(b,'client',*extra,'--connect',port=opt.port) as c:
            c.ready(True)
            s.console('tp VinylTest 1.5 -60 0.5 0 26')
            s.do('setup')
            c.do('focus','wait 0.5','clear','command cloudvinyl','mouse 10 10')
            c.check('screen','ShopScreen.*op=true')
            c.check('songs','songs=[1-9]',timeout=22)
            for i in range(7):
                c.do(f'tap row.{i}')
                msg=c.do('songs')
                match=re.search('selection=(\\d+) access=FULL',msg)
                if match:break
            assert match,'No eligible entries in hot list'
            song=match[1]
            c.do('tap give')
            c.check('notice','已领取典藏唱片',timeout=22)
            s.check('status','op=true blank=5 gold=1 ordinary=0')
            c.do('wait 0.35','tap collection')
            c.check('screen','tracks=1',timeout=22)
            c.do('wait 0.4','tap natural')
            c.check('config',f'"natural":{{"{song}"',timeout=22)
            s.console('cloudvinyl reload')
            s.wait('云胶配置已更新')
            cfg=json.loads((d/'config/cloudvinyl/server.json').read_text())
            meta=cfg['natural'][song]
            assert cfg['collection'][song]==meta and set(meta)=={'id','title','artist','durationMs'}
            c.do('close','clear','sneakuse','mouse 10 10')
            c.check('screen','ShopScreen')
            c.do('field 0 '+song,'tap search')
            c.check('songs','selection='+song+' access=FULL',timeout=22)
            c.do('tap bind')
            c.check('notice','已绑定',timeout=22)
            s.check('status','op=true blank=5 gold=1 ordinary=0')
            c.shot('live-press',1.4)
            c.do('close','selectBlank','use')
            s.check('machine','phase=WORKING bound='+song,timeout=22)
            s.check('machine','phase=READY bound='+song,timeout=20)
            c.do('use')
            s.check('machine','drops blank=0 standard=1 collector=0 song='+song)
            s.console('tp VinylTest 1.5 -59 2.5')
            s.check('status','op=true blank=4 gold=1 ordinary=1')
            c.check('screen','active=0 mixed=0 elapsed=0 playing=false')
            c.do('close','command cloudvinyl')
            c.check('screen','ShopScreen')
            c.do('tab COLLECTION','mouse 10 10')
            c.check('songs','selection='+song+' access=FULL',timeout=22)
            c.shot('live-collection',1.4)
            c.check('session','connected=true covers=[1-9]',timeout=12)
            c.do('close','leave')
            s.wait('VinylTest left the game',timeout=10)
            c.check('session','connected=false covers=0 pending=0 operator=false records=0 audio=0 preview=false',timeout=10)
            c.do('wait 0.45')
            c.check('session','connected=false covers=0 pending=0 operator=false records=0 audio=0 preview=false')
    result={'sha256':digest(JAR),'serverSha256':digest(SERVER_JAR),'instance':a,'loader':'0.19.3','api':'0.154.0','trackId':song,
            'metadataFields':sorted(meta),'ordinary':1,'collector':1,'blanksBefore':5,'blanksAfter':4,
            'checks':['public metadata lookup','OP grant','both lists persisted','reload','engraving','no playback',
                      'released cover textures on client disconnect and cleared session state'],'result':'pass'}
    (WORK/(a+'.json')).write_text(json.dumps(result,indent=2)+'\n')
    print(result)

if __name__=='__main__': run(options())
