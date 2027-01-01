"""Collect and verify music, station, rendering and native test results."""
import argparse
import json
from pathlib import Path
from shutil import copyfile
from artifacts import ROOT, VERSION, JAR, SERVER_JAR, PROBE
from build_native import LIBS, TARGETS, filename, digest

EXTRA = ROOT / 'docs/evidence/release'
CORE = ('music', 'fragmented', 'settings', 'unseal', 'roomwalk')
NATIVE = ('native-arm64-trace.json', 'native-rebuild.json')
VULKAN = 'nvidia-spotlights-105.json'
GL = 'opengl-spotlights-105.json'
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
    copyfile(work / (prefix + 'vroomwalk.json'), EXTRA / 'roomwalk-hrtf.json')
    copyfile(work / (prefix + 'beat.json'), EXTRA / 'beat.json')
    for key in NATIVE:
        copyfile(extra / 'native' / key, EXTRA / key)
    for name, runs in RUNS.items():
        copyfile(extra / name, EXTRA / name)
        for stem in runs:
            copyfile(extra / (stem + '.json'), EXTRA / (stem + '.json'))


def frame_count(key, raw):
    """Reconcile each capture with the complete set of measured cases.

    A sprint stops at a fixed distance. Frame counts depend on the renderer.
    Verify every lane and movement constraint before counting its frames.
    """
    if key.endswith(('anchor.json', 'mounts.json')):
        series, checks = raw['series'], raw['checks']
        require(set(series) == set(checks) and raw['requests']['/signal/900001'] == 1, key)
        if key.endswith('anchor.json'):
            from stage_anchor import CASES, SPRINT, LANES, validate
            require(not raw['baseline'] and set(series) == set(CASES) | set(SPRINT), key)
            require(all(len(series[k]) == 36 for k in CASES), key)
            for case in SPRINT:
                require({int(f['file'].split('-')[1]) for f in series[case]} == set(range(len(LANES))), case)
            validate(raw)
        else:
            require(set(series) == {'south', 'west', 'up', 'down'}, key)
            for case, c in checks.items():
                require(len(series[case]) == 30 and c['travel'] > 10 and c['cameraRange'] > .15
                        and c['heightRange'] > .35 and c['lensRangeX'] > 300
                        and min(c['left']['frames'], c['right']['frames']) >= 2, case)
        require(all(len(series[k]) == c['frames'] and c['detached'] == 0 for k, c in checks.items()), key)
        frames = [frame for rows in series.values() for frame in rows]
        require(len({f['file'] for f in frames}) == len(frames) and all(f['gapPx'] <= 20 for f in frames),
                'Beam anchor ' + key)
        return len(frames)
    if key.endswith('court.json'):
        from stage_court import verify
        require(len(raw['measurements']) == 18 and len(raw['frames']) == 54, key)
        for case, measurement in raw['measurements'].items():
            verify(case, measurement)
        return len(raw['frames'])
    if key.endswith('stage.json'):
        require(len(raw['checks']) == 11 and len(raw['hud']) >= 8, key)
        return 32 + len(raw['hud'])
    if key.endswith('pool.json'):
        from stage_transparency import verify
        require(len(raw['views']) == 10, key)
        verify(dict(checks=[], views=raw['views']))
        return 3 * len(raw['views'])
    if key.endswith('stagebench.json'):
        require(len(raw['runs']) == 24 and all(r['lamps'] == 64 and r['frames'] == 240 for r in raw['runs']), key)
        return 0
    if key.endswith('clouds.json'):
        from stage_clouds import validate
        require(not raw['expectAttenuation'], key)
        validate(raw)
        return 9
    if key.endswith('optics.json'):
        require(len(raw['checks']) == 6 and len(raw['render']) == 5
                and all(len(m['samples']) == 14 for m in raw['render'].values()), key)
        return 19
    raise ValueError('Unknown graphics run ' + key)


def check_settings(screen):
    require(len(screen['checks']) == 8 and len(screen['cases']) == 8 and
            {c['screen'] for c in screen['cases']} ==
            {mode+'-'+size for mode in ('online','offline')
             for size in ('640x480','427x320','427x300','320x240')}, 'Playback settings layouts')
    require(len(screen['additional']) == 4 and {c['screen'] for c in screen['additional']} ==
            {mode+'-'+size for mode in ('online','offline') for size in ('640x360','455x256')},
            'Three-times GUI scale with and without a connection')
    from acoustic_profiles import FROZEN_105, SECTIONS
    for case in screen['cases'] + screen['additional']:
        if screen['sha256'] != FROZEN_105:
            for section,keys in SECTIONS.items():
                controls = case['acoustics'] if section == 'BASIC' else case['sections'][section]
                require({k[4:] for k in controls if k.startswith('bar.')} == set(keys),
                        'All acoustic controls ' + case['screen'] + ' ' + section)
        playback, stage, tracing = (case[k] for k in ('rects', 'stage', 'acoustics'))
        require(playback['done'] == stage['done'] == tracing['done'] and
                tracing['return'] == stage['return'] and tracing['stageSettings'] == playback['stageSettings']
                and all('bar.'+k in tracing for k in ('rays','bounces','range','adaptation',
                                                      'occlusion','diffraction','reflections','decay')),
                'Acoustic settings and stable controls ' + case['screen'])


def check(probe):
    check_suite(probe, VERSION, digest(JAR), digest(SERVER_JAR))


def check_suite(probe, version, client, server):
    """Validate one complete, versioned set of graphics, native and interaction records."""
    from room_walk import validate
    files = {p.name: json.loads(p.read_text(encoding='utf8')) for p in EXTRA.glob('*.json')}
    names = {k + '.json' for k in CORE} | set(NATIVE) | {'roomwalk-hrtf.json', 'beat.json'} | set(RUNS)
    names.update(k + '.json' for runs in RUNS.values() for k in runs)
    require(names == set(files), 'Extra test files ' + str(names ^ set(files)))
    for name, r in files.items():
        if name in NATIVE:
            require(r['version'] == version and r['jarSha256'] == client and r['result'] == 'pass', name)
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
    check_settings(files['settings.json'])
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
        require(summary['version'] == version and set(runs) == {k+'.json' for k in expected}, name)
        require(summary['result'] == 'pass' and sum(r['screenshots'] for r in runs.values())
                == summary['totalScreenshots'], 'Frame count ' + name)
        for key, r in runs.items():
            require(digest(EXTRA/key) == r['jsonSha256'] and files[key]['backend']['api'] ==
                    r['backend']['api'] == ('Vulkan' if name == VULKAN else 'OpenGL'), key)
            require(r['screenshots'] == frame_count(key, files[key]), 'Frame count ' + key)
            if 'series' in files[key]:
                require(r['alignment']['detached'] == 0, 'Beam anchor ' + key)
            if 'measurements' in files[key]:
                s = r['surface']
                require(s['cases'] == 18 and s['flatEdgesOver9'] == s['outsideLossOver9'] == 0, key)
    require(files[GL]['officiallyPassedScreenshots'] == files[GL]['totalScreenshots'] and
            files[GL]['offlineSupplementScreenshots'] == 0, 'OpenGL evidence scope')
    print('Verified', len(files), 'additional test reports with',
          sum(files[k]['totalScreenshots'] for k in RUNS), 'in-game graphics captures')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--work', type=Path, default=ROOT/'.work')
    parser.add_argument('--prefix', default='fcore')
    parser.add_argument('--extra', type=Path, required=True)
    args = parser.parse_args()
    collect(args.work, args.prefix, args.extra)
    check(digest(PROBE))
