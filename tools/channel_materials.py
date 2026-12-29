"""Extract the editable Channel acoustic data from a local checkout, completely offline."""
from pathlib import Path
from hashlib import sha256
import argparse
import re

ROOT=Path(__file__).resolve().parents[1]
RES=ROOT/'client/src/main/resources'
TABLE=RES/'dev/limao/cloudvinyl/acoustics/channel.csv'
NOTICES=RES/'META-INF/licenses/cloudvinyl'
COMMIT='257ba0c2a2787f78df7703f6d6333be6add574f7'
SOURCE='src/main/java/cn/ussshenzhou/channel/audio/client/rt/BlockSoundProperty.java'
DIGEST='dd44b3f26ec3b7f9b07528d4cae38fc8e831f8c3d419d31af9eebcb6d72913b6'

def extract(checkout):
    raw=(checkout/SOURCE).read_bytes()
    if sha256(raw).hexdigest()!=DIGEST:
        raise ValueError(f'Expected {SOURCE} from {COMMIT}')
    text=raw.decode()
    default=re.search(r'DEFAULT = new BlockSoundProperty\(([^()]+)\);',text)[1]
    rows=[('DEFAULT',default)]
    for name,value in re.findall(r'put\(([A-Z0-9_]+), (DEFAULT|new BlockSoundProperty\([^()]+\))\);',text):
        rows.append((name,default if value=='DEFAULT' else value.split('(')[1][:-1]))
    assert len(rows)==len(set(k for k,_ in rows))==122
    lines=['# Channel, Copyright (C) 2025 USS_Shenzhou. GPL-3.0-or-later with additional terms.',
           '# Adapted to CSV by CloudVinyl, 2026-12-29. See META-INF/licenses/cloudvinyl/Channel.txt.',
           '# sound_type,absorption,roughness,hf_gain']
    for name,properties in rows:
        values=[v.strip().removesuffix('f') for v in properties.split(',')]
        assert len(values)==3 and all(0<=float(v)<=limit for v,limit in zip(values,(1,1,2)))
        lines.append(','.join([name,*values]))
    notice=(checkout/'README.md').read_text().split('### Channel 模组')[1].split('### 子空间中继')[0]
    notice=notice[notice.index('Copyright'):].strip()
    header=f'''Channel acoustic material data (dev/limao/cloudvinyl/acoustics/channel.csv)
https://github.com/USS-Shenzhou/Channel/blob/{COMMIT}/{SOURCE}
Original SHA-256 {DIGEST}

2026-12-29  CloudVinyl converted the table from Channel to an editable CSV,
expanding the EMPTY alias. The numerical values are unchanged. This modified
data is distributed under GPL-3.0-or-later with the terms below. The Channel
developers provide no warranty for the modified version. See GPL-3.0.txt.
The CSV is the source form used at runtime. tools/channel_materials.py can
recreate it from a local checkout. No Channel runtime or audio is bundled.

2026-12-29  云胶唱片将 Channel 的声学材质表改为可编辑的 CSV，展开 EMPTY
别名并保留原数值。原开发者对修改后的版本不提供任何保证。完整许可见
GPL-3.0.txt，原附加条款如下。

'''
    return {TABLE:('\n'.join(lines)+'\n').encode(),NOTICES/'Channel.txt':(header+notice+'\n').encode(),
            NOTICES/'GPL-3.0.txt':(checkout/'LICENSE').read_bytes()}

if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('checkout',type=Path)
    parser.add_argument('--check',action='store_true')
    args=parser.parse_args()
    for path,content in extract(args.checkout).items():
        if args.check:
            if path.read_bytes()!=content: raise ValueError(path)
        else:
            path.parent.mkdir(parents=True,exist_ok=True)
            path.write_bytes(content)
        print(sha256(content).hexdigest(),path.relative_to(ROOT))
