"""Run eight Fabric GameTest servers, check the minimum and exercise up to 32 client setups."""
import argparse, concurrent.futures, itertools, json, re, subprocess, sys
from xml.etree import ElementTree as ET
from qa import ROOT,WORK,JAR,SERVER_JAR,Instance,digest,fresh

loaders=['0.19.3','0.19.4','0.19.5','0.20.1']
apis=['0.154.0','0.161.2']
menus=['','20.0.0','20.0.4','20.0.5']
QUICK=tuple((loaders[i],apis[i//2],menus[i]) for i in range(4))
COMPACT=('0.19.5','0.161.2','20.0.4')

def selected_rows(report):
    """Use exactly the same combinations and order as the short client run."""
    rows=report['runs']
    indexed={(r['loader'],r['api'],r['modmenu'] or ''):r for r in rows if r['result']=='pass'}
    assert len(indexed)==len(rows) and set(indexed)==set(itertools.product(loaders,apis,menus))
    return [indexed[combo] for combo in QUICK]

def server(versions):
    loader,api=versions
    name=options.prefix+'g'+loader.replace('.','')+'a'+api.replace('.','')
    d=fresh(name)
    log=WORK/(name+'.log')
    with log.open('w') as f:
        result=subprocess.run([sys.executable,'tools/launch.py','game',name,'--loader',loader,'--api',api],
                cwd=ROOT,stdout=f,stderr=subprocess.STDOUT,timeout=200)
    text=log.read_text(errors='replace')
    assert digest(d/'mods'/SERVER_JAR.name)==digest(SERVER_JAR) and not (d/'mods'/JAR.name).exists()
    row={'loader':loader,'api':api,'instance':name}
    if loader=='0.19.2':
        assert result.returncode!=0 and 'cloudvinyl' in text and 'requires version 0.19.3 or later' in text,text[-1300:]
        row.update(result='expected rejection')
    else:
        assert result.returncode==0 and 'All 38 required tests passed' in text and 'fabric-api '+api in text,text[-1800:]
        tree=ET.parse(d/'report.xml')
        cases=tree.findall('.//testcase')
        own=[c for c in cases if c.attrib['name'].startswith('cloudvinyl_test:')]
        assert len(own)==37 and len(cases)==38 and all(len(c)==0 for c in cases)
        row.update(result='pass',cloudvinyl=len(own),total=len(cases))
    print(row,flush=True)
    return row

def client(test):
    i,(loader,api,menu)=test
    compact=(loader,api,menu)==COMPACT
    name=options.prefix+'menu'+str(i)
    d=fresh(name)
    extra=['--menu',menu] if menu else []
    if compact:extra+=['--height','960']
    with Instance(name,'client','--loader',loader,'--api',api,'--fixture','--stage','smoke',*extra) as c:
        c.ready()
        c.do('mouse 12 12','key','keys')
        c.shot('keys')
        c.do('close','menu')
        c.check('screen','SettingsScreen')
        c.shot('settings')
        c.do('close','shop')
        c.check('songs',r'songs=12 .*access=FULL')
        if compact:
            c.do('scale 4')
            c.check('screen','size=320x240')
            c.shot('compact')
            c.do('scale 2')
        c.shot('shop')
        c.do('tap preview')
        c.check('screen','playing=true buffer=false')
        c.do('scrub bar.progress 0.48')
        c.check('screen',r'elapsed=[6789]\d{4} playing=true buffer=false')
        c.do('tap preview')
        c.check('screen','playing=false')
        log=c.read()
        if menu: assert 'PASS Mod Menu entry point' in log and 'modmenu '+menu in log
        else: assert ' - modmenu ' not in log and 'PASS Mod Menu entry point' not in log
        assert '云胶唱片 / 打开 OP 管理面板' in log
        assert 'fabric-api '+api in log and 'Fabric Loader '+loader in log
    row={'loader':loader,'api':api,'modmenu':menu or None,'instance':name,'result':'pass'}
    print(row,flush=True)
    return row

if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('kind',choices=['servers','clients','all'])
    parser.add_argument('--prefix',required=True,help='unused prefix in .work')
    parser.add_argument('--jobs',type=int,default=1)
    parser.add_argument('--full',action='store_true',help='all 4 loaders × 2 APIs × 4 menu configurations')
    options=parser.parse_args()
    def run(which,fn,jobs,tasks):
        with concurrent.futures.ThreadPoolExecutor(max_workers=jobs) as pool:
            rows=list(pool.map(fn,tasks))
        (WORK/(options.prefix+'-'+which+'.json')).write_text(json.dumps(
            {'sha256':digest(JAR),'serverSha256':digest(SERVER_JAR),'runs':rows},indent=2)+'\n')
    if options.kind!='clients':
        run('servers',server,options.jobs,[*itertools.product(loaders,apis),('0.19.2',apis[0])])
    if options.kind!='servers':
        clients=itertools.product(loaders,apis,menus) if options.full else QUICK
        run('clients',client,options.jobs,enumerate(clients))
