"""Build the offline controls and building comparison from the published evidence.

With no arguments re-verify the embedded recordings, so that a source archive
can reproduce both pages without access to temporary game directories.
"""
import argparse
import base64
import io
import json
import math
import re
import wave
from hashlib import sha256
from pathlib import Path

import numpy as np

from acoustic_profiles import PROFILES, SECTIONS, expected
from artifacts import JAR, PREVIOUS_RELEASE, ROOT, SERVER_JAR, VERSION
from qa import digest

DOCS = ROOT / 'docs'
TEMPLATES = ROOT / 'tools/templates'
EVIDENCE = DOCS / 'evidence'
BUILDING = DOCS / '楼下声路对比试听.html'
TUNING = DOCS / '声学调参.html'
SCENES = ('wide', 'floors', 'canopy', 'shaft', 'blocked', 'sealed', 'rooftop', 'broad', 'air')
EDGES = {'shaft': '贯通竖井', 'platform5': '5 格宽平台', 'platform21': '21 格宽平台',
         'blocked': '半砖封井', 'roof21': '21 格宽屋顶', 'floors': '六层楼板',
         'roof49': '49 格宽屋顶', 'seven-limit': '错台 · 限 7 折', 'eight-turns': '错台 · 限 8 折'}
REFLECTIONS = {'glass': '玻璃', 'stone': '石头', 'oak_planks': '橡木板', 'white_wool': '白色羊毛'}


def read_report(name, previous=False):
    report = json.loads((EVIDENCE / (name + '.json')).read_text(encoding='utf8'))
    ids = PREVIOUS_RELEASE if previous else {'client': digest(JAR), 'server': digest(SERVER_JAR)}
    if (report['sha256'] != ids['client'] or report['serverSha256'] != ids['server']
            or report['result'] != ('baseline' if previous else 'pass')):
        raise ValueError('Wrong test inputs for ' + name)
    return report


def page(name, **items):
    template = (TEMPLATES / name).read_text(encoding='utf8')
    items['VERSION'] = VERSION.partition('+')[0]
    return re.sub(r'__([A-Z]+)__', lambda m: items[m[1]], template)


def render_tuning(rows):
    source = ROOT / 'client/src/main/java/dev/limao/cloudvinyl/client/AcousticSettings.java'
    java = source.read_text(encoding='utf8')
    guide = (DOCS / '安装与管理.md').read_text(encoding='utf8')
    guide = guide.split('### 调整声学参数\n')[1].split('### 查看声路与材质损耗')[0]
    controls = {}
    pattern = r'^\| (.+?) \| `(\w+)` \| (\d+) \| (\d+)–(\d+)([^|]*?) \|$'
    for label, key, default, lo, hi, rest in re.findall(pattern, guide, re.M):
        unit, note = rest.split('，', 1)
        if '。' in unit:
            unit, prefix = unit.split('。', 1)
            note = prefix + '，' + note
        step = 2 if key == 'rays' else 1
        if (f'("{key}",{lo},{hi},{step},{default},' not in java or
                expected('MEDIUM')[key] != int(default) or key in controls):
            raise ValueError('Check the table entry for ' + key)
        controls[key] = [label, int(lo), int(hi), step, unit.strip(), note]
    if list(controls) != [key for group in SECTIONS.values() for key in group]:
        raise ValueError('Acoustic parameter list differs from the handbook')
    paths = [{k: rows[s][k] for k in ('pathPoints', 'measuredMs', 'analyticMs', 'contacts')}
             for s in ('seven-limit', 'eight-turns')]
    data = dict(labels=dict(zip(PROFILES, ['节能', '低', '中', '高', '极致'], strict=True)),
                profiles={q: expected(q) for q in PROFILES}, params=controls, paths=paths,
                groups=dict(zip(['常用参数', '绕行与转折', '反射采样', '混响细节'], SECTIONS.values(), strict=True)))
    return page('tuning.html', DATA=json.dumps(data, ensure_ascii=False, separators=(',', ':')).replace('<', r'\u003c'))


