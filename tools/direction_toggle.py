"""Verify vanilla directional audio toggles live while two clients hear a jukebox."""
from qa import *
import json, os, shutil, time
from multiplayer import extra_operators, options, profile

def run(opt):
    name=opt.prefix+'direction'
    directory=fresh(name)
    if opt.eula_file:
        assert 'eula=true' in open(opt.eula_file).read().splitlines()
        shutil.copyfile(opt.eula_file,directory/'eula.txt')
    else: assert os.getenv('CV_ACCEPT_EULA')=='true'
    (directory/'ops.json').write_text(json.dumps([profile('VinylTest',2),*extra_operators(opt.owner)],indent=2)+'\n')
    common=['--fixture','--stage','duo']
    def client(user):
        fresh(opt.prefix+user)
        return Instance(opt.prefix+user,'client',*common,'--connect','--user',user,port=opt.port)
    checks=[]
    with Instance(name,'server',*common,port=opt.port).ready() as s, client('VinylTest') as a, client('GuestTest') as b:
        a.ready(True); b.ready(True)
        for c in (a,b): c.do('clear','mouse 10 10')
        def active(c):
            return c.check('screen',r'active=1 mixed=[1-9]',timeout=12)
        def probe(c):
            c.do('audio')
            return c.read().split('CV_TEST DO audio')[-1]
        def clock(c,enabled):
            line=probe(c)
            assert ('directional='+str(enabled).lower()+' hrtf='+str(enabled).lower()+
                    ' hrtfStatus='+str(int(enabled))) in line,line
            assert 'relative=0' in line and 'distance=64.0' in line,line
            return tuple(map(int,re.search(r'elapsed=(\d+) epoch=(\d+)',line).groups()))
        def state(c,enabled):
            return clock(c,enabled)[0]
        s.console('tp VinylTest 0.5 -60 -1.5 0 0')
        s.console('tp GuestTest 0.5 -60 1.5 180 0')
        s.do('play')
        active(a);active(b)
        state(a,False);state(b,False)
        checks.append('default-disabled HRTF and world-relative OpenAL source on both clients')
        time.sleep(1.8)
        for c in (a,b):
            old=state(c,False)
            c.do('directional true')
            c.check('directional','directional=true')
            active(c);state(c,True)
            before=int(re.search(r'elapsed=(\d+)',probe(c)).group(1))
            time.sleep(1.2)
            active(c)
            after=int(re.search(r'elapsed=(\d+)',probe(c)).group(1))
            assert old<=before<old+2000 and after>before+500,(old,before,after)
        checks.append('enabling vanilla HRTF during playback resumes continuously at track position')
        for c in (a,b):
            c.do('directional false')
            c.check('directional','directional=false')
            active(c);state(c,False)
            before=int(re.search(r'elapsed=(\d+)',probe(c)).group(1))
            time.sleep(1)
            active(c)
            after=int(re.search(r'elapsed=(\d+)',probe(c)).group(1))
            assert after>before+450,(before,after)
        checks.append('disabling vanilla HRTF during playback resumes continuously on conventional stereo')
        b.do('soundoptions')
        b.check('screen','SoundOptionsScreen')
        old,stamp=clock(b,False)
        b.do('togglehrtf')
        b.shot('vanilla-directional',.4)
        b.do('close','menu')
        b.check('screen','SettingsScreen')
        found=b.do('buttons')
        assert 'directional' not in found,found
        b.check('directional','directional=true')
        active(b)
        after,stamp2=clock(b,True)
        # Screenshot/GUI latency is not an audio jump. Compare against the clock
        # sampled by the same game frame, including any time spent navigating.
        drift=abs((after-old)-(stamp2-stamp))
        assert after>=old and drift<250,(old,after,drift)
        state(a,False)
        assert 'directionalAudio:true' in (b.d/'options.txt').read_text()
        b.shot('settings-directional',.6)
        b.do('tap reset','tap reset','close')
        b.check('directional','directional=true')
        active(b)
        checks.append('actual vanilla sound screen toggle takes effect, local panel is read-only and reset preserves the game setting')
        a.do('command cloudvinyl')
        a.check('songs','selection=900001')
        a.do('tap preview')
        a.check('screen','playing=true buffer=false')
        a.do('scrub bar.progress 0.3')
        a.check('screen',r'elapsed=[45]\d{4} playing=true buffer=false')
        a.do('tap settings','directional true')
        a.check('screen',r'elapsed=[45]\d{4} playing=true buffer=false')
        active(a); state(a,True)
        assert re.search(r'preview channels=2 mixed=[1-9]\d* relative=true mode=NONE',probe(a))
        a.do('tap done','tap preview')
        a.check('preview','已暂停')
        a.do('reloadsound','wait 1')
        active(a);state(a,True)
        a.check('preview','已暂停')
        a.do('tap preview')
        a.check('screen',r'elapsed=[45]\d{4} playing=true buffer=false')
        checks.append('stereo preview resumes at its own seek point; a paused preview stays paused on mixer reload')
        counts={}
        for client,expected in ((a,2),(b,1)):
            log=client.read()
            counts[client.name]={key:log.count('CV_TEST HTTP '+endpoint+' 200') for key,endpoint in
                (('detail','/api/v3/song/detail'),('grant','/api/song/enhance/player/url'),('audio','/signal/900001'))}
            assert counts[client.name]['audio']==counts[client.name]['grant']==expected,counts
            assert 1<=counts[client.name]['detail']<=expected, counts
        checks.append('zero additional grants or audio requests on pause, seek, HRTF toggles and sound engine reload')
        s.do('eject')
        for c in (a,b): c.check('screen','active=0')
        assert 'CV_TEST HTTP' not in s.read()
    data={'sha256':digest(JAR),'serverSha256':digest(SERVER_JAR),'instance':name,'checks':checks,'requests':counts,'toggleDriftMs':drift,'result':'pass'}
    (WORK/(name+'.json')).write_text(json.dumps(data,ensure_ascii=False,indent=2)+'\n')
    print('PASS',name,*checks,sep='\n')
    return data

if __name__=='__main__': run(options())
