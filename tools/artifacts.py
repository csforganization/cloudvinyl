"""Locate the two standalone outputs of the Gradle build."""
from pathlib import Path
from hashlib import sha256
import shutil
from tempfile import NamedTemporaryFile
from zipfile import ZipFile
ROOT=Path(__file__).resolve().parents[1]
VERSION=next(v.split('=',1)[1] for v in (ROOT/'gradle.properties').read_text().splitlines() if v.startswith('version='))
# Pin both the pre-presets benchmark and each supported rolling upgrade.
PRESETS_BASELINE = {
    'client': '2b814d006a161c7e87e7158651a0e36dee22f48eab6b8641da9e877c699fe9b2',
    'server': '315d150550ad10a2c82705562126f6f14deb5dd4a2c78004ad223f6b0d7716a0',
}

PREVIOUS_RELEASE = {
    'client': 'c2727875b0dcd93a394a6a61e228c34ae27710808b89dbd1a968bdf309a58c24',
    'server': '97796876e1461ed6c53bf8f62c77200d9ab1c11a30ef81dda55393de81308787',
}
ROLLING_RELEASES = {'1.0.4': PRESETS_BASELINE, '1.0.5': PREVIOUS_RELEASE}


def artifact(side):
    return ROOT/side/'build/libs'/f'CloudVinyl-{side.capitalize()}-{VERSION}.jar'
JAR=artifact('client')
SERVER_JAR=artifact('server')
PROBE=JAR.with_name(JAR.stem+'-gametest.jar')
OPTIONAL_PROBES = {'dev/limao/cloudvinyl/test/'+name+'.class' for name in ('RewardProbe', 'SelectorProbe')}


def probe_entries(path):
    with ZipFile(path) as jar:
        names = [entry.filename for entry in jar.infolist() if not entry.is_dir()]
        if len(set(names)) != len(names):
            raise ValueError('Duplicate game test entry')
        return {name:sha256(jar.read(name)).hexdigest() for name in sorted(names)}


def isolated_copy(source, target):
    """Copy immutable test inputs. Filesystems with reflinks can share clean blocks.

    A fresh inode keeps changes private even when launching an older test
    directory whose duplicate inputs have already been consolidated.
    """
    with NamedTemporaryFile(dir=target.parent,delete=False) as temp:
        staging=Path(temp.name)
    try:
        try:
            from fcntl import FICLONE, ioctl
            with source.open('rb') as src, staging.open('wb') as dest:
                ioctl(dest,FICLONE,src.fileno())
        except (ImportError,OSError):
            shutil.copyfile(source,staging)
        shutil.copystat(source,staging)
        staging.replace(target)
    finally:
        staging.unlink(missing_ok=True)
