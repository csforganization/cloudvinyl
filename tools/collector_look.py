"""Collector cabinet in the real chunk renderer, with the same track in both editions."""
from contextlib import ExitStack
import argparse, json, re, shutil, time
from PIL import Image, ImageChops
from multiplayer import profile
from qa import SERVER_JAR, Instance, WORK, JAR, fresh, digest

def run(o):
    name=o.prefix+'cabinet'
    d=fresh(name)
    shutil.copyfile(o.eula_file,d/'eula.txt')
    assert 'eula=true' in (d/'eula.txt').read_text().splitlines()
    ops=[profile('VinylTest',2)]
    if o.owner:ops.append(profile(o.owner,4))
    (d/'ops.json').write_text(json.dumps(ops)+'\n')
    result=dict(instance=name,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),pack=o.pack,checks=[],states={})
    def ok(s):
        result['checks'].append(s)
        print('PASS',s,flush=True)
    base=['--stage','duo','--fixture']+(['--pack'] if o.pack else [])
    regular='minecraft:block/jukebox_side'
    trim='cloudvinyl:block/collector_inlay'
    def spawn(tag,user,stack):
        label=name+tag
        fresh(label)
        extra=['--loader','0.19.3','--api','0.154.0'] if user=='GuestTest' else []
        c=stack.enter_context(Instance(label,'client',*base,*extra,'--minimal-particles','--connect','--user',user,port=o.port))
        if o.pack:
            c.ready()
            for _ in range(3):
                if 'net.lopymine.mossylib.announcement.AnnouncementScreen' not in c.do('screen'): break
                c.do('wait 7','click 320 292','wait 0.5')
        c.ready(True)
        if o.pack:
            # Even a failed assertion should disconnect and release the test
            # pack's map-cache executor before the shutdown watchdog runs.
            stack.callback(teardown,c)
        c.do('focus','wait 0.3','clear','mouse 7 7')
        return c
    def frame(c,key,flags,server=True,personal=True):
        def flag(v):return str(bool(v)).lower()
        body=[f'cabinet server={flag(server)} personal={flag(personal)} tracked={sum(flags)}']
        for x,has in zip((0,2),flags):
            show=has and server and personal
            # Inspect the actual emitted quads. The grille remains the vanilla
            # particle material on both editions, even with the inlay enabled.
            pieces=({trim:20,regular:37,'minecraft:block/jukebox_top':5} if show
                    else {regular:5,'minecraft:block/jukebox_top':1})
            parts=', '.join(f'{k}={v}' for k,v in sorted(pieces.items()))
            body.append(f'box x={x} edition={flag(has)} sprite={regular} brass={20 if show else 0} faces={{{parts}}}')
        try:
            state=c.check('cabinet 0 2','(?s)'+'.*'.join(map(re.escape,body)),timeout=7)
        except AssertionError:
            c.shot('failed-'+key)
            raise
        result['states'][key]=state
    def media(c):
        return [c.read().count(route) for route in ('CV_TEST HTTP /api/song/enhance/player/url','CV_TEST HTTP /signal/')]
    def teardown(c):
        c.do('clear','leave')
        # A pack may show its own announcements over the title screen. Check
        # the connection and voices directly before retiring its test workers.
        c.check('session','connected=false .*audio=0 preview=false')
        if o.pack:c.do('wait 2','retirebaritone')
        else:c.check('screen','TitleScreen')
        c.check('cabinet','tracked=0')
    def view(s):
        s.console('tp VinylTest 1.5 -60 -0.35 0 21')
    def compare(c):
        a,b=(Image.open(c.d/'screenshots'/(x+'.png')).convert('RGB') for x in ('collector-cabinet','cabinet-disabled'))
        w,h=a.size
        diff=ImageChops.difference(a,b)
        def changes(x,y):
            region=diff.crop((int(w*x),int(.34*h),int(w*y),int(.73*h)))
            pixels=region.get_flattened_data() if hasattr(region,'get_flattened_data') else region.getdata()
            return sum(max(px)>48 for px in pixels)
        # Looking south, east (+x) is on the left. Only the collector image changes.
        left,right=changes(.12,.42),changes(.58,.88)
        result['changedPixels']={'collector':left,'ordinary':right}
        print('CHANGED',left,right,flush=True)
        # Four small side plates and two narrow slot borders. Fail a full
        # recolor as well as a missing inlay or an altered ordinary jukebox.
        assert max(200,4*right)<left<2200,(left,right)
    with Instance(name,'server',*base,port=o.port) as s, ExitStack() as clients:
        s.ready()
        a=spawn('op','VinylTest',clients)
        if o.pack:result['sodium']=re.search(r'- sodium ([^\s]+)',a.read())[1]
        s.console('time set noon')
        s.console('weather clear')
        s.do('stand','display','cabinet 2 regular')
        view(s)
        a.do('hud')
        frame(a,'ordinary',[0,0])
        s.do('cabinet 2 collector')
        frame(a,'collector',[0,1])
        a.check('mix','tracked=2 ready=2 channels=2 feeds=1 .*failed=0',timeout=12)
        a.shot('collector-cabinet',2)
        ok('switching editions of the same track in an occupied jukebox changes only that block')
        before=media(a)
        a.do('menu','wait 0.5','tap collectorJukebox','wait 0.4','tap done')
        frame(a,'personalOff',[0,1],personal=False)
        a.shot('cabinet-disabled',1.8)
        compare(a)
        prefs=a.d/'config/cloudvinyl/client.json'
        assert not json.loads(prefs.read_text())['collectorJukebox']
        a.do('menu','wait 0.4','tap collectorJukebox','wait 0.35')
        a.shot('cabinet-settings')
        a.do('tap done')
        frame(a,'personalOn',[0,1])
        assert json.loads(prefs.read_text())['collectorJukebox']
        ok('personal texture switch immediately rebuilds the rendered section and persists to client.json')
        b=None
        if not o.pack:
            b=spawn('guest','GuestTest',clients)
            s.console('tp GuestTest 1.5 -60 -1.5 0 15')
            frame(b,'lateJoin',[0,1])
            b.do('request collectorJukebox 0')
            b.check('notice','需要 OP 等级 2')
            frame(b,'denied',[0,1])
            b.do('records 0','menu','wait 0.4','tap collectorJukebox','tap done')
            frame(b,'guestOff',[0,1],personal=False)
            frame(a,'opUnchanged',[0,1])
            ok('0.19.3 and API 0.154.0 late join, denied guest edit and independent local settings')
        a.do('focus','command cloudvinyl')
        a.check('screen','ShopScreen')
        a.do('wait 0.4','tap policy')
        a.check('screen','PolicyScreen')
        a.do('wait 0.45','tap collectorJukebox')
        frame(a,'serverOff',[0,1],server=False)
        assert not json.loads((d/'config/cloudvinyl/server.json').read_text())['collectorJukebox']
        if b:
            frame(b,'guestServerOff',[0,1],False,False)
            b.do('menu','wait 0.4','tap collectorJukebox','wait 6')
            b.shot('cabinet-limited')
            b.do('tap done')
            frame(b,'guestLimited',[0,1],server=False)
        a.do('tap collectorJukebox')
        frame(a,'serverOn',[0,1])
        if b:frame(b,'guestOnMuted',[0,1])
        a.do('clear')
        result['requests']={'before':before,'after':media(a)}
        assert before==media(a)
        ok('OP toggles the public rule both ways without changing an active audio stream')
        s.do('cabinet 2 end')
        frame(a,'ended',[0,1])
        s.do('cabinet 2 empty')
        frame(a,'empty',[0,0])
        s.do('cabinet 2 collector','cabinet 0 collector')
        frame(a,'both',[1,1])
        s.do('cabinet 0 regular','cabinet 2 end')
        frame(a,'again',[0,1])
        ok('the edition remains after playback ends, clears on extraction and can be applied again')
        if b:teardown(b)
        s.console('tp VinylTest 384.5 -60 0.5')
        a.check('cabinet','tracked=0',timeout=12)
        view(s)
        frame(a,'chunkReturn',[0,1])
        s.console('setblock 2 -60 2 air')
        a.check('cabinet','tracked=0')
        s.console('setblock 2 -60 2 minecraft:jukebox')
        frame(a,'replaced',[0,0])
        s.do('cabinet 2 collector','cabinet 2 end')
        frame(a,'saved',[0,1])
        if o.pack:clients.close()
        else:teardown(a)
        ok('unloading the chunk, replacing the block and disconnecting clear the matching client entries')
    if not o.pack:
        s.log.replace(WORK/(name+'-first.log'))
        with Instance(name,'server',*base,port=o.port) as server, ExitStack() as clients:
            server.ready()
            c=spawn('restart','VinylTest',clients)
            view(server)
            frame(c,'restart',[0,1])
            teardown(c)
            ok('a stopped collector disc survives world save and recreates its appearance on a new client')
    result['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(result,indent=2,ensure_ascii=False)+'\n')
    print('PASS',name)
if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('--prefix',required=True)
    p.add_argument('--port',type=int,default=25862)
    p.add_argument('--owner')
    p.add_argument('--eula-file',required=True)
    p.add_argument('--pack',action='store_true')
    run(p.parse_args())
