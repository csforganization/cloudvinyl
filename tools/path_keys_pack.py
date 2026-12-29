"""Check the physical debug chord via XTest on an isolated Xvfb with the client's installed mods."""
import ctypes as ct
import json
import os
import re
import shutil
import subprocess
import time
from pathlib import Path

from multiplayer import options, profile
from qa import Instance, JAR, SERVER_JAR, WORK, digest, fresh
from renditions import http, until


def key_sender():
    # Only send events to the Xvfb that was created for this check.
    display = os.environ.get('DISPLAY', '')
    if not re.fullmatch(r':[1-9]\d+', display):
        raise RuntimeError('Use a private Xvfb display')
    lock = Path('/tmp/.X' + display[1:] + '-lock')
    pid = int(lock.read_text())
    args = Path(f'/proc/{pid}/cmdline').read_bytes().split(b'\0')
    if args[0].split(b'/')[-1] != b'Xvfb' or display.encode() not in args:
        raise RuntimeError('Not a private Xvfb')
    x = ct.CDLL('libX11.so.6')
    xt = ct.CDLL('libXtst.so.6')
    x.XOpenDisplay.restype = ct.c_void_p
    d = ct.c_void_p(x.XOpenDisplay(display.encode()))
    if not d.value:
        raise RuntimeError('Cannot open Xvfb')
    f3, eight = (x.XKeysymToKeycode(d, code) for code in (0xffc0, ord('8')))
    assert f3 and eight
    def event(key, down, delay=.14):
        assert xt.XTestFakeKeyEvent(d, key, int(down), 0)
        x.XSync(d, 0)
        time.sleep(delay)
    def press(modifier=True, hold=.15):
        if modifier:
            event(f3, True)
        try:
            event(eight, True, hold)
        finally:
            event(eight, False)
            if modifier:
                event(f3, False)
    return press


def run(o):
    press = key_sender()
    name = o.prefix + 'pathkeys'
    world = fresh(name)
    ear = fresh(name + 'ear')
    assert 'eula=true' in Path(o.eula_file).read_text().splitlines()
    shutil.copyfile(o.eula_file, world / 'eula.txt')
    ops = [profile('VinylTest', 2)]
    if o.owner:
        ops.append(profile(o.owner, 4))
    (world / 'ops.json').write_text(json.dumps(ops) + '\n')
    result = dict(instance=name, sha256=digest(JAR), serverSha256=digest(SERVER_JAR),
                  input='X11 XTest through GLFW', views={}, checks=[])
    signal = ear / 'lossless.flac'
    subprocess.run(['ffmpeg', '-loglevel', 'error', '-nostdin', '-f', 'lavfi', '-i',
                    'anoisesrc=d=158:sample_rate=48000:amplitude=.045:seed=202612:color=white',
                    str(signal)], check=True)
    flags = ['--stage', 'duo', '--fixture', '--pack']
    with Instance(name, 'server', *flags, port=o.port).ready() as s, \
            Instance(ear.name, 'client', *flags, '--connect', '--directional', port=o.port) as c:
        c.ready()
        for _ in range(3):
            if 'AnnouncementScreen' not in c.do('screen'):
                break
            c.do('wait 7', 'click 320 292', 'wait .5')
        c.ready(True)
        try:
            result['packMods'] = len(list((ear/'mods').glob('*.jar'))) - 2
            result['mods'] = dict(re.findall(r'- (betterf3|meshelium|sodium) (\S+)', c.read()))
            c.do('focus', 'clear', 'wait .6', 'slot 2')
            for _ in range(3):
                if 'MesheliumPopupScreen' not in c.do('screen'):
                    break
                c.do('press 256', 'wait .7')
            c.check('window', 'focused=true .*paused=false screen=none', timeout=12)
            for cmd in ('gamerule send_command_feedback false', 'gamerule random_tick_speed 0',
                        'gamerule advance_time false', 'time set noon', 'weather clear',
                        'tp VinylTest 0.5 -60 -4.5 22 -8', 'fill -8 -60 -10 8 -52 7 smooth_stone hollow',
                        'fill -7 -60 -9 7 -60 6 air', 'fill -7 -52 -9 7 -52 6 sea_lantern',
                        'fill -7 -60 0 7 -53 0 stone', 'fill 3 -60 0 3 -58 0 air'):
                s.console(cmd)
            s.do('bank 3:31:c')
            c.check('mix', 'tracked=1 ready=1 channels=1 feeds=1 windows=1 pool=1 failed=0', timeout=20)
            until(c, lambda d: d['voices']['0'].get('route') == 'EDGE' and d['voices']['0']['dsp'])
            initial = http(c)
            def view(label, enabled, slot=2):
                lines = r'[1-9]\d* labels=1' if enabled else '0 labels=0'
                state = c.check('pathView', f'debug={str(enabled).lower()} slot={slot} lines={lines} overlay=false', timeout=8)
                result['views'][label] = state
            view('before', False)
            # Let the joining player's temporary chat notifications fade.
            c.do('third true', 'wait 11')
            press(hold=1.05)
            view('on', True)
            result['enabledNotice'] = c.check('notice', 'hud=.*声路显示已开启')
            c.shot('acoustic-pack', .1)
            press()
            view('off', False)
            result['disabledNotice'] = c.check('notice', 'hud=.*声路显示已关闭')
            result['checks'].append('Held F3+8 toggles once. Second press hides paths without opening the debug HUD or switching slots.')
            press(modifier=False)
            view('hotbar', False, 7)
            result['checks'].append('Unmodified 8 still selects slot 8.')
            assert http(c) == initial and 'CV_TEST HTTP' not in s.read()
            result['requests'] = initial
            result['checks'].append('Changing visualization does not contact the audio service.')
        finally:
            c.do('clear', 'leave')
            c.check('session', 'connected=false .*audio=0 preview=false')
            c.do('wait 2', 'retirebaritone')
    signal.unlink()
    result['result'] = 'pass'
    (WORK/(name+'.json')).write_text(json.dumps(result, ensure_ascii=False, indent=2)+'\n')
    print(result)


if __name__ == '__main__':
    run(options())
