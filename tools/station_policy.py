"""Live OP settings, guest feedback, legacy config, and safe withdrawal after a policy change."""
import json
import re
import shutil

from multiplayer import options, profile
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from settings_layout import bounds, wheel


def run(o):
    name=o.prefix+'permissions'
    folder=fresh(name)
    shutil.copyfile(o.eula_file,folder/'eula.txt')
    assert 'eula=true' in (folder/'eula.txt').read_text().splitlines()
    ops=[profile('VinylTest',2)]
    if o.owner:ops.append(profile(o.owner,4))
    (folder/'ops.json').write_text(json.dumps(ops)+'\n')
    cfg=folder/'config/cloudvinyl/server.json'
    cfg.parent.mkdir(parents=True)
    # Simulate a 1.0.2 server allowing all recipes but no player engraving.
    old={'crafting':True,'binderCrafting':True,'channelCrafting':True,'engraving':False,
         'deny':[900009,*range(910000,910013),9223372036854775807]}
    cfg.write_text(json.dumps(old)+'\n')
    binder,tuner='allowStandardBinder','allowStandardTuner'
    result=dict(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),instance=name,states=[],messages={},checks=[])
    stage=['--fixture','--stage','duo']
    def client(suffix,user):
        fresh(name+suffix)
        return Instance(name+suffix,'client',*stage,'--user',user,'--jade','--menu','20.0.5',
                        '--height','960','--connect',port=o.port)
    def ok(msg):
        print('PASS',msg,flush=True)
        result['checks'].append(msg)
    def state(c,rev=None):
        msg=c.do('config') if rev is None else c.check('config',f'"revision":{rev},')
        return json.loads(msg.split('config=',1)[1].splitlines()[0])
    def verify(b,t,rev,source):
        for client in (op,guest):
            doc=state(client,rev)
            assert doc[binder] is b and doc[tuner] is t and doc['binderCrafting'] and doc['channelCrafting']
            assert not doc['engraving'] and doc['deny']==(old['deny'] if client is op else [])
        result['states'].append(dict(binder=b,tuner=t,revision=rev,source=source))
    def click(key,b,t):
        rev=state(op)['revision']
        op.check('buttons',key)
        op.do('tap '+key)
        op.check('notice','配置已保存')
        verify(b,t,rev+1,key)
        saved=json.loads(cfg.read_text())
        assert saved[binder]==b and saved[tuner]==t and saved['revision']==rev+1
        assert old.items()<=saved.items()
    def tray(x,phase,count):
        return server.check(f'tray {x}',f'tray {x} {phase} count={count} ',timeout=36)
    def slot(i):
        guest.do(f'slot {i}','wait .23')
    def inventory(n):
        return server.check('stamps GuestTest',rf'discs={n}\b')
    def refused(key,text):
        result['messages'][key]=guest.check('notice',text)
    with Instance(name,'server',*stage,port=o.port).ready() as server,client('op','VinylTest') as op,client('guest','GuestTest') as guest:
        for c in (op,guest):
            c.ready(True)
            c.do('focus','clear','mouse 5 5')
        for cmd in ('time set noon','weather clear','gamerule advance_time false','gamerule send_command_feedback false',
                    'tp VinylTest -2.5 -60 .5 -50 20','tp GuestTest 1.5 -60 .1 0 25'):
            server.console(cmd)
        server.do('display silent')
        server.console('setblock 0 -60 2 cloudvinyl:binder[facing=north]')
        server.console('setblock 1 -60 2 cloudvinyl:channel_station[facing=north]')
        server.do('stock GuestTest 0 1 s','stock GuestTest 1 1 s','stock GuestTest 2 1 c')
        rev=state(op)['revision']
        verify(False,False,rev,'legacy')
        for k in (binder,tuner):
            guest.do('request '+k+' 0','wait .3')
            refused(k,'需要 OP 等级 2')
        assert json.loads(cfg.read_text())==old and state(op)['revision']==rev
        slot(0)
        guest.do('sneakuse 0')
        refused('bind','铭刻台仅允许典藏版唱片')
        guest.do('sneakuse 1')
        refused('tune','调谐台仅允许典藏版唱片')
        tray(0,'EMPTY',0)
        tray(1,'EMPTY',0)
        original=inventory(3)
        ok('Old keys untouched, both defaults off, guest edits rejected, no items consumed')
        op.do('command cloudvinyl')
        op.check('screen','ShopScreen.*op=true')
        op.check('buttons','lists')
        op.do('tap lists','mouse 5 5')
        op.check('screen','PolicyScreen')
        op.check('buttons',binder+'.*'+tuner)
        desktop=bounds(op,640,480)
        assert {binder,tuner,'bar.scroll','more','id.900009','locate','row.0.more','row.0.less'}<=desktop.keys()
        assert sum(key.startswith('id.') for key in desktop)>=5
        op.shot('station-policy-default')
        op.do('field 0 0.00001','tap row.0.more')
        op.check('fieldvalue 0',r'field=0\.10001 ')
        op.do('tap row.0.less')
        op.check('fieldvalue 0',r'field=0\.00001 ')
        op.do('tap undo','press 258','press 265')
        op.check('fieldvalue 0',r'field=1\.1 focused=true')
        op.do('press 264')
        op.check('fieldvalue 0',r'field=1\.0 focused=true')
        assert 'save' not in bounds(op,640,480)
        op.do('scale 3','mouse 5 5','field 6 4')
        scaled=bounds(op,427,320)
        assert {'save','undo','bar.scroll','more'}<=scaled.keys()
        op.do('tap undo')
        op.check('fieldvalue 6','field=1 ')
        op.do('press 90 2')
        op.check('fieldvalue 6','field=4 ')
        wheel(op,scaled['bar.scroll'],-.25)
        assert 'prior' not in bounds(op,427,320)
        wheel(op,scaled['bar.scroll'],-.75)
        assert 'prior' in bounds(op,427,320)
        wheel(op,scaled['bar.scroll'],1)
        assert 'prior' not in bounds(op,427,320)
        op.do('press 267')
        op.check('buttons',r'\bprior\b')
        op.do('scrub bar.scroll 1')
        op.check('buttons',r'id\.9223372036854775807')
        op.do('tap list.1','tap list.0')
        op.check('buttons',r'id\.9223372036854775807')
        op.do('field 7 900009','tap locate')
        op.check('buttons',r'id\.900009')
        op.do('press 70 2','field 7 900009','press 257')
        op.check('notice','已定位到黑名单')
        op.check('buttons',r'id\.900009')
        op.shot('station-policy-3x')
        assert json.loads(cfg.read_text())==old and state(op)['revision']==rev
        op.do('field 7 900001')
        op.do('field 6 4')
        click(binder,True,False)
        op.check('fieldvalue 6','field=4 ')
        assert json.loads(cfg.read_text())['stock']==1
        op.do('field 6 1','scale 4','mouse 5 5')
        op.check('screen','PolicyScreen.*size=320x240')
        compact=bounds(op,320,240)
        assert {binder,tuner,'more','id.900009'}<=compact.keys()
        assert sum(key.startswith('id.') for key in compact)>=3
        op.do('tap more')
        op.check('buttons',r'\bprior\b')
        op.do('tap prior')
        op.check('buttons',r'id\.900009')
        heights=[v[binder][3] for v in (desktop,scaled,compact)]
        assert heights[0]>heights[1]>heights[2]>=18,heights
        result['panel']={'switchHeights':heights,'draftUndo':True,'pagedIDs':len(old['deny']),
                         'visibleRows':[sum(key.startswith('id.') for key in view) for view in (desktop,scaled,compact)]}
        op.shot('station-policy-binder')
        guest.do('sneakuse 1')
        refused('bindOnly','调谐台仅允许典藏版唱片')
        assert inventory(3)==original
        guest.do('sneakuse 0')
        assert 'loop=true user=GuestTest' in tray(0,'WORKING',1)
        click(tuner,True,True)
        click(binder,False,True)
        guest.check('jade','station=1 .*支持标准版和典藏版唱片')
        op.do('scale 2','mouse 5 5')
        op.shot('station-policy-tuner')
        ok('Each switch applies immediately, with no recipe changes or implicit save of a numeric edit')
        for i in (2,1):
            slot(i)
            guest.do('sneakuse 1')
            if i==2:
                guest.check('jade','station=1 count=1 .*再放入一张同曲唱片')
        tray(1,'LOADED',2)
        slot(6)
        before=state(op)['revision']
        server.console('cloudvinyl reload')
        verify(False,True,before+1,'reload')
        click(tuner,False,False)
        blocked=guest.check('jade','station=1 count=2 .*含标准版，无法开始.*仅限典藏版唱片')
        assert '空手右键开始' not in blocked and '取消并退回' in blocked
        result['blockedHint']=blocked.split(' hit=')[0]
        guest.do('use 1')
        refused('loaded','调谐台已禁用标准版唱片.*退回整组')
        tray(1,'LOADED',2)
        guest.shot('station-policy-blocked',.15)
        guest.do('sneakuse 1')
        tray(1,'EMPTY',0)
        pair=inventory(2)
        assert 'edition=false owner= loop=false code=' in pair and 'edition=true owner= loop=false code=' in pair
        result['cancelled']=pair
        ok('A loaded mixed tray is checked again at start and cancellation returns the original records')
        tray(0,'READY',1)
        guest.do('use 0')
        final=inventory(3)
        assert final.count('edition=false')==2 and 'edition=false owner=GuestTest loop=true code=' in final
        result['bound']=final
        click(tuner,False,True)
        for i in re.findall(r'slot=(\d+) id=900001 edition=false',final):
            slot(i)
            guest.do('sneakuse 1')
        tray(1,'LOADED',2)
        slot(6)
        guest.do('use 1')
        tray(1,'WORKING',2)
        click(tuner,False,False)
        tray(1,'READY',2)
        guest.do('use 1','use 1')
        grouped=inventory(3)
        codes=re.findall(r'code=([A-F0-9]{8})',grouped)
        assert len(codes)==2 and codes[0]==codes[1]
        assert 'edition=false owner=GuestTest loop=true code='+codes[0] in grouped
        assert 'edition=false owner= loop=false code='+codes[0] in grouped
        assert 'edition=true owner= loop=false code=\n' in grouped
        result['grouped']=grouped
        tray(1,'EMPTY',0)
        ok('Started jobs finish with access disabled. Both standard records retain their different marks')
        assert all('CV_TEST HTTP ' not in c.read() for c in (server,guest,op))
    result['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')


if __name__=='__main__':
    run(options())
