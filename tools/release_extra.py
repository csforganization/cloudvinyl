"""Collect and verify 1.0.4 music, station, rendering and native test results."""
import argparse
import json
from pathlib import Path
from shutil import copyfile
from artifacts import ROOT, VERSION, JAR, SERVER_JAR, PROBE
from build_native import LIBS, TARGETS, filename, digest

EXTRA = ROOT / 'docs/evidence/release'
CORE = ('music', 'fragmented', 'settings', 'unseal', 'roomwalk')
NATIVE = ('native-arm64-trace.json', 'native-rebuild.json')
VULKAN = 'nvidia-spotlights-104.json'
GL = 'opengl-spotlights-104.json'
RUNS = {
    VULKAN: {'fnvaanchor', 'fnvmmounts', 'fnvbstagebench', 'fnvccourt', 'fnvfstage',
             'fnvhpool', 'fnvlclouds', 'fnvooptics', 'fnvscourt', 'fnvtpool'},
    GL: {'fglcourt', 'fglanchor', 'fglrmounts'},
}


def require(ok, label):
    if not ok:
        raise ValueError(label)


def collect(work, prefix, extra):
    EXTRA.mkdir(exist_ok=True, parents=True)
    for key in CORE:
        copyfile(work / (prefix + key + '.json'), EXTRA / (key + '.json'))
    copyfile(extra / 'fdirvroomwalk.json', EXTRA / 'roomwalk-hrtf.json')
    copyfile(extra / 'fbeat2beat.json', EXTRA / 'beat.json')
    for key in NATIVE:
        copyfile(extra / 'native' / key, EXTRA / key)
    for name, runs in RUNS.items():
        copyfile(extra / name, EXTRA / name)
        for stem in runs:
            folder = extra / 'opengl-supplement' if stem in ('fglanchor', 'fglrmounts') else extra
            copyfile(folder / (stem + '.json'), EXTRA / (stem + '.json'))


def check(probe):
    from room_walk import validate
    client, server = digest(JAR), digest(SERVER_JAR)
    files = {p.name: json.loads(p.read_text(encoding='utf8')) for p in EXTRA.glob('*.json')}
    names = {k + '.json' for k in CORE} | set(NATIVE) | {'roomwalk-hrtf.json', 'beat.json'} | set(RUNS)
    names.update(k + '.json' for runs in RUNS.values() for k in runs)
    require(names == set(files), 'Extra test files ' + str(names ^ set(files)))
    for name, r in files.items():
        if name in NATIVE:
            require(r['version'] == VERSION and r['jarSha256'] == client and r['result'] == 'pass', name)
        else:
            require(r['sha256'] == client and r['serverSha256'] == server and
                    r.get('testSha256', r.get('probe')) == probe, 'Release test inputs ' + name)
    music = files['music.json']
    require(len(music['checks']) == 8 and music['requests'] == ['/signal.mp3'] * 2 and
            all(any(c.startswith(t + ': exact 19-digit ID') for c in music['checks'])
                for t in ('file', 'direct')), 'Music source and policy checks')
    fragmented = files['fragmented.json']
    require(fragmented['format'] == 'M4A' and fragmented['durationMs'] == 12032 and
            len(fragmented['checks']) == 2, 'Complete and truncated M4A')
    unseal = files['unseal.json']
    require(len(unseal['checks']) == 4 and len(unseal['jobs']) == 3 and
            all(300 <= n <= 600 for n in unseal['jobs']), 'Unsealing times')
    screen = files['settings.json']
    require(len(screen['checks']) == 4 and len(screen['cases']) == 8 and
            {c['screen'] for c in screen['cases']} ==
            {mode+'-'+size for mode in ('online','offline')
             for size in ('640x480','427x320','427x300','320x240')}, 'Playback settings layouts')
    for key, directional in (('roomwalk.json', False), ('roomwalk-hrtf.json', True)):
        r = files[key]
        require(r['directional'] is directional and not r['baseline'], key)
        validate(r)
    beat = files['beat.json']
    require(beat['result'] == 'pass' and [w['offsetMs'] for w in beat['windows']] == [0, -100, 100, 0]
            and beat['start']['cursor'] == beat['finish']['cursor'] and
            beat['requests']['/signal/900001'] == 1, 'Continuous stage offset test')
    for key in ('medianCompressionMs', 'medianLightMs', 'medianSampledCameraLowMs'):
        row = beat[key]
        require(abs(row['baseline']) < 90 and abs(row['resetDifference']) < 50
                and abs(row['earlyShift']+100) < 40 and abs(row['lateShift']-100) < 40, key)
    rebuild = files['native-rebuild.json']
    require(set(rebuild['checks']) == set(TARGETS) and rebuild['identicalLibraries'] == 8, 'Native targets')
    for path, sha in rebuild['inputsSha256'].items():
        require(path in ('client/src/main/native/reverb.c', 'tools/build_native.py',
                         'client/src/main/java/dev/limao/cloudvinyl/client/NativeBinaries.java') and
                digest(ROOT / path) == sha, 'Native input ' + path)
    for key, row in rebuild['checks'].items():
        require(row['jarEntrySha256'] == row['rebuiltSha256'] == row['resourceSha256'] ==
                digest(LIBS / filename(key)) and row['bytesIdentical'] and row['registryHashPresent'], key)
    trace = files['native-arm64-trace.json']['checks']
    require(set(trace) == {'android-arm64', 'linux-arm64'}, 'ARM64 coverage')
    for key, row in trace.items():
        require(row['librarySha256'] == digest(LIBS / filename(key)) and
                row['matchingSamples'] == 65536 and row['neonFmul4sOffsets'], 'NEON ' + key)
    for name, expected in RUNS.items():
        summary = files[name]
        runs = summary['runs']
        require(summary['version'] == VERSION and set(runs) == {k+'.json' for k in expected}, name)
        require(sum(r['screenshots'] for r in runs.values()) == summary['totalScreenshots'] ==
                (528 if name == VULKAN else 319), 'Frame count ' + name)
        for key, r in runs.items():
            require(digest(EXTRA/key) == r['jsonSha256'] and files[key]['backend']['api'] ==
                    r['backend']['api'] == ('Vulkan' if name == VULKAN else 'OpenGL'), key)
            if 'alignment' in r:
                require(r['alignment']['detached'] == 0, 'Beam anchor ' + key)
            if 'surface' in r:
                s = r['surface']
                require(s['cases'] == 18 and s['flatEdgesOver9'] == s['outsideLossOver9'] == 0, key)
    require(files[GL]['officiallyPassedScreenshots'] == 54 and
            files[GL]['offlineSupplementScreenshots'] == 265, 'OpenGL evidence scope')
    print('Verified', len(files), 'additional test reports, including offline observations')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--work', type=Path, default=ROOT/'.work')
    parser.add_argument('--prefix', default='fcore')
    parser.add_argument('--extra', type=Path, required=True)
    args = parser.parse_args()
    collect(args.work, args.prefix, args.extra)
    check(digest(PROBE))
