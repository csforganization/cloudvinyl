"""Reproduce the frozen 1.0.6 distribution from the verified, versioned inputs.

The full regression collector and release.py are used with a new matrix.
This command accepts only the two published binaries and the original set
of reports. Historical examples remain identifiable by their original SHA.
"""
from hashlib import sha256
import json
import re

from artifacts import JAR, SERVER_JAR, VERSION, PREVIOUS_RELEASE, PRESETS_BASELINE
from matrix import selected_rows
import release
import release_extra
import collector_demo
from acoustic_profiles import expected
from automatic_presets import CASES
import preset_limits
from release import DOCS, EVIDENCE, digest, require
from report import matrix_results, unit_results

CLIENT = 'd2dc00985d1a274ff2f179449ef3fdeec1aa5a4c56a3bc37675023abae4812b2'
SERVER = 'b99364e086adbb9a0ac09c3e9d5bcbffdf2f38a5afc2e80927a49de3eb456825'
RECORDS = '7a71fc834b0577fa7d59b0f82b0b112e4a4f8e3bb339078656320489cfc2d1ec'


def evidence_digest():
    entries = []
    for path in sorted(EVIDENCE.rglob('*')):
        if not path.is_file():
            continue
        require(not path.is_symlink(), path)
        if path.suffix in ('.json', '.txt', '.xml'):
            require(not re.search(r'(?i)(https?://|/home/|/Users/|/tmp/|accessToken|Authorization:|Cookie:|Bearer )',
                                  path.read_text(encoding='utf8')), path)
        entries.append(digest(path) + '  ' + path.relative_to(EVIDENCE).as_posix() + '\n')
    return sha256(''.join(entries).encode('utf8')).hexdigest()


def check_playback(reports):
    for directional, suffix in enumerate(('', '-hrtf')):
        capture = reports['continuity' + suffix]
        wave = capture['waveform']
        offsets = wave['sourceOffsetsFrames']
        pulses = capture['serverOffsetsMs']
        require(capture['directional'] is bool(directional) and capture['rateHz'] == 48000
                and wave['framesPerWindow'] == 9600 and wave['windows'] == len(offsets) == len(wave['scores'])
                and wave['durationMs'] == len(offsets) * 200 > 17000 and wave['minFixedCorrelation'] > .07
                and max(offsets) - min(offsets) == wave['spreadFrames'] < 48 and not wave['changes']
                and len(pulses) == 3 and pulses[2]-pulses[1] == pulses[1]-pulses[0] == 5000
                and capture['cursorSwitches'] == 0, '10 TPS time alignment ' + suffix)
        run = reports['building' + suffix]
        last = collector_demo.read_report('baseline/building' + suffix + '-previous', True)
        samples = run['samples']
        require(len(samples) == 13 and samples['floors']['layers'] == 6 and
                samples['shaft']['dB'] > samples['wide']['dB'] + 5 and samples['sealed']['dB'] < -35
                and abs(samples['clear']['dB']) < 1.5 and len(run['clock']) == 12, 'Platform measurements')
        for key in collector_demo.SCENES:
            a, b = last['samples'][key], samples[key]
            require(a['wallMetres'] == b['wallMetres'] and abs(b['physical']-30.88) < .002, key)
            if key in ('air', 'sealed'):
                require(a['route'] == b['route'] and abs(a['dB']-b['dB']) < 1.5, key)
            else:
                require(a['route'] == 'TRANSMITTED' and b['route'] == 'EDGE' and 0 < b['extraMs'] < 208
                        and b['dB']-a['dB'] > 14 and b['bandDb']['treble'] < b['bandDb']['bass']-3, key)
        for case in run['clock'].values():
            require(all(n > 0 and abs(n-case['elapsedMs']) < 450 for n in case['mixerAdvanceMs'].values())
                    and max(map(abs, case['clockErrorsMs'].values())) < 120, 'Re-entry clock')
    for index in (1, 2):
        old = collector_demo.read_report('baseline/continuity-previous-' + str(index), True)
        positions = old['waveform']['sourceOffsetsFrames']
        require(old['signalSha256'] == reports['continuity']['signalSha256']
                and sum(a-b > 120000 for a, b in zip(positions, positions[1:])) == old['cursorSwitches'] == 2,
                'Original rollback')
    rows = reports['arrivals']['samples']
    before, after = rows['seven-limit'], rows['eight-turns']
    require(before['cursor'] == after['cursor'] and before['order'] == after['order'] == after['contacts'] == 8
            and before['measuredMs'] - after['measuredMs'] > 20
            and all(abs(row['analyticMs']-row['measuredMs']) < .5 and row['count'] >= 4 for row in rows.values()),
            'Arrival time and eight turns')
    distance = reports['range']['samples']
    for prefix in ('56.5', '63.5'):
        clear, thick, sealed, restore = (distance[prefix+k] for k in ('clear', 'thick', 'sealed', 'restore'))
        require(clear['cursor'] == thick['cursor'] == sealed['cursor'] == restore['cursor']
                and abs(thick['physical'] - (float(prefix) - 1.62)) < .01
                and thick['wallMetres'] == sealed['wallMetres'] == 35
                and thick['route'] == 'EDGE' and -28 < thick['dB'] < -3
                and sealed['route'] == 'TRANSMITTED' and sealed['rms'] < .2 * thick['rms']
                and abs(restore['dB']) < 1.5, 'Thick platform at ' + prefix)
    require(reports['range']['rangeExitAndReentry'] and distance['backInside']['position'] > restore['position']
            and not distance['standardWall']['dsp'] and abs(distance['standardWall']['dB']) < 1.5,
            '64-block boundary and standard record')
    collector_demo.check()


