"""Exercise old configs, overrides, resets and relaunches with two launcher environments."""
import argparse, json, os, platform
from acoustic_profiles import expected
from qa import JAR, ROOT, WORK, Instance, digest, fresh

def run(prefix):
    verify=json.loads((ROOT/'docs/examples/client.defaults.json').read_text())
    result=dict(sha256=digest(JAR),host=platform.system()+' '+platform.machine(),
                method='Actual desktop clients. Android launcher marker simulated through POJAV_NATIVEDIR.',
                runs={})
    for name,phone in [('desktop',False),('pojav',True)]:
        log=result['runs'][name]={}
        # Match a pre-path-tracing profile. Prove that reading it does not reset other settings.
        old=dict(previewVolume=0.41,covers=False,reverbStrength=0.49,nativeAcceleration=False)
        for step in ('fresh','migrate','reopen'):
            instance=prefix+name+step
            d=fresh(instance)
            cfg=d/'config/cloudvinyl/client.json'
            cfg.parent.mkdir(parents=True)
            if step!='fresh':
                cfg.write_text(json.dumps(old if step=='migrate' else log['saved']))
            if phone:os.environ['POJAV_NATIVEDIR']=str(d/'launcher-placeholder')
            else:os.environ.pop('POJAV_NATIVEDIR',None)
            with Instance(instance,'client','--fixture','--stage','smoke','--menu','20.0.5').ready() as c:
                def read():
                    state=json.loads(c.do('details').split('details=')[1].splitlines()[0])
                    return {k:state[k] for k in ('pathTracing','nativeAcceleration','enabled','strength')}
                state=log[step]=read()
                assert state['pathTracing']==(step!='reopen') and state['enabled']
                assert state['strength']==(.65 if step=='fresh' else .49)
                assert state['nativeAcceleration']==(step=='fresh')
                recommendation='LOW' if phone else 'MEDIUM'
                if step!='reopen':
                    c.check('acoustics','auto=true quality='+recommendation)
                else:
                    c.check('acoustics',r'auto=false quality=null values=\[12, 8, 24, 65, 100, 100, 100, 99, 8,')
                c.do('menu','wait .4')
                if step=='fresh':
                    c.shot('default-path-tracing')
                    c.do('tap done')
                    assert json.loads(cfg.read_text())['acoustics']==verify['acoustics']
                elif step=='migrate':
                    c.do('tap pathTracing','wait .35','tap acousticSettings','tap quality.ECO',
                         'tap decay.less','scrub bar.bounces 1','tap section.EDGES','scrub bar.bends 1',
                         'tap section.RETURNS','tap pathLength.more','tap section.REVERB','tap tailTone.less',
                         'tap return','tap done')
                    saved=log['saved']=json.loads(cfg.read_text())
                    assert not saved['pathTracing'] and old.items()<=saved.items()
                    assert saved['acoustics']==dict(preset='CUSTOM',**expected('ECO',bounces=8,decay=99,
                                                     bends=8,pathLength=49,tailTone=99))
                    assert saved['beamShader']==(not phone)
                else:
                    c.do('tap acousticSettings','tap return')
                    assert json.loads(cfg.read_text())==log['saved']
                    c.do('tap acousticSettings','tap quality.ULTRA','tap return','tap done')
                    c.check('acoustics','auto=false quality=ULTRA')
                    stored=json.loads(cfg.read_text())['acoustics']
                    assert stored['preset']=='ULTRA' and stored['custom']['decay']==99
                    c.do('menu','wait .3','tap acousticSettings','tap quality.CUSTOM','tap return')
                    assert json.loads(cfg.read_text())==log['saved']
                    c.do('tap reset','wait .3','tap reset','wait .4','tap done')
                    defaults=log['reset']=json.loads(cfg.read_text())
                    assert defaults==dict(verify,beamShader=not phone)
                    assert read()['pathTracing']
                    c.check('acoustics','auto=true quality='+recommendation)
                assert 'CV_TEST HTTP ' not in c.read()
            print('PASS',name,step)
    result['result']='pass'
    (WORK/(prefix+'platforms.json')).write_text(json.dumps(result,indent=2)+'\n')

if __name__=='__main__':
    ap=argparse.ArgumentParser()
    ap.add_argument('--prefix',required=True)
    run(ap.parse_args().prefix)
