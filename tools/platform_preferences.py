"""Exercise old configs, overrides, resets and relaunches with two launcher environments."""
import argparse, json, os, platform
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
        for step in ('migrate','reopen'):
            instance=prefix+name+step
            d=fresh(instance)
            cfg=d/'config/cloudvinyl/client.json'
            cfg.parent.mkdir(parents=True)
            cfg.write_text(json.dumps(old if step=='migrate' else log['saved']))
            if phone:os.environ['POJAV_NATIVEDIR']=str(d/'launcher-placeholder')
            with Instance(instance,'client','--fixture','--stage','smoke','--menu','20.0.5').ready() as c:
                def read():
                    state=json.loads(c.do('details').split('details=')[1].splitlines()[0])
                    return {k:state[k] for k in ('pathTracing','nativeAcceleration','enabled','strength')}
                state=log[step]=read()
                assert state['pathTracing']==(phone if step=='reopen' else not phone)
                assert state['strength']==.49 and state['enabled'] and not state['nativeAcceleration']
                c.do('menu','wait .4')
                if step=='migrate':
                    c.do('tap pathTracing','wait .35','tap done')
                    saved=log['saved']=json.loads(cfg.read_text())
                    assert saved['pathTracing']==phone and old.items()<=saved.items()
                else:
                    c.do('tap reset','wait .3','tap reset','wait .4','tap done')
                    defaults=log['reset']=json.loads(cfg.read_text())
                    assert defaults==dict(verify,pathTracing=not phone)
                assert 'CV_TEST HTTP ' not in c.read()
            print('PASS',name,step)
    result['result']='pass'
    (WORK/(prefix+'platforms.json')).write_text(json.dumps(result,indent=2)+'\n')

if __name__=='__main__':
    ap=argparse.ArgumentParser()
    ap.add_argument('--prefix',required=True)
    run(ap.parse_args().prefix)
