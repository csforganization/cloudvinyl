"""Exercise the real scaled browser, popups and keyboard transport with loopback fixtures."""
import argparse
import json
import re

from artifacts import PROBE
from qa import Instance, JAR, WORK, digest, fresh
from settings_layout import bounds


def run(prefix,wide=False):
    name=prefix+'librarylayout'
    result=dict(sha256=digest(JAR),testSha256=digest(PROBE),cases=[],checks=[])

    def passed(message):
        result['checks'].append(message)
        print('PASS',message,flush=True)

    sizes=[(1920,1080,[3]),(1366,768,[3]),(1280,960,[2,3,4]),(1280,900,[3])]
    if wide:
        sizes.append((2560,1440,[3]))
    for pixels,height,scales in sizes:
        root=fresh(name+str(height))
        with Instance(root.name,'client','--fixture','--stage','duo',
                      '--width',str(pixels),'--height',str(height)).ready() as c:
            c.do('focus','wait .4','shop','mouse 2 2')
            c.check('songs','songs=12 .*selection=900001')
            for scale in scales:
                w,h=(pixels+scale-1)//scale,(height+scale-1)//scale
                key=f'{w}x{h}'
                c.do(f'scale {scale}','mouse 2 2','wait .35')
                c.check('buttons',r'\brow\.0\b')
                rects=bounds(c,w,h)
                assert {'settings','policy','search','like.0','more.0','cover','playSelected',
                        'favorite','filter','bar.scroll','bar.volume','preview'}<=rects.keys()
                rows=sum(k.startswith('row.') for k in rects)
                expected={'640x360':7,'456x256':5,'640x480':7,'427x320':6,'427x300':6,'320x240':4,'854x480':8}
                assert rows==expected[key] and 23<=rects['row.0'][3]<=32,(key,rows,rects)
                assert rects['playSelected'][3]>=19 and rects['search'][3]>=20
                if w>=640:
                    # Keep the game visible on all sides when the panel has room for seven or more songs.
                    assert rects['tab.HOT'][0]>=30 and rects['close'][1]>=24,(key,rects)
                    assert rects['bar.volume'][1]+rects['bar.volume'][3]<=h-20,(key,rects)
                c.shot('library-'+key)
                c.do('tap filter')
                c.check('buttons',r'filter\.OFF')
                popup=bounds(c,w,h)
                assert set(popup)=={'filter.OFF','filter.PREVIEW','filter.RECORD','filter.unknown'}
                # The whole dropdown, including its heading, fits below the toolbar in the song column.
                shelf=max(x+width for k,(x,y,width,height) in rects.items() if k.startswith('tab.'))
                x,y,width,step=popup['filter.OFF']
                assert x>=shelf and x+width<rects['playSelected'][0],(key,popup)
                assert y-step>=sum(rects['filter'][1::2]),(key,popup)
                c.shot('filter-'+key)
                case=dict(screen=key,scale=scale,rows=rows,rects=rects,filter=popup,
                          images={t:digest(root/'screenshots'/f'{t}-{key}.png') for t in ('library','filter')})

                # The popup owns arrows and Tab. No keyboard input may reach the search field underneath.
                c.do('press 264','press 264','press 257')
                c.check('filtered','filtered=PREVIEW')
                c.do('tap filter','press 258','press 257')
                c.check('filtered','filtered=OFF')
                c.check('buttons',r'\brow\.0\b')
                c.do('press 299 1')  # Shift+F10 opens the selected song's menu.
                c.check('buttons',r'menu\.play')
                case['menu']=bounds(c,w,h)
                assert set(case['menu'])=={'menu.play','menu.like','menu.copy'}
                # "Next up" is unavailable until the first preview. Down must skip that option.
                c.do('press 264','press 257')
                c.check('local',r'likes=\[900001\]')
                c.do('press 54 2')  # Ctrl+6
                c.check('ui','page=FAVORITES')
                c.do('press 70 2','type 900001','press 264')
                c.check('fieldvalue 0','field=900001 focused=false')
                c.check('songs','songs=1 .*selection=900001')
                c.do('press 68 2')
                c.check('local',r'likes=\[\]')
                c.do('press 49 2')
                c.check('ui','page=HOT start=0 cursor=0')
                x,y,_,_=rects['row.0']
                c.do(f'scroll {x} {y} -0.25')
                c.check('ui','page=HOT start=0 cursor=0')
                c.do(f'scroll {x} {y} -0.75')
                c.check('ui',f'page=HOT start={max(1,rows//3)} cursor=0')
                c.do('scrub bar.scroll 1','press 264')
                c.check('ui',f'page=HOT start={12-rows} cursor={12-rows} ')
                # An unsubmitted search with the caret in the middle must survive a settings round-trip.
                c.do('press 70 2','type 松航','press 263','tap settings')
                c.check('screen','SettingsScreen')
                c.do('tap done')
                c.check('screen','ShopScreen')
                c.check('fieldvalue 0','field=松航 focused=true')
                c.do('type 林夜')
                c.check('fieldvalue 0','field=松林夜航 focused=true')
                c.check('ui',f'page=HOT start={12-rows} cursor={12-rows} ')
                c.do('tap clear','press 256','press 268','press 82 2')  # Esc, Home, Ctrl+R
                c.check('songs','songs=12 .*selection=900001')
                c.check('buttons',r'\brow\.0\b')
                assert 'CV_TEST HTTP /signal/' not in c.read()
                result['cases'].append(case)
                passed(f'{key} at {scale}x, {rows} rows, disjoint controls, popup focus, keyboard favorites, draft caret and scroll after return')

            if pixels==1920:
                c.do('tap preview')
                c.check('screen','playing=true buffer=false',timeout=10)
                c.do('wait .45','press 32')
                c.check('preview','已暂停')
                playing=bounds(c,w,h)
                assert {'bar.progress','bar.volume','queue','locate','stop','enqueue.3'}<=playing.keys()
                c.shot('transport-'+key)
                c.do('tap enqueue.3')
                c.check('songs','songs=12 .*selection=900001')
                c.check('preview','已暂停')
                c.do('tap queue')
                c.check('filtered',r'rows=\[900001, 900004, 900002, 900003,')
                c.do('tap back')
                c.check('ui','page=HOT start=0 cursor=0')
                c.do('press 258 1','press 263')  # Shift+Tab to volume, then left.
                volume=float(re.search(r'volume=([0-9.]+)',c.do('preview'))[1])
                assert abs(volume-.60)<.001,volume
                c.do('press 262','press 258 1','press 258 1')  # Volume -> mute -> progress.
                def elapsed():
                    return int(re.search(r'elapsed=(\d+)',c.do('screen'))[1])
                before=elapsed()
                c.do('press 262')
                after=elapsed()
                assert abs(after-before-5000)<=2,(before,after)
                c.check('preview','已暂停')
                c.do('press 256','press 32 2')
                c.check('preview','已停止试听')
                result['transport']=dict(rects=playing,volume=volume,delta=after-before)
                passed('3x one-click next up, preserved selection and pause, keyboard volume, seek and stop')
    result['result']='pass'
    (WORK/(name+'.json')).write_text(json.dumps(result,indent=2,ensure_ascii=False)+'\n')


if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--prefix',required=True)
    parser.add_argument('--wide',action='store_true',help='Also capture a 2560×1440 window at 3× GUI scale')
    args=parser.parse_args()
    run(args.prefix,args.wide)
