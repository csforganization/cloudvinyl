"""Inspect the actual Jade overlay on both a bare server and a saved world with Jade."""
from contextlib import ExitStack
import argparse,json,re,shutil
from multiplayer import profile
from qa import JAR,SERVER_JAR,WORK,digest,fresh,Instance

def run(o):
    root=o.prefix+'jade'
    world=fresh(root)
    shutil.copyfile(o.eula_file,world/'eula.txt')
    assert 'eula=true' in (world/'eula.txt').read_text().splitlines()
    operators=[profile('VinylTest',2)]
    if o.owner:operators.append(profile(o.owner,4))
    (world/'ops.json').write_text(json.dumps(operators)+'\n')
    report=dict(instance=root,sha256=digest(JAR),serverSha256=digest(SERVER_JAR),
                pack=o.pack,checks=[],states={})
    def passed(msg):
        report['checks'].append(msg)
        print('PASS',msg,flush=True)
    common=['--fixture','--stage','duo']+(['--pack'] if o.pack else [])
    def open_client(stack,suffix):
        client=fresh(root+suffix)
        if suffix=='b':
            shutil.copytree(WORK/(root+'a')/'config/jade',client/'config/jade')
        a=stack.enter_context(Instance(root+suffix,'client',*common,'--jade','--connect','--height','800' if o.pack else '960',port=o.port))
        if o.pack:
            a.ready()
            for _ in range(3):
                if 'net.lopymine.mossylib.announcement.AnnouncementScreen' not in a.do('screen'):break
                a.do('wait 7','click 320 292','wait 0.5')
        a.ready(True)
        def leave():
            a.do('clear','leave')
            a.check('session','connected=false .*audio=0 preview=false')
            a.do('wait 2','retirebaritone')
        if o.pack:stack.callback(leave)
        a.do('focus','wait 0.5','clear')
        report['jade']=re.search(r'- jade ([^\s]+)',a.read())[1]
        return a
    def aim():
        s.console('tp VinylTest 2.35 -59 0.35 22 42')
    def aim_box():
        s.console('tp VinylTest 1.35 -59 0.35 22 42')
    def expect(key,pattern,shot=True,timeout=8):
        try:
            msg=a.check('jade',r'^jade .*text=.*'+pattern,timeout)
        except AssertionError:
            a.shot('failed-'+key)
            raise
        report['states'][key]=msg.partition(' hit=')[0]
        if shot:a.shot('jade-'+key,.20)
        return msg
    def bind(i):
        a.do('sneakuse')
        a.check('screen','ShopScreen')
        a.check('songs','selection=900001')
        # Wait for the next rendered frame to publish hit boxes after the
        # catalog arrived, including under software rendering in a large pack.
        if i:
            a.check('buttons','row[.]'+str(i))
            a.do('tap row.'+str(i))
        a.check('buttons','bind')
        a.do('tap bind')
        a.check('notice','已绑定')
        a.do('close')
        aim()
    def http():
        return sum(a.read().count('CV_TEST HTTP '+p) for p in ('/api/','/signal/'))
    def settings(*buttons,shot=False):
        a.do('menu','mouse 6 6','wait 0.5')
        if shot:a.shot('jade-entry')
        a.do('tap jadeSettings','mouse 6 6','wait 0.6')
        a.check('screen','PluginsConfigScreen')
        # Wait for the actual widgets. At these sizes the preview overlay
        # above the list can cover the first 80 GUI pixels of the screen.
        prior=None
        for _ in range(24):
            controls=a.check('jadeopts','save@')
            xy=re.findall(r'(?:engraver|jukebox)@(\d+),(\d+)',controls)
            if len(xy)==2 and xy==prior and all(int(x)>100 and 100<int(y)<(370 if o.pack else 450) for x,y in xy):break
            prior=xy
            a.do('wait 0.22')
        else:raise AssertionError(controls)
        assert '云胶唱片/刻录机状态' in controls and '云胶唱片/唱片机播放信息' in controls,controls
        report['options']=controls
        if shot:a.shot('jade-config')
        for name in (*buttons,'save'):
            xy=re.search(name+r'@(\d+),(\d+)',controls)
            a.do('click '+' '.join(xy.groups()),'wait 0.3')
        a.check('screen','SettingsScreen')
        a.do('tap done','wait 0.4')
    def boxes():
        aim_box()
        s.do('cabinet 0 regular')
        regular=expect('standard','标准版.*00:.. / 02:45.*松林夜航.*青苔电台.*正在播放')
        assert '正在播放：云胶唱片' not in regular
        start=http()
        a.do('wait 1.25')
        later=expect('standardLater','标准版.*00:.. / 02:45',False)
        assert re.search('00:([0-9]+) /',regular)[1]!=re.search('00:([0-9]+) /',later)[1]
        assert start==http()
        s.do('cabinet 0 empty','wait 0.5','cabinet 0 collector')
        effect='典藏版.*松林夜航.*青苔电台.*混响 65% · (AVX2|SSE2|NEON|Java)'
        expect('collector',effect)
        start=http()
        a.do('menu','wait 0.4','tap collectorReverb','tap done')
        expect('localOff','典藏版.*混响 · 本机已关闭')
        a.do('menu','wait 0.4','tap collectorReverb','tap done')
        expect('restoredEffect',effect,False)
        settings('engraver',shot=True)
        a.check('jadeopts','engraver=false jukebox=true')
        expect('oneOn',effect,False)
        aim()
        hidden=expect('hiddenEngraver','刻录机',False)
        assert '刻录完成' not in hidden and '琥珀色车站' not in hidden,hidden
        settings('engraver','jukebox')
        a.check('jadeopts','engraver=true jukebox=false')
        expect('oneOff','刻录完成.*琥珀色车站',False)
        aim_box()
        hidden=expect('hiddenBox','唱片机',False)
        assert '典藏版' not in hidden and '青苔电台' not in hidden,hidden
        settings('jukebox')
        a.check('jadeopts','engraver=true jukebox=true')
        expect('bothOn',effect,False)
        assert start==http()
        report['jukeboxExtraRequests']=http()-start
        passed('Jade plugin page via CloudVinyl settings, translated group, two independent toggles, no new media requests')
        passed('standard and collector, live progress and actual client DSP, local reverb off and back on')
        s.do('cabinet 0 end')
        expect('stopped','典藏版.*02:45.*松林夜航.*播放结束')
        s.do('cabinet 0 empty','wait 0.5')
        empty=expect('emptyBox','唱片机',False)
        assert '典藏版' not in empty and '松林夜航' not in empty
        s.do('cabinet 0 vanilla','wait 0.9')
        normal=expect('vanilla','唱片机')
        assert '松林夜航' not in normal and '典藏版' not in normal and '标准版' not in normal
        s.do('cabinet 0 empty','cabinet 0 collector','wait 0.5','cabinet 0 end')
        expect('idle','典藏版.*播放结束',False)
        passed('eject and vanilla discs leave no CloudVinyl overlay, stopped collector still identified')
        if not o.pack:settings('jukebox')
        aim()
    def working(key):
        # The first packet can arrive on the very tick on which the disc
        # was inserted. Keep that observation, then require positive progress
        # and independently check a second reading with fewer seconds left.
        for _ in range(6):
            msg=expect(key,'刻录中.*还剩.*琥珀色车站.*WINDMILL',shot=False)
            length,seconds,fraction=re.search(r'length=(\d+) seconds=(\d+) progress=([0-9.E-]+)',msg).groups()
            length,seconds,fraction=int(length),int(seconds),float(fraction)
            assert 100<=length<=300 and length%20==0 and 0<=fraction<1
            assert 0<seconds<=length//20
            if fraction>0:
                a.shot('jade-'+key,.20)
                return length,seconds,fraction
            assert key=='working' and seconds==length//20
            report['states']['firstTick']=report['states'][key]
            a.do('wait 0.10')
        raise AssertionError('Jade engraving progress did not begin')
    bound='已绑定.*手持空白唱片右键.*琥珀色车站.*WINDMILL'
    with Instance(root,'server',*common,*(['--jade'] if o.pack else []),port=o.port) as s,ExitStack() as stack:
        s.ready()
        assert ('- jade ' in s.read())==o.pack
        a=open_client(stack,'a')
        s.console('time set noon')
        s.console('weather clear')
        s.console('gamerule advance_time false')
        s.console('setblock 2 -60 0 spruce_planks')
        s.do('display','cabinet 0 empty','cabinet 2 empty','setup')
        aim()
        a.do('wait 0.6','selectBlank')
        expect('empty','未绑定.*潜行右键选歌')
        bind(0)
        expect('first','已绑定.*松林夜航.*青苔电台',False)
        bind(1)
        expect('bound',bound)
        passed('real Jade ray hit, empty, first bind, changed binding at the same block state')
        before=http()
        a.do('selectBlank','use')
        first=working('working')
        a.do('wait 1.12')
        second=working('later')
        assert first[0]==second[0] and first[1]>second[1] and first[2]<second[2]
        expect('ready','刻录完成.*右键取碟.*琥珀色车站',timeout=19)
        assert 'length=0 seconds=0' in report['states']['ready']
        assert before==http()
        report['overlayRequests']=http()-before
        passed('timer decreases, measured job fraction increases, completion clears clock, zero extra requests')
        boxes()
        if not o.pack:s.console('save-all flush')
        else:
            a.do('use')
            expect('after',bound,False)
            passed('full pack, both sides have Jade, status retained after ejection')
    if not o.pack:
        s.log.replace(WORK/(root+'-before.log'))
        with Instance(root,'server',*common,'--jade',port=o.port) as s,ExitStack() as stack:
            s.ready()
            assert '- jade ' in s.read()
            a=open_client(stack,'b')
            a.check('jadeopts','engraver=true jukebox=false')
            settings('jukebox')
            aim_box()
            expect('restoredBox','典藏版.*松林夜航.*播放结束')
            passed('Jade settings persisted across client restart, stopped jukebox snapshot on new connection')
            aim()
            expect('restored','刻录完成.*右键取碟.*琥珀色车站')
            a.do('use')
            expect('after',bound,False)
            s.check('machine','drops blank=0 standard=1 collector=0 song=900002')
            passed('fresh client joins saved world with Jade on server, right click ejects one disc')
    report['result']='pass'
    (WORK/(root+'.json')).write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('--prefix',required=True)
    p.add_argument('--port',type=int,default=25862)
    p.add_argument('--eula-file',required=True)
    p.add_argument('--owner')
    p.add_argument('--pack',action='store_true')
    run(p.parse_args())
