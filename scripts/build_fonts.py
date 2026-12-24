#!/usr/bin/env python3
"""Subset the two typefaces and write app/src/main/assets/fonts.css. Its output is committed.

  npm i @fontsource/gentium-book-plus @fontsource-variable/source-sans-3
  pip install fonttools brotli
  python3 scripts/build_fonts.py path/to/node_modules

The fonts go into the stylesheet as data because a page from file:// may not load font files everywhere.
They are renamed, as the Open Font License asks of changed versions.
"""
import base64
import io
import os
import sys

from fontTools import subset
from fontTools.ttLib import TTFont

SOURCES = (
    ('@fontsource/gentium-book-plus/files/gentium-book-plus-%s-400-normal.woff2', 'Reader Serif', '400'),
    ('@fontsource-variable/source-sans-3/files/source-sans-3-%s-wght-normal.woff2', 'Reader Sans', '300 800'),
)
LATIN = [*range(0x20, 0x7F), *range(0xA0, 0x100), 0x2010, 0x2011, 0x2012, 0x2013, 0x2014, 0x2018, 0x2019, 0x201C,
         0x201D, 0x2022, 0x2026, 0x2212]
PINYIN = sorted({ord(c) for c in 'āǎēěīǐōǒūǔǖǘǚǜńňǹḿĀǍĒĚĪǏŌǑŪǓǕǗǙǛếề'} | set(range(0x300, 0x30D)))
RANGES = (('latin', LATIN, 'U+0-FF,U+2000-206F,U+2212'), ('latin-ext', PINYIN, 'U+100-2FF,U+300-36F,U+1E00-1EFF'))


def face(path, characters, name, weight, unicode_range):
    font = TTFont(path)
    options = subset.Options()
    options.layout_features = ['kern', 'liga', 'mark', 'mkmk', 'ccmp', 'locl', 'tnum', 'calt']
    options.name_IDs = [0, 1, 2, 13, 14]
    options.hinting = False
    subsetter = subset.Subsetter(options)
    subsetter.populate(unicodes=set(characters) & set(font.getBestCmap()))
    subsetter.subset(font)
    for record in font['name'].names:
        if record.nameID == 1:
            record.string = name
    data = io.BytesIO()
    font.flavor = 'woff2'
    font.save(data)
    return ("@font-face{font-family:'%s';font-weight:%s;font-display:block;src:url(data:font/woff2;base64,%s) "
            "format('woff2');unicode-range:%s}\n" % (name, weight, base64.b64encode(data.getvalue()).decode(), unicode_range))


css = ('/* Reader Serif is a subset of Gentium Book Plus, Reader Sans of Source Sans 3; both under the SIL Open Font '
       'License 1.1, see licences.txt. Made by scripts/build_fonts.py. */\n')
for pattern, name, weight in SOURCES:
    for part, characters, unicode_range in RANGES:
        css += face(os.path.join(sys.argv[1], pattern % part), characters, name, weight, unicode_range)
target = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'app', 'src', 'main', 'assets', 'fonts.css')
with open(target, 'w') as out:
    out.write(css)
print('%d KB' % (len(css) // 1024))
