"""Check automatic acoustic presets and saved preferences across JVM limits."""
import argparse
import json
import os
from unittest.mock import patch

from acoustic_profiles import expected
from artifacts import PROBE
from qa import JAR, WORK, Instance, digest, fresh
from settings_layout import bounds

# Android launcher markers are simulated on the same host as desktop runs.
CASES = (
    (False, 16, 8192, 'ULTRA'),
    (False, 2, 2304, 'ECO'),
    (False, 3, 2304, 'LOW'),
    (False, 8, 4096, 'MEDIUM'),
    (False, 10, 4096, 'HIGH'),
    (True, 4, 1408, 'ECO'),
    (True, 4, 2304, 'LOW'),
    (True, 8, 3072, 'MEDIUM'),
    (True, 16, 8192, 'MEDIUM'),
)


def check(client, quality, automatic):
    line = f'auto={str(automatic).lower()} quality={quality} values={list(expected(quality).values())}'
    assert line in client.do('acoustics'), line


def run(prefix):
    data = dict(sha256=digest(JAR), testSha256=digest(PROBE), cases=[],
                method='Launch 320 x 240 GUI clients with different CPU and heap limits. '
                       'For each platform carry the saved AUTO configuration across launches. '
                       'Verify all 32 values on startup and after a manual preset round trip. '
                       'Android launcher marker simulated through POJAV_NATIVEDIR.')
    previous = {}
    for i, (mobile, cpus, heap, quality) in enumerate(CASES):
        root = fresh(f'{prefix}launch{i}')
        config = root / 'config/cloudvinyl/client.json'
        if mobile in previous:
            config.parent.mkdir(parents=True)
            config.write_bytes(previous[mobile])
        # The test launcher normally fixes the JVM at 4 threads, 2304 MiB.
        with patch.dict(os.environ, _JAVA_OPTIONS=f'-Xmx{heap}M -XX:ActiveProcessorCount={cpus}'):
            if mobile:
                os.environ['POJAV_NATIVEDIR'] = str(root / 'simulated')
            else:
                os.environ.pop('POJAV_NATIVEDIR', None)
            instance = Instance(root.name, 'client', '--fixture', '--stage', 'smoke',
                                '--width', '1280', '--height', '960', '--menu', '20.0.5')
        with instance as client:
            client.ready()
            check(client, quality, True)
            client.do('focus', 'menu', 'wait .4', 'scale 4', 'tap acousticSettings', 'mouse 2 2', 'wait .3')
            x, y, w, h = bounds(client, 320, 240)['quality.AUTO']
            client.shot('auto')
            # MouseHandler expects window coordinates. Hit boxes are in scaled GUI pixels.
            client.do(f'mouse {4*(x+w//2)} {4*(y+h//2)}')
            client.shot('tip', .8)
            manual = 'LOW' if quality == 'ULTRA' else 'ULTRA'
            client.do('tap quality.' + manual)
            check(client, manual, False)
            client.do('tap quality.AUTO')
            check(client, quality, True)
            client.do('tap done')
            saved = json.loads(config.read_bytes())
            assert saved['acoustics'] == {'preset': 'AUTO'} and saved['beamShader'] == (not mobile)
            shots = root / 'screenshots'
            data['cases'].append(dict(androidMarker=mobile, processors=cpus, heapMiB=heap,
                                      reloaded=mobile in previous, selected=quality, values=expected(quality),
                                      manual=manual, stored=saved['acoustics'],
                                      screenshot=digest(shots/'auto.png'), tooltip=digest(shots/'tip.png')))
            previous[mobile] = config.read_bytes()
        print('PASS', root.name, quality, flush=True)
    data['result'] = 'pass'
    (WORK / (prefix+'autogame.json')).write_text(json.dumps(data, indent=2)+'\n')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--prefix', required=True)
    run(parser.parse_args().prefix)