def check_automatic(reports):
    tests = reports['automatic-jvm']['cases']
    require(len(tests) == len(preset_limits.LIMITS) == 22 and
            all(preset_limits.check(t, case) for t, case in zip(tests, preset_limits.LIMITS, strict=True)),
            'JVM resource boundaries')
    for name, indices in [('automatic-game', range(9)), ('automatic-building', range(9)),
                          ('automatic-building-hrtf', (0, 1, 8))]:
        for i, case in zip(indices, reports[name]['cases'], strict=True):
            require(tuple(case[k] for k in ('androidMarker', 'processors', 'heapMiB', 'selected')) == CASES[i]
                    and case['values'] == expected(case['selected']), name + ' preset')
            if name == 'automatic-game':
                require(case['stored'] == {'preset': 'AUTO'} and case['reloaded'] == (i not in (0, 5)),
                        'Saved AUTO across launches')
                continue
            scenes = case['scenes']
            require(set(scenes) == {'air','wide','shaft','sealed','stepped'} and
                    scenes['wide']['route'] == scenes['shaft']['route'] == 'EDGE' and
                    scenes['sealed']['route'] == 'TRANSMITTED' and scenes['sealed']['dB'] < -35
                    and all(r['turns'] <= case['values']['bends'] for r in scenes.values())
                    and (case['selected'] != 'ULTRA' or scenes['stepped']['turns'] == 8), name + ' building')
            require(scenes['shaft']['dB'] > scenes['wide']['dB'] + 5
                    and len({r['cursor'] for r in scenes.values()}) == 1
                    and reports[name].get('directional', False) == name.endswith('hrtf'), name + ' output')
            for label, row in scenes.items():
                recording = row['audio']
                require(row['fieldRays'] == case['values']['rays'] and row['fieldOrder'] == case['values']['bounces']
                        and row['turns'] == len(row['pathPoints']) // 3 - 2 and recording['minRms'] > 0,
                        label + ' automatic path')
                if recording['panDb'] is None:
                    require(label == 'stepped' and min(recording['stereo']) == 0 < max(recording['stereo']),
                            'Missing dB ratio without a silent channel')
            if name.endswith('hrtf'):
                require(all(min(r['audio']['stereo']) > 0 for r in scenes.values()), name + ' stereo')


