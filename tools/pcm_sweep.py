"""Compare the shipped native reverb with Java during live acoustic profile changes."""
import argparse
import json
import os
import subprocess
from tempfile import TemporaryDirectory

from qa import ROOT, JAR, WORK, digest


def run(prefix):
    source = ROOT/'tools/dsp/TuningSweep.java'
    WORK.mkdir(exist_ok=True)
    with TemporaryDirectory(dir=WORK) as build:
        subprocess.run(['javac', '--release', '25', '-cp', JAR, '-d', build, source], check=True)
        cp = os.pathsep.join((build, str(JAR)))
        output = subprocess.check_output(['java', '--enable-native-access=ALL-UNNAMED',
                                          '-Xmx192M', '-cp', cp, 'dev.limao.cloudvinyl.client.TuningSweep'])
    report = json.loads(output)
    report.update(sha256=digest(JAR), benchmarkSha256=digest(source))
    assert report['result'] == 'pass' and report['pcmFramesCompared'] > 0
    (WORK/(prefix+'pcm.json')).write_text(json.dumps(report, indent=2)+'\n')
    print(report)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--prefix', required=True)
    run(parser.parse_args().prefix)
