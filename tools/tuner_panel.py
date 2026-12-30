"""Exercise real clicks, server-owned inventory slots, competing players, OP policy and unlink."""
import json, re, shutil, time
from pathlib import Path
from artifacts import PROBE
from multiplayer import options
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from renditions import http
from settings_layout import bounds


def run(o):
    name=o.prefix+'panel'
    root=fresh(name)
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file,root/'eula.txt')
    args=['--fixture','--stage','duo']
    result=dict(instance=name,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),testSha256=digest(PROBE),
                checks=[],views={},actions={},inventories={})
    cfg=root/'config/cloudvinyl/server.json'
    cfg.parent.mkdir(parents=True,exist_ok=True)
    cfg.write_text('{"allowStandardTuner":false}\n')
    def client(tag,username):
        fresh(name+tag)
        return Instance(name+tag,'client',*args,'--user',username,'--connect','--jade','--height','960',port=o.port)
    def ok(text):
        result['checks'].append(text)
        print('PASS',text,flush=True)
    def tray(phase,n):
        return s.check('tray 1',rf'tray 1 {phase} count={n}\b',timeout=37 if phase=='READY' else 7)
    def inventory(key):
        data=s.do('stamps GuestTest')
        result['inventories'][key]=data
        return data
    def view(key=None,pattern='[{]'):
        data=json.loads(g.check('tuner','tuner=.*'+pattern).split('tuner=',1)[1].splitlines()[0])
        if key: result['views'][key]=data
        return data
    def press(key,right=False,c=None,shift=False):
        c=c or g
        c.check('buttons',r'\b'+re.escape(key)+r'\b')
        c.do(('righttap ' if right else 'shifttap ' if shift else 'tap ')+key)
    def edit(key,n,right=False,phase=None,shift=False):
        before=view()['revision']
        press(key,right,shift=shift)
        end=time.monotonic()+5
        while True:
            v=view()
            if v['revision']>before: break
            if time.monotonic()>end: raise AssertionError((key,before,v))
            time.sleep(.1)
        assert len(v['slots'])==n and (phase is None or v['phase']==phase),(key,v)
        result['actions'][str(v['revision'])]=dict(key=key,right=right,shift=shift,phase=v['phase'],count=n)
        return v
    def policy(on):
        v=str(on).lower()
        for c in (p,g): c.check('config','"allowBlankTuner":'+v)
    def toggle(on):
        press('allowBlankTuner',c=p)
        p.check('notice','配置已保存')
        policy(on)
        saved=json.loads(cfg.read_text())
        assert saved['allowBlankTuner'] is on and not saved['allowStandardTuner']
    with Instance(name,'server',*args,port=o.port).ready() as s,client('op','VinylTest') as p,client('guest','GuestTest') as g:
        for c in (p,g):
            c.ready(True)
            c.do('focus','clear','mouse 6 6','slot 8')
        for cmd in ('time set noon','weather clear','gamerule advance_time false','gamerule send_command_feedback false',
                    'tp VinylTest -.5 -60 .1 -47 25','tp GuestTest 1.5 -60 .1 0 25'): s.console(cmd)
        s.do('display silent')
        s.console('setblock 1 -60 2 cloudvinyl:channel_station[facing=north]')
        s.do('stock GuestTest 0 1 c','stock GuestTest 1 1 c','stock GuestTest 2 16 b',
             'stock GuestTest 3 2 c','stock GuestTest 4 1 s')
        policy(True)
        g.do('request allowBlankTuner 0','wait .25')
        g.check('notice','需要 OP 等级 2')
        policy(True)
        g.check('jade','空手右键打开面板')
        g.shot('tuner-empty')
        for c in (p,g):
            c.do('use')
            c.check('screen','TunerScreen')
        g.check('buttons',r'load.0.*load.3')
        assert 'load.4' not in g.do('buttons')
        g.shot('tuner-start')
        old=view('empty')
        s.do('stock GuestTest 0 5 c')
        changed=edit('load.0',0)
        assert '背包内容已变化' in changed['message']
        s.do('stock GuestTest 0 1 c')
        assert '背包内容已变化' in edit('load.0',0)['message']
        first=edit('load.0',1)
        g.do(f"tuneRequest {old['revision']} 1 one")
        tray('LOADED',1)
        assert view()['revision']==first['revision']
        p.check('tuner','closed')
        p.do('use')
        p.check('notice','GuestTest')
        assert 'slot=1 id=900001' in inventory('duplicate')
        ok('Missing option defaults on. Non-OP changes refused, two-view race, replaced slot and stale click are safe')
        s.console('op VinylTest')
        p.check('screen','op=true')
        p.do('command cloudvinyl')
        p.check('screen','ShopScreen')
        press('lists',c=p)
        p.check('screen','PolicyScreen')
        p.shot('tuner-policy')
        p.do('scale 4','mouse 4 4')
        p.check('screen','size=320x240')
        p.shot('tuner-policy-small')
        edit('load.1',2)
        edit('tray.1',2,True)
        edit('tray.0',1)
        edit('load.2',17,True)
        loaded=edit('load.3',18)
        assert [v['role'] for v in loaded['slots']]==['MASTER']+['RECEIVER']*16+['MASTER']
        assert not loaded.get('issue') and '右键开始' not in loaded['message']
        sizes=[]
        for scale,width,height,label in [(2,640,480,'tuner-loaded'),(3,427,320,'tuner-three'),(4,320,240,'tuner-small')]:
            g.do('scale '+str(scale),'mouse 5 5')
            rects=bounds(g,width,height)
            assert {'tray.0','tray.17','take','start'}<=rects.keys()
            # The primary action stays directly under the preview in all three scales.
            x,y,w,h=rects['tray.0']
            assert rects['start'][0]==x and rects['start'][2]==8*w
            assert rects['take'][0]+9*w<x and rects['take'][1]==rects['start'][1]
            sizes.append(w)
            assert view()['revision']==loaded['revision']
            g.shot(label)
        assert 24>=sizes[0]>sizes[1]>sizes[2]>=16,sizes
        result['trayCellWidths']=sizes
        toggle(False)
        blocked=view('blocked','空白唱片')
        assert '禁用' in blocked['issue'] and 'start' not in g.do('buttons')
        g.do('tuneRequest '+str(blocked['revision'])+' 0 start')
        tray('LOADED',18)
        g.shot('tuner-blocked')
        edit('take',0,phase='EMPTY')
        assert 'blank slot=2 count=16 code= playable=false' in inventory('cancelled')
        s.console('cloudvinyl reload')
        policy(False)
        assert 'load.2' not in g.do('buttons')
        toggle(True)
        ok('Batch of 18 previewed at three scales with distinct slot sizes. Toggle invalidates start, preserves all 18 and survives reload')
        g.do('scale 2','mouse 5 5')
        edit('load.0',1)
        batch=edit('load.2',17,shift=True)
        assert [slot['role'] for slot in batch['slots']]==['MASTER']+['RECEIVER']*16
        work=edit('start',17,phase='WORKING')
        assert 300<=work['total']<=600
        toggle(False)
        press('finish')
        g.check('tuner','closed')
        g.check('jade','编组中.*空白接收盘')
        g.shot('tuner-jade')
        g.do('use')
        view('working','WORKING')
        g.shot('tuner-progress')
        tray('READY',17)
        ready=view('complete','READY')
        g.shot('tuner-complete')
        code=ready['code']
        edit('finish',0,phase='EMPTY')
        actual=inventory('completed')
        assert 'blank slot=2 count=16 code='+code+' playable=true' in actual
        assert actual.count('role=MASTER')==1
        g.do('close')
        s.console('setblock 0 -60 2 jukebox\nsetblock 2 -60 2 jukebox')
        g.do('slot 2','wait .28','use 2','slot 0','wait .28','use 0')
        s.check('boxes 0 2','deck=2 disc=blank playing=true')
        for c in (g,p):c.check('mix','tracked=2 ready=2 channels=2 feeds=1',timeout=12)
        g.do('use 0')
        s.check('boxes 0 2','deck=2 disc=blank playing=false')
        for c in (g,p):c.check('mix','tracked=0 ready=0 channels=0 feeds=0')
        ok('Shift-click fills a batch and disabling during processing still completes the job. Existing receivers play after disabling the feature')
        toggle(True)
        g.do('slot 8','wait .3','use')
        g.check('screen','TunerScreen')
        one=edit('load.2',1)
        assert one['detachable'] and one['code']==code
        duplicate=edit('load.2',2)
        assert duplicate['detachable'] and 'start' not in g.do('buttons')
        press('detach')
        g.check('buttons','keep.*unlink')
        assert set(bounds(g,640,480))=={'keep','unlink'}
        g.do('twice unlink','press 256')
        g.check('buttons',r'\bdetach\b')
        assert view()['revision']==duplicate['revision']
        # Enter defaults to keeping the channel, never to the destructive action.
        press('detach')
        g.check('buttons','keep.*unlink')
        g.do('press 257')
        g.check('buttons',r'\bdetach\b')
        assert view()['revision']==duplicate['revision']
        press('detach')
        g.shot('tuner-confirm')
        press('keep')
        assert view()['revision']==duplicate['revision']
        press('detach')
        work=edit('unlink',2,phase='WORKING')
        assert work['detach']
        press('finish')
        g.check('jade','解除调谐中')
        g.shot('tuner-jade-unlink')
        tray('READY',2)
        g.check('jade','调谐已解除')
        g.do('use')
        tray('EMPTY',0)
        final=inventory('unlinked')
        assert 'count=2 code= playable=false' in final and 'count=13 code='+code+' playable=true' in final
        assert 'role=RECEIVER' in s.do('boxes 2')
        ok('Unlink requires confirmation and affects only two selected receivers. Thirteen stored and one installed retained the channel')
        g.do('wait .4','use')
        g.check('screen','TunerScreen')
        edit('load.1',1)
        rev=view()['revision']
        s.console('tp GuestTest 48.5 -60 0')
        g.do(f'tuneRequest {rev} 0 take')
        g.check('tuner','closed')
        tray('LOADED',1)
        s.console('tp GuestTest 1.5 -60 .1 0 25')
        g.do('slot 8','wait .55','sneakuse 1')
        tray('EMPTY',0)
        assert 'CV_TEST HTTP' not in s.read()
        assert all(http(c).get('/signal/900001')==1 for c in (g,p))
        ok('Out-of-range panel closed, stale withdrawal rejected. The owner could reclaim the tray after returning')
    result['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')


if __name__=='__main__':run(options())