def check():
    require(VERSION == '1.0.6+mc26.2' and digest(JAR) == CLIENT and digest(SERVER_JAR) == SERVER,
            'This snapshot requires the original 1.0.6 artifacts')
    release.check_jar()
    require(evidence_digest() == RECORDS, 'The evidence set differs from the published snapshot')
    probe = release.check_probes()
    # The archived lighting/native suite was captured on 1.0.5. Keep its
    # original identifiers and validate it separately from the current runs.
    release_extra.check_suite('f7d74ed129722537a35c30099b53c31e1d86c4d9763803aac1177072e6de82e2',
                              '1.0.5+mc26.2', PREVIOUS_RELEASE['client'], PREVIOUS_RELEASE['server'])
    current, previous = {}, {}
    for path in EVIDENCE.glob('*.json'):
        item = json.loads(path.read_text(encoding='utf8'))
        history = {r['client']:r['server'] for r in (PREVIOUS_RELEASE, PRESETS_BASELINE)}
        if item['sha256'] in history:
            old_server = history[item['sha256']]
            require(item.get('serverSha256', old_server) == old_server, path)
            previous[path.stem] = item
        else:
            require(item['sha256'] == CLIENT and item.get('serverSha256', SERVER) == SERVER, path)
            require(item.get('result', 'pass') == 'pass' and item.get('testSha256', probe) == probe, path)
            current[path.stem] = item
    require(len(current) == 62 and len(previous) == 43, 'Evidence scope')
    require(sum(row[1] for row in unit_results()) == 327, 'Unit tests')
    require(matrix_results(current)[1:] == (8, 32, 37), 'Loader and API coverage')
    require(selected_rows(current['clients-full']) == current['clients']['runs'], 'Client subset')
    for key in ('clients', 'servers'):
        def cases(name):
            return [{k:v for k,v in row.items() if k != 'instance'} for row in current[name]['runs']]
        require(cases(key) == cases('verify-' + key), key)
    release_extra.check_settings(current['settings'])
    check_playback(current)
    check_automatic(current)
    release.check_rolling(current['rolling-104'], probe, PRESETS_BASELINE)
    release.check_acoustic_settings(current, probe)
    release.check_paths(current)
    release.check_alignment(current)
    release.check_ceiling(current)
    hall = current['gui']['images']['tuned-hall.png']
    require(hall['sha256'] == digest(DOCS/'gui/tuned-hall.png'), 'Hall overlay capture')
    release.check_hall_loops(dict(current, screenshots=current['gui']))
    release.check_master_bank(current)
    release.check_workers(current)
    release.check_retry(current['retry'], current['pause'], (EVIDENCE/'retry.txt').read_text(encoding='utf8'))
    # The station policy is unchanged, and the four wall tests used the new binaries.
    release.check_policy_and_walls(dict(current, **{'station-policy': previous['station-policy']}))
    from room_walk import validate
    for name in ('walk', 'walk-hrtf'):
        require(not current[name]['baseline'] and current[name]['directional'] == name.endswith('hrtf'), name)
        validate(current[name])
    release.check_release_ui(dict(current, screenshots=current['gui']), probe)
    release.check_cost(current)
    release.check_footprint(current)
    release.check_wall_demo(current)
    # The machine animation crop and the accompanying gallery are from 1.0.4.
    gallery = previous['screenshots']
    images = gallery['images']
    require(len(images) == 182 and all(digest(DOCS/'screenshots'/file) == row['sha256']
                                       for file, row in images.items()), 'Historical gallery')
    release.check_rooms(dict(current, screenshots=gallery))
    require(current['path-benchmark']['inputs'] ==
            {key:digest(EVIDENCE/(key+'.json')) for key in ('paths','paths-hrtf')}, 'DSP inputs')
    require(len(previous['tuner-panel']['checks']) == 5 and len(previous['admin']['checks']) >= 6,
            'Multiplayer editing')
    migrated = previous['tuning-upgrade']['observations']
    require(len(migrated['missing']) == 7 and 'role=RECEIVER locked=true' in migrated['restarted']
            and 'role=RECEIVER locked=false' in migrated['stopped'], 'Migration')
    report = (DOCS/'测试报告.md').read_text(encoding='utf8')
    require(report.startswith(f'# CloudVinyl {VERSION} 验收报告\n') and
            all(digest(f) in report and str(f.stat().st_size) in report for f in (JAR, SERVER_JAR)), 'Report')
    require(all(f'(evidence/{name}.json)' in report for name in current.keys() | previous.keys()),
            'Report index')
    print('Verified the 1.0.6 snapshot, 327 unit tests, 8 server suites, 32 clients and four audio comparisons.')


if __name__ == '__main__':
    check()
    release.write_bundle()
