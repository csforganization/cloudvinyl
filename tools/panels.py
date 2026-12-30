"""Capture in-game UI. The metadata run only reads public catalogue entries and cover art."""
from qa import *
import argparse,json
parser=argparse.ArgumentParser()
parser.add_argument('mode',choices=['pack','metadata'])
parser.add_argument('--prefix',required=True)
opts=parser.parse_args()
name=opts.prefix+opts.mode
d=fresh(name)
pack=opts.mode=='pack'
extra=['--pack'] if pack else ['--loader','0.19.3','--api','0.154.0']
data={'instance':name,'sha256':digest(JAR)}
with Instance(name,'client','--fixture','--stage','smoke' if pack else 'metadata',*extra) as c:
    c.ready()
    if pack:
        c.continue_pack_announcements()
    c.do('mouse 10 10','key')
    if pack:
        data['mods']=len(list((d/'mods').glob('*.jar')))-2
        c.do('menu')
        c.check('screen','SettingsScreen')
        c.shot('pack-settings')
        c.do('close','shop')
        c.check('songs',r'songs=12 .*access=FULL')
        c.shot('pack-shop')
        c.do('tab PLAYLISTS')
        c.check('songs','playlists=7')
        c.shot('pack-lists')
        c.do('tab HOT')
        c.check('songs','selection=900001')
        # On a heavily modded client the next tick can run before the first new frame.
        c.check('buttons',r'\bpreview\b')
        c.do('tap preview')
        c.check('screen','playing=true buffer=false')
        c.check('buttons',r'bar\.progress')
        c.do('scrub bar.progress 0.42')
        c.check('screen',r'elapsed=[67]\d{4} playing=true buffer=false')
        c.shot('pack-preview')
        c.do('tap preview')
        c.check('screen','playing=false')
        assert 'PASS Mod Menu entry point' in c.read()
    else:
        def check_page(page,lists=False):
            msg=c.check('songs',r'playlists=[1-9]' if lists else r'songs=[1-9]',timeout=24)
            data[page]=int(re.search(('playlists' if lists else 'songs')+r'=(\d+)',msg)[1])
            c.shot(page,2.3)
            return re.search(r'selection=(\d+)',msg)[1]
        c.do('shop')
        sample=check_page('hot')
        c.do('tab NEW')
        check_page('new')
        c.do('tab RISING')
        check_page('rising')
        c.do('tab PLAYLISTS')
        check_page('lists',True)
        c.do('tap row.0')
        check_page('detail')
        for label,query in [('query','流星'),('id',sample),('link','https://music.163.com/#/song?id='+sample)]:
            c.do('field 0 '+query,'tap search')
            selected=check_page(label)
            if label!='query':assert sample==selected
        c.check('screen','playing=false')
data['result']='pass'
(WORK/(name+'.json')).write_text(json.dumps(data,indent=2)+'\n')
print(data)
