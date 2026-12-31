"""Build the local README graphics from the mod metadata and one game screenshot."""
from json import loads
from xml.sax.saxutils import escape
from PIL import Image

from artifacts import ROOT, VERSION

DOCS = ROOT / 'docs'


def badges():
    depends = loads((ROOT / 'client/src/main/resources/fabric.mod.json').read_text(encoding='utf8'))['depends']
    for name, label, value, color, left in [
        ('release', 'Release', VERSION.split('+')[0], '#ffcf72', 67),
        ('minecraft', 'Minecraft', depends['minecraft'], '#a8dfb6', 79),
        ('loader', 'Fabric Loader', depends['fabricloader'].removeprefix('>=') + '+', '#9fe3d2', 102),
        ('java', 'Java', depends['java'].removeprefix('>=') + '+', '#afd5ff', 47),
        ('license', 'License', 'MIT', '#d4bfff', 64),
    ]:
        value = escape(value)
        width = left + len(value) * 8 + 14
        yield DOCS / 'badges' / (name + '.svg'), f'''<svg xmlns="http://www.w3.org/2000/svg" width="{width}" height="24" role="img" aria-label="{label} {value}">
  <title>{label} {value}</title>
  <rect width="{width}" height="24" rx="4" fill="#183b3b"/>
  <path fill="{color}" d="M{left} 0H{width-4}q4 0 4 4v16q0 4-4 4H{left}Z"/>
  <g text-anchor="middle" font-family="DejaVu Sans,Arial,sans-serif" font-size="12">
    <text x="{left/2:g}" y="16.25" fill="#ffffff">{label}</text>
    <text x="{(left+width)/2:g}" y="16.25" fill="#122f30" font-weight="bold">{value}</text>
  </g>
</svg>
'''


def build():
    for path, graphic in badges():
        path.parent.mkdir(exist_ok=True)
        path.write_text(graphic, encoding='utf8', newline='\n')
    banner = DOCS / 'images/record-shop.png'
    banner.parent.mkdir(exist_ok=True)
    with Image.open(DOCS / 'screenshots/captions-booth.png') as booth:
        booth.crop((0, 150, 1280, 638)).save(banner, optimize=True)


if __name__ == '__main__':
    build()
