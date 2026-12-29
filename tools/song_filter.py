"""Change the local filter through real buttons and count loopback HTTP / attempted artwork."""
from collections import Counter
import argparse, json, re, time
from qa import JAR, WORK, Instance, digest, fresh

def run(prefix):
    name=prefix+'filter'
    d=fresh(name)
    data=dict(sha256=digest(JAR),instance=name,checks=[],states={},requests={})
    def ok(label):
        print('PASS',label,flush=True)
        data['checks'].append(label)
    with Instance(name,'client','--fixture','--stage','duo','--height','960') as c:
        c.ready()
        c.do('focus','localcatalog','shop','mouse 4 4')
        c.check('songs','selection=900001')
        c.do('field 0 cvfilter','tap search')
        c.check('songs','songs=12 .*selection=900001')
        def counts():
            return dict(Counter(re.findall(r'CV_TEST HTTP (\S+) \d+ id=',c.read())))
        def state(tag,mode,keep,rows,attempts=None):
            text=c.check('filtered','filtered='+mode+' keep='+str(keep).lower()+' .*pendingArt=0')
            ids=[int(x)-900000 for x in re.findall(r'9000\d\d',text.split('rows=')[1].split(']')[0])]
            assert ids==rows,(tag,text,ids,rows)
            rejected=int(re.search(r'rejectedArt=(\d+)',text)[1])
            if attempts!=None:assert attempts==rejected,(tag,attempts,text)
            data['states'][tag]=text
            data['requests'][tag]=counts()
            return rejected
        def tap(mode):
            c.do('tap filter')
            c.check('buttons','filter.OFF')
            c.do('tap filter.'+mode)
        all_ids=[1,9,10,25,7,3,4,2,6,5,8,12]
        allowed=[1,3,4,2,6,5,8,12]
        c.check('filtered',r'rejectedArt=7 pendingArt=0')
        art=state('before','OFF',True,all_ids)
        initial=counts()
        assert initial.get('/api/search/get/web')==1 and '/api/song/enhance/player/url' not in initial
        c.do('tap filter')
        c.check('buttons','filter.unknown')
        c.shot('filter-menu')
        c.do('press 256')
        c.check('buttons','row.0')
        tap('PREVIEW')
        state('preview','PREVIEW',True,[x for x in all_ids if x!=10],art)
        c.shot('filter-playable')
        tap('RECORD')
        state('record','RECORD',True,[x for x in all_ids if x not in (9,10)],art)
        tap('unknown')
        c.do('press 256')
        state('strict','RECORD',False,allowed,art)
        c.shot('filter-recordable')
        tap('PREVIEW')
        state('strictPreview','PREVIEW',False,[1,9,*allowed[1:]],art)
        tap('OFF')
        state('restored','OFF',False,all_ids,art)
        assert counts()==initial
        ok('default off, clip included only in playable, no-grant hidden, unknown optional, unchanged song order and no extra requests or cover attempts')
        c.do('tap row.1','tap preview')
        c.check('preview','正在试听授权片段')
        time.sleep(.45)
        art=state('previewing','OFF',False,all_ids)
        tap('RECORD')
        state('hideSelected','RECORD',False,allowed,art)
        c.check('songs','selection=0')
        c.check('preview','正在试听授权片段')
        assert counts()==data['requests']['previewing']
        c.do('tap queue')
        c.check('songs','songs=12 .*selection=900009')
        assert 'filter' not in c.do('buttons')
        c.do('tap back')
        c.check('songs','songs=8 .*selection=0')
        c.do('tap stop')
        ok('hiding the selected clip leaves its playback and original twelve-song queue intact, including back navigation')
        c.do('field 0 900010','tap search')
        c.check('filtered',r'raw=1 rows=\[\]')
        c.check('buttons','unfilter')
        c.shot('filter-empty')
        before=counts()
        c.do('tap unfilter')
        c.check('songs','songs=1 .*selection=0')
        c.do('wait .45')
        assert counts()==before
        c.do('press 256')
        c.check('songs','songs=12')
        ok('single ineligible song has one-click show-all with no fetch, back restores complete search')
        tap('unknown')
        c.do('tap filter.RECORD')
        c.check('filtered',r'keep=true raw=12 rows=\[900001, 900025, 900007,')
        before=counts()
        c.do('tap row.1')
        c.check('songs','songs=9 .*selection=0')
        c.check('notice','不符合当前筛选条件')
        time.sleep(.7)
        state('resolved','RECORD',True,[1,7,*allowed[1:]])
        delta=Counter(counts())-Counter(before)
        assert delta=={'/api/v3/song/detail':1},delta
        ok('one manually selected unknown becomes denied and disappears, without probing the next row')
        c.do('tap tab.HOT')
        c.check('songs','songs=1')
        c.do('tap tab.PLAYLISTS')
        c.check('songs','playlists=1')
        assert 'filter' not in c.do('buttons')
        c.do('tap row.0')
        c.check('songs','songs=1')
        c.do('scale 4','wait .45','tap filter')
        c.check('buttons','filter.unknown')
        c.shot('filter-compact')
        c.do('tap filter.PREVIEW','close')
        prefs=json.loads((d/'config/cloudvinyl/client.json').read_text())
        assert prefs['songFilter']=='PREVIEW' and prefs['keepUnknown']
        c.do('shop')
        c.check('filtered','filtered=PREVIEW keep=true raw=1')
        c.do('tap settings','tap reset','tap reset','tap done')
        c.check('filtered','filtered=OFF keep=true raw=1')
        ok('playlist directory unaffected, playlist supports filtering, small GUI, stored preference and reset to disabled')
    data['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(data,indent=2,ensure_ascii=False)+'\n')

if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--prefix',required=True)
    run(parser.parse_args().prefix)