def recording(blob, entry, reference):
    if sha256(blob).hexdigest() != entry['sha256']:
        raise ValueError('Building capture SHA-256 mismatch')
    with wave.open(io.BytesIO(blob)) as wav:
        if wav.getparams()[:3] != (2, 2, 48000) or wav.getnframes() <= 48000:
            raise ValueError('Expected at least one second of 48 kHz stereo')
        pcm = np.frombuffer(wav.readframes(wav.getnframes()), '<i2').astype(float)
    if (abs(np.sqrt(np.mean(pcm ** 2)) - entry['rms']) >= 1e-6 or abs(pcm).max() >= 32767 or
            abs(entry['dB'] - 20 * math.log10(entry['rms'] / reference)) >= .011):
        raise ValueError('Recorded signal and reported levels differ')
    return dict(db=entry['dB'], route=entry['route'], m=entry['wallMetres'], ms=entry['extraMs'],
                band=entry['bandDb'], sound=base64.b64encode(blob).decode('ascii'))


def render_building(rows, folders=None):
    if not folders:
        match = re.search(r'<script id="bank" type="application/json">(.+?)</script>',
                          BUILDING.read_text(encoding='utf8'))
        embedded = json.loads(match[1])
    bank = {}
    for mode in ('air', 'hrtf'):
        name = 'building' + ('-hrtf' if mode == 'hrtf' else '')
        reports = [read_report('baseline/' + name + '-previous', True), read_report(name)]
        editions = []
        for index, report in enumerate(reports):
            samples = report['samples']
            if (report['directional'] != (mode == 'hrtf') or report['signal'] != reports[0]['signal']
                    or len({r['cursor'] for r in samples.values()}) != 1):
                raise ValueError('Inconsistent scene ' + mode)
            clips = {}
            for key in SCENES:
                if folders:
                    blob = (folders[mode][index] / (key + '.wav')).read_bytes()
                else:
                    blob = base64.b64decode(embedded[mode][index][key]['sound'], validate=True)
                clips[key] = recording(blob, samples[key], samples['air']['rms'])
            editions.append(clips)
        bank[mode] = editions
    def row(label, a, b):
        return f'<tr><th scope="row">{label}</th><td>{a}</td><td>{b}</td></tr>'
    edges = ''.join(row(label, f"{rows[key]['analyticMs']:.2f}", f"{rows[key]['measuredMs']:.2f}")
                    for key, label in EDGES.items())
    reflections = []
    for material, label in REFLECTIONS.items():
        r = rows['ceiling-' + material]
        change = 20 * math.log10(r['peak'] / rows['ceiling-glass']['peak'])
        reflections.append(row(label, f"{r['measuredMs']:.2f}", f'{change:.1f} dB'.replace('-', '−')))
    return page('building.html', ID=digest(JAR)[:12], EDGES=edges, REFLECTIONS=''.join(reflections),
                RECORDINGS=json.dumps(bank, separators=(',', ':'), allow_nan=False))


def check():
    rows = read_report('arrivals')['samples']
    if (render_building(rows) != BUILDING.read_text(encoding='utf8') or
            render_tuning(rows) != TUNING.read_text(encoding='utf8')):
        raise ValueError('Rebuild the collector acoustic pages')
    print('Verified 32 controls, 36 unscaled stereo recordings and 13 arrival measurements')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--air', nargs=2, type=Path, metavar=('OLD_CLIPS', 'NEW_CLIPS'))
    parser.add_argument('--hrtf', nargs=2, type=Path, metavar=('OLD_CLIPS', 'NEW_CLIPS'))
    args = parser.parse_args()
    if bool(args.air) != bool(args.hrtf):
        parser.error('Supply both pairs of clip directories or neither')
    inputs = vars(args) if args.air else None
    arrivals = read_report('arrivals')['samples']
    pages = {BUILDING: render_building(arrivals, inputs), TUNING: render_tuning(arrivals)}
    for output, content in pages.items():
        output.write_text(content, encoding='utf8')
    check()
