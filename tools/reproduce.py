"""Reproduce the frozen 1.0.5 distribution from the verified, versioned inputs.

The full regression collector and release.py are used with a new matrix.
This command accepts only the two published binaries and the original set
of reports. Historical examples remain identifiable by their original SHA.
"""
from hashlib import sha256
import json
import re

from artifacts import JAR, SERVER_JAR, VERSION, PREVIOUS_RELEASE
from matrix import selected_rows
import release
import release_extra
from release import DOCS, EVIDENCE, digest, require
from report import matrix_results, unit_results

CLIENT = 'c2727875b0dcd93a394a6a61e228c34ae27710808b89dbd1a968bdf309a58c24'
SERVER = '97796876e1461ed6c53bf8f62c77200d9ab1c11a30ef81dda55393de81308787'
RECORDS = '4b277f0c7071eb5cc53d925a086693766af6176a13f91d8684ff77d31f33f608'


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


def check():
    require(VERSION == '1.0.5+mc26.2' and digest(JAR) == CLIENT and digest(SERVER_JAR) == SERVER,
            'This snapshot requires the original 1.0.5 artifacts')
    release.check_jar()
    require(evidence_digest() == RECORDS, 'The evidence set differs from the published snapshot')
    probe = release.check_probes()
    release_extra.check(probe)
    current, previous = {}, {}
    for path in EVIDENCE.glob('*.json'):
        item = json.loads(path.read_text(encoding='utf8'))
        if item['sha256'] == PREVIOUS_RELEASE['client']:
            require(item.get('serverSha256', PREVIOUS_RELEASE['server']) == PREVIOUS_RELEASE['server'], path)
            previous[path.stem] = item
        else:
            require(item['sha256'] == CLIENT and item.get('serverSha256', SERVER) == SERVER, path)
            require(item.get('result', 'pass') == 'pass', path)
            current[path.stem] = item
    require(len(current) == 49 and len(previous) == 42, 'Evidence scope')
    require(sum(row[1] for row in unit_results()) == 290, 'Unit tests')
    require(matrix_results(current)[1:] == (8, 32, 37), 'Loader and API coverage')
    require(selected_rows(current['clients-full']) == current['clients']['runs'], 'Client subset')
    for key in ('clients', 'servers'):
        def cases(name):
            return [{k:v for k,v in row.items() if k != 'instance'} for row in current[name]['runs']]
        require(cases(key) == cases('verify-' + key), key)
    release.check_acoustic_settings(current, probe)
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
    require(len(current['tuner-panel']['checks']) == 5 and len(current['admin']['checks']) >= 6,
            'Multiplayer editing')
    migrated = current['tuning-upgrade']['observations']
    require(len(migrated['missing']) == 7 and 'role=RECEIVER locked=true' in migrated['restarted']
            and 'role=RECEIVER locked=false' in migrated['stopped'], 'Migration')
    report = (DOCS/'测试报告.md').read_text(encoding='utf8')
    require(all(digest(f) in report and str(f.stat().st_size) in report for f in (JAR, SERVER_JAR)), 'Report')
    print('Verified the 1.0.5 snapshot, 290 unit tests, 8 server suites, 32 clients and three audio comparisons.')


if __name__ == '__main__':
    check()
    release.write_bundle()
