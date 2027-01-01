"""Check the automatic settings on both sides of each JVM resource threshold."""
import argparse
import json
import os
import subprocess
import tempfile
from pathlib import Path

from acoustic_profiles import expected
from artifacts import JAR, ROOT
from qa import digest

DESKTOP = (
    (2, 8192, 'ECO'), (3, 1000, 'ECO'), (3, 1024, 'LOW'), (4, 2046, 'LOW'),
    (4, 2048, 'MEDIUM'), (8, 8192, 'MEDIUM'), (9, 4096, 'MEDIUM'), (10, 4094, 'MEDIUM'),
    (10, 4096, 'HIGH'), (15, 8192, 'HIGH'), (16, 8188, 'HIGH'), (16, 8192, 'ULTRA'),
    (24, 12288, 'ULTRA'),
)
MOBILE = (
    (2, 8192, 'ECO'), (3, 1534, 'ECO'), (3, 1536, 'LOW'), (4, 2304, 'LOW'), (7, 4096, 'LOW'),
    (8, 3070, 'LOW'), (8, 3072, 'MEDIUM'), (16, 8192, 'MEDIUM'), (24, 12288, 'MEDIUM'),
)
LIMITS = [(mobile, *row) for mobile, cases in ((False, DESKTOP), (True, MOBILE)) for row in cases]


def check(row, case):
    return (tuple(row[key] for key in ('androidMarker', 'processors', 'heapMiB', 'selected')) == case
            and row['parameters'] == list(expected(case[3]).values()))


def run(output):
    data = dict(sha256=digest(JAR), method='Fresh Java 25 JVMs. Override the CPU count and maximum heap. '
                'Force G1 for exact heap boundaries. POJAV_NATIVEDIR simulates the Android launcher. '
                'Compare all 32 values with the profile and select each manual preset before returning to AUTO.', cases=[])
    with tempfile.TemporaryDirectory() as target:
        source = ROOT / 'tools/dsp/VerifyAutomatic.java'
        subprocess.run(['javac', '-cp', JAR, '-d', target, source], check=True)
        for case in LIMITS:
            mobile, cores, heap, _ = case
            env = dict(os.environ)
            if mobile:
                env['POJAV_NATIVEDIR'] = target
            else:
                env.pop('POJAV_NATIVEDIR', None)
            command = ['java', '-ea', '-Xms32m', '-XX:+UseG1GC', f'-Xmx{heap}m', f'-XX:ActiveProcessorCount={cores}',
                       '-cp', target + os.pathsep + str(JAR), 'dev.limao.cloudvinyl.client.VerifyAutomatic']
            row = json.loads(subprocess.check_output(command, env=env, text=True).splitlines()[-1])
            assert check(row, case), (case, row)
            data['cases'].append(row)
    data['result'] = 'pass'
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(data, indent=2) + '\n', encoding='utf8')
    print('PASS', len(data['cases']), 'independently launched JVMs')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--output', type=Path, default=ROOT / '.work/auto-presets.json')
    run(parser.parse_args().output)
