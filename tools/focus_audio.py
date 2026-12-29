"""Switch actual GLFW windows on a private display and measure the vanilla OpenAL output."""
from collections import Counter
import argparse, json, re, time
from qa import JAR, WORK, Instance, digest
from pause_game import make_world, snapshot
from mix_levels import measure

def run(o):
    name=o.prefix+'focus'
    folder=make_world(name,o)
    wave=folder/'mix.wav'
    result=dict(instance=name,sha256=digest(JAR),checks=[],switches=[])
    def ok(msg):
        if not o.baseline:
            result['checks'].append(msg)
            print('PASS',msg,flush=True)
    def sample(duration=2.4):
        a=wave.stat().st_size
        time.sleep(duration)
        return measure(wave,(a,wave.stat().st_size))
    flags=[] if o.vanilla else ['--pack'] if o.pack else ['--dynamic-fps']
    with Instance(name,'client','--fixture','--stage','duo','--capture-noise','--directional','--singleplayer',*flags) as c:
        if o.pack:
            c.ready()
            for _ in range(3):
                if 'net.lopymine.mossylib.announcement.AnnouncementScreen' not in c.do('screen'): break
                c.do('wait 7','click 320 292','wait 0.5')
            result['packMods']=len(list((folder/'mods').glob('*.jar')))-2
        c.ready(True)
        result['dynamicFPS']=next((f.name for f in (folder/'mods').glob('*dynamic-fps*jar')),None)
        assert bool(result['dynamicFPS'])==bool(flags)
        # Pack welcome dialogs can pause the integrated server. Screen removal
        # takes effect one tick after the client command, before starting audio.
        c.do('focus','clear','wait .4')
        if o.pack:
            for _ in range(3):
                if 'MesheliumPopupScreen' not in c.do('screen'): break
                # Use the popup's normal Escape/dismiss path. Leave the
                # renderer and its reminder preference unchanged.
                c.do('press 256','wait .7')
        c.check('window','focused=true .*paused=false screen=none',timeout=12)
        c.do('single stand','wait 1','window true')
        def window(focused,paused):
            return c.check('window','focused='+str(focused).lower()+' pauseOnLostFocus=true paused='+
                        str(paused).lower()+' screen='+('PauseScreen' if paused else 'none'),timeout=12)
        def ready(n):
            c.check('mix',f'tracked={n} ready={n} channels={n} feeds={n} windows={n} pool={n} failed=0',timeout=12)
        def toggle(focus):
            c.do('focus' if focus else 'away')
            state=window(focus,True)
            if not o.vanilla:
                state=c.check('window','paused=true screen=PauseScreen power='+('FOCUSED' if focus else 'UNFOCUSED'),timeout=8)
            return state
        window(True,False)
        c.do('single play','single play 2')
        ready(2)
        result['playing']=sample()
        assert result['playing']['minSectionRms']>1
        # Esc first. Keep the menu visible while both leaving and returning to the game.
        c.do('pausegame')
        window(True,True)
        time.sleep(.35)
        start=snapshot(c,True,2)
        result['begin']=start
        result['beforeSwitch']=sample()
        assert result['beforeSwitch']['peak']<=1 and all(x['state']=='paused' for x in start.values())
        for focus in (False,True,False,True):
            state=toggle(focus)
            output=sample()
            rows=snapshot(c,True,2)
            result['switches'].append(dict(window=state,wave=output,voices=rows))
            print('SWITCH',state,output['peak'],flush=True)
            if not o.baseline:
                assert output['peak']<=1
                for sid,row in rows.items():
                    for k in ('pos','bytes','pipe','state','sample'):
                        assert row[k]==start[sid][k],(k,rows,start)
        ok('two focus round trips after Esc: silent output, frozen sample, decoder and clock on both records')
        c.do('clear')
        window(True,False)
        resumed=snapshot(c,False,2)
        result['resume']=resumed
        result['after']=sample()
        if not o.baseline:
            assert result['after']['minSectionRms']>1
            for sid,row in resumed.items():
                assert row['state']=='playing' and row['pipe']==start[sid]['pipe']
                assert 0<=row['pos']-start[sid]['pos']<950
        ok('only closing the pause menu resumes playback, without replacing a healthy channel')
        if not o.baseline:
            c.do('away')
            window(False,True)
            time.sleep(.4)
            lost=snapshot(c,True,2)
            bg=sample()
            toggle(True)
            fg=sample()
            back=snapshot(c,True,2)
            result['autoPause']=dict(begin=lost,background=bg,foreground=fg,back=back)
            assert bg['peak']<=1 and fg['peak']<=1
            for sid in lost:
                for k in ('pos','bytes','pipe','state','sample'):assert lost[sid][k]==back[sid][k]
            c.do('clear')
            window(True,False)
            ready(2)
            assert all(row['state']=='playing' for row in snapshot(c,False,2).values())
            ok('vanilla pause-on-lost-focus also stays silent until the world actually resumes')
        # Abruptly drop one native voice while the server still plays its disc.
        before=snapshot(c,False,2)
        if before['900001']['state']=='playing':
            c.do('losevoice 900001')
            time.sleep(2.5)
        recovered=snapshot(c,False,2)
        result['loss']=dict(before=before,after=recovered,state=c.do('mix'))
        if not o.baseline:
            ready(2)
            for sid,row in recovered.items():
                assert row['state']=='playing' and row['pos']>=before[sid]['pos']
                assert abs(row['pos']-before[sid]['pos']-row['epoch']+before[sid]['epoch'])<650
            assert recovered['900001']['pipe']!=before['900001']['pipe']
            assert recovered['900002']['pipe']==before['900002']['pipe']
        ok('one lost OpenAL channel recovers near the server timeline while the other channel stays attached')
        if not o.baseline:
            c.do('pausegame')
            window(True,True)
            held=snapshot(c,True,2)
            c.do('losevoice 900002','wait 0.5')
            toggle(False)
            asleep=sample()
            toggle(True)
            during=snapshot(c,True,2)
            c.do('clear')
            window(True,False)
            time.sleep(.45)
            ready(2)
            awake=snapshot(c,False,2)
            result['pausedLoss']=dict(before=held,during=during,wave=asleep,after=awake)
            assert asleep['peak']<=1
            assert during['900002']['state']=='none' and during['900001']['state']=='paused'
            for sid,row in awake.items():
                assert row['state']=='playing' and -150<=row['pos']-held[sid]['pos']<1400
            assert awake['900001']['pipe']==held['900001']['pipe'] and awake['900002']['pipe']!=held['900002']['pipe']
            ok('a channel lost in the pause menu is replaced only when gameplay resumes')
            c.do('single stopother','wait 0.4')
            ready(2)
            c.do('single stoprecords')
            ready(0)
            time.sleep(.4)
            result['commandStop']=sample()
            assert result['commandStop']['peak']<=1
            ready(0)
            ok('a different sound ID is ignored and a matching vanilla stopsound stays silent')
        c.do('single eject 2','single eject')
        ready(0)
        time.sleep(.3)
        mute=sample()
        assert mute['peak']<=1,mute
        c.do('single play')
        time.sleep(1.5)
        result['reinsert']=dict(voices=snapshot(c,False,1),wave=sample(),state=c.do('mix'))
        if not o.baseline:
            assert result['reinsert']['voices']['900001']['state']=='playing'
            assert result['reinsert']['wave']['minSectionRms']>1
        ok('eject is silent and re-inserting the same record in the same block produces nonzero mixer output')
        counts=Counter(re.findall(r'CV_TEST HTTP /signal/(\d+) 200',c.read()))
        result['requests']=dict(counts)
        result['grants']=c.read().count('CV_TEST HTTP /api/song/enhance/player/url 200')
        if not o.baseline:
            assert counts=={'900001':2,'900002':1} and result['grants']==3,result
        ok('no extra grant or stream for window changes, pause, or channel repair; a fresh insertion plays once')
        c.do('single break','single break 2')
        ready(0)
        from control import request
        c.do('pausegame')
        window(True,True)
        snapshot(c,True,0)
        request(name,'savequit',seconds=65)
        c.check('session','connected=false .*audio=0 preview=false')
        if o.pack:c.do('wait 2','retirebaritone')
        else:c.check('screen','TitleScreen')
    result['result']='baseline' if o.baseline else 'pass'
    (WORK/(name+'.json')).write_text(json.dumps(result,indent=2,ensure_ascii=False)+'\n')
    wave.unlink()
    print(result['result'],name)

if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('--prefix',required=True)
    p.add_argument('--port',type=int,default=25862)
    p.add_argument('--owner')
    p.add_argument('--eula-file',required=True)
    mods=p.add_mutually_exclusive_group()
    mods.add_argument('--vanilla',action='store_true',help='omit Dynamic FPS')
    mods.add_argument('--pack',action='store_true',help='use the complete isolated pack with Dynamic FPS')
    p.add_argument('--baseline',action='store_true',help='collect failing measurements for comparison')
    run(p.parse_args())
