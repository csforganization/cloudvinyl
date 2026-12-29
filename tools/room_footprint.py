"""Measure only the live array and direct-buffer payloads of the production room effect."""
import argparse, json, os, subprocess, tempfile
from path_bench import serialize
from qa import JAR, ROOT, SERVER_JAR, WORK, digest

def run(prefix,packaged):
    source=ROOT/'docs/evidence/quality.json' if packaged else WORK/(prefix+'quality.json')
    results=json.loads(source.read_text())
    assert results['sha256']==digest(JAR) and results['serverSha256']==digest(SERVER_JAR)
    assert results['result']=='pass'
    order=['outside','forest','cliff','wool','wood','stone','hall','cave','tunnel','dive']
    profiles=[serialize(results['samples'][k]['voices']['0']['room']) for k in order]
    WORK.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=WORK) as tmp:
        code=ROOT/'tools/dsp'
        subprocess.run(['javac','--release','25','-cp',JAR,'-d',tmp,code/'PathComparison.java',
                        code/'RoomFootprint.java'],check=True)
        output=subprocess.check_output(['java','--enable-native-access=ALL-UNNAMED','-Xmx128M',
            '-XX:MaxDirectMemorySize=32M','-cp',str(JAR)+os.pathsep+tmp,
            'dev.limao.cloudvinyl.client.RoomFootprint',*profiles])
    data=json.loads(output)
    data.update(sha256=digest(JAR),serverSha256=digest(SERVER_JAR),inputSha256=digest(source),order=order,
        method='Array element payload and direct buffer capacities reachable from seven RoomEffect objects. '
               'Identical noise and ten measured profiles, 14 PCM pages per profile. Each Java sample matched '
               'against the native output. Measure every 14 pages. Check both transition directions on the '
               'first and second page, then bypass. Excludes JVM overhead, dead objects pending GC, PCM pages, '
               'decoder, source data, native library and mixer.',result='pass')
    (WORK/(prefix+'footprint.json')).write_text(json.dumps(data,indent=2)+'\n')
    for row in data['runs']:
        print(row['rate'],row['checked'],'checked, 7-voice native working bytes',
              *(row[key]['total'] for key in ('nativeOpen','nativeWet','nativeSwitch')))

if __name__=='__main__':
    cli=argparse.ArgumentParser()
    cli.add_argument('--prefix',required=True)
    cli.add_argument('--packaged',action='store_true')
    o=cli.parse_args()
    run(o.prefix,o.packaged)
