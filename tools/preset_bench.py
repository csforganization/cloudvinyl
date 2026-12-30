"""Measure the bounded acoustic scene on identical synthetic paths, with an optional 1.0.4 control."""
import argparse
import json
import os
import platform
import statistics
import subprocess
import tempfile
from pathlib import Path
from zipfile import ZipFile

from qa import JAR, ROOT, WORK, digest

SOURCE = ROOT / 'tools/dsp/PresetBenchmark.java'
FLAGS = ['-Xmx192M', '-XX:ActiveProcessorCount=4']


def measure(folder, jar, modes, trial):
    with ZipFile(jar) as archive:
        meta = json.loads(archive.read('fabric.mod.json'))
        assert meta['id'] == 'cloudvinyl' and meta['environment'] == 'client'
        assert meta['depends']['minecraft'] == '26.2'
        configurable = 'dev/limao/cloudvinyl/client/AcousticSettings.class' in archive.namelist()
        if 'BASELINE' in modes:
            if meta['version'] != '1.0.4+mc26.2' or configurable:
                raise ValueError('Use a 1.0.4 client from the release, without the new settings')
        elif not configurable:
            raise ValueError('The current client must support acoustic quality presets')
    result = json.loads(subprocess.check_output([
        'java', *FLAGS, '-Dbenchmark.trial='+str(trial), '-cp', str(jar)+os.pathsep+folder,
        'dev.limao.cloudvinyl.client.PresetBenchmark', *modes]))
    result['version'] = meta['version']
    rows = result['rows']
    assert len(rows) == 12*len(modes)
    assert result['warmupTicks'] == len(rows)*result['warmup']*result['ticksPerPass']
    assert len({(r['place'], r['voices'], r['moving'], r['mode']) for r in rows}) == len(rows)
    for r in rows:
        assert r['mode'] in modes and 0 < r['meanReads'] <= r['maxReads'] <= 2048
        assert len(r['cpuNs']) == result['passes'] and min(r['cpuNs']) > 0
        median = statistics.median(r['cpuNs'])/(1000*result['ticksPerPass'])
        assert abs(median-r['cpuUsPerTick']) < .000051
    return result


def combine(trials):
    """Keep every raw pass. Require identical work and use one median per JVM."""
    rows = [trial.pop('rows') for trial in trials]
    assert all(t == trials[0] for t in trials)
    summary = dict(trials[0], processes=len(trials), rows=[])
    for group in zip(*rows, strict=True):
        raw = [r.pop('cpuNs') for r in group]
        times = [r.pop('cpuUsPerTick') for r in group]
        assert all(r == group[0] for r in group), group
        row = dict(group[0], cpuNsByProcess=raw, cpuUsByProcess=times,
                   cpuUsPerTick=round(statistics.median(times), 5))
        summary['rows'].append(row)
        if row['moving'] and row['voices'] == 7:
            print(row['place'], row['mode'], row['cpuUsPerTick'], 'CPU us/tick,', row['meanReads'], 'reads')
    return summary


def run(client, baseline, output, repeats=4):
    if repeats < 1:
        raise ValueError('At least one trial required')
    data = dict(sha256=digest(client), benchmarkSha256=digest(SOURCE), driverSha256=digest(Path(__file__)),
                system=platform.system()+' '+platform.machine(), jvm=FLAGS, order=[],
                method='Per-thread CPU time in independent JVMs. Fixed 20 TPS, 65% reverb, '
                       'stone floor, a 14-block courtyard with 12-block walls, or a roofed partition '
                       'with a side aperture that switches every 40 ticks in the moving run. '
                       'Identical path spanning seven blocks. Time limit disabled, block limit retained. '
                       'No Minecraft chunk access, rendering, PCM or OpenAL. Equal warmup ticks and '
                       'seeded shuffle per pass. Median across processes of the median pass mean. '
                       'Read counts and work are repeated identically in every process.')
    series = []
    if baseline:
        data['baselineSha256'] = digest(baseline)
        series.append(('baseline', baseline, ['LIGHT', 'BASELINE']))
    series.append(('current', client, ['LIGHT', 'ECO', 'LOW', 'MEDIUM', 'HIGH', 'ULTRA']))
    trials = {key: [] for key, _, _ in series}
    WORK.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=WORK) as tmp:
        subprocess.run(['javac', '--release', '25', '-cp', client, '-d', tmp, SOURCE], check=True)
        for i in range(repeats):
            for key, jar, modes in (reversed(series) if i % 2 else series):
                print('Trial', i+1, 'of', repeats, key, flush=True)
                trials[key].append(measure(tmp, jar, modes, i))
                data['order'].append(key)
    for key, group in trials.items():
        data[key] = combine(group)
    if baseline:
        def light(test):
            return [(r['place'], r['voices'], r['moving'], r['meanReads'], r['maxReads'])
                    for r in test['rows'] if r['mode'] == 'LIGHT']
        assert light(data['current']) == light(data['baseline'])
        assert data['baseline']['warmupTicks'] == data['current']['warmupTicks']
    data['result'] = 'pass'
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(data, indent=2)+'\n')
    print('PASS', output.name)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--client', type=Path, default=JAR)
    parser.add_argument('--baseline', type=Path, help='Local unmodified 1.0.4 client JAR')
    parser.add_argument('--repeats', type=int, default=4, help='Independent JVMs per version')
    parser.add_argument('--output', type=Path, default=WORK/'preset-bench.json')
    args = parser.parse_args()
    run(args.client, args.baseline, args.output, args.repeats)
