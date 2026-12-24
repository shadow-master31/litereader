#!/usr/bin/env python3
"""Builds the bundled font pack for the DOCX engine.

Why: Word files are laid out with Calibri, Cambria, Arial, Times New Roman and Courier New.
Android has none of them, and substituting Roboto changes every line break. These five open
fonts have the SAME glyph widths as the Microsoft ones, so text wraps exactly like in Word:

    Carlito (for Calibri)   Caladea (for Cambria)   Liberation Sans / Serif / Mono
    (for Arial / Times New Roman / Courier New)

All are SIL Open Font License 1.1. The OFL forbids a modified font from keeping the original
"Reserved Font Name", and subsetting counts as a modification, so this script renames the
fonts. Licence texts are written next to the output.

Needs: pip install fonttools      Source fonts: fonts-crosextra-carlito, fonts-crosextra-caladea,
fonts-liberation (Debian/Ubuntu package names).
usage: tools/make-fonts.py [outdir]
"""
import os, re, sys
from fontTools import subset
from fontTools.ttLib import TTFont

OUT = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(__file__), "..", "ext-docx/src/main/assets/fonts")
os.makedirs(OUT, exist_ok=True)

SRC = {
    "calibri": ("/usr/share/fonts/truetype/crosextra", "Carlito", "/usr/share/doc/fonts-crosextra-carlito/copyright"),
    "cambria": ("/usr/share/fonts/truetype/crosextra", "Caladea", "/usr/share/doc/fonts-crosextra-caladea/copyright"),
    "arial":   ("/usr/share/fonts/truetype/liberation", "LiberationSans", "/usr/share/doc/fonts-liberation/copyright"),
    "times":   ("/usr/share/fonts/truetype/liberation", "LiberationSerif", "/usr/share/doc/fonts-liberation/copyright"),
    "courier": ("/usr/share/fonts/truetype/liberation", "LiberationMono", "/usr/share/doc/fonts-liberation/copyright"),
}
STYLES = {"Regular": "regular", "Bold": "bold", "Italic": "italic", "BoldItalic": "bolditalic"}

# Latin, Latin extended, Greek, Cyrillic, punctuation, currency, letterlike, arrows, math, shapes
UNICODES = [(0x20, 0x24F), (0x2B0, 0x2FF), (0x300, 0x36F), (0x370, 0x3FF), (0x400, 0x4FF),
            (0x1E00, 0x1EFF), (0x2000, 0x206F), (0x2070, 0x209F), (0x20A0, 0x20CF), (0x2100, 0x214F),
            (0x2150, 0x218F), (0x2190, 0x21FF), (0x2200, 0x22FF), (0x25A0, 0x25FF), (0x2600, 0x266F),
            (0x2713, 0x2714), (0xFB00, 0xFB06), (0xFFFD, 0xFFFD)]
unicodes = [c for lo, hi in UNICODES for c in range(lo, hi + 1)]

total = 0
for key, (d, base, _) in SRC.items():
    for style, tag in STYLES.items():
        src = os.path.join(d, f"{base}-{style}.ttf")
        dst = os.path.join(OUT, f"{key}_metric_{tag}.ttf")
        opts = subset.Options()
        opts.layout_features = ["kern", "liga", "clig", "ccmp", "locl", "mark", "mkmk"]
        opts.hinting = False
        opts.name_IDs = [0, 1, 2, 3, 4, 5, 6, 13, 14, 16, 17]
        opts.notdef_outline = True
        opts.glyph_names = False
        opts.legacy_kern = True
        font = subset.load_font(src, opts)
        sub = subset.Subsetter(opts)
        sub.populate(unicodes=unicodes)
        sub.subset(font)
        # rename (OFL reserved-name rule): ids 1,3,4,6,16 carry the family/full/PostScript names
        fam = f"Lite {key.title()} Metric"
        ps = f"Lite{key.title()}Metric-{style}"
        for rec in list(font["name"].names):
            if rec.nameID in (1, 16):
                rec.string = fam
            elif rec.nameID in (4,):
                rec.string = f"{fam} {style}"
            elif rec.nameID == 6:
                rec.string = ps
            elif rec.nameID == 3:
                rec.string = f"{ps};subset"
        subset.save_font(font, dst, opts)
        total += os.path.getsize(dst)
        print(f"{dst}  {os.path.getsize(dst)//1024} KB")
print(f"total {total/1024/1024:.2f} MB")

seen = set()
with open(os.path.join(OUT, "LICENSES.txt"), "w") as f:
    f.write("The fonts in this folder are subsets of the following fonts, renamed as required by the\n"
            "SIL Open Font License 1.1. Original licence and copyright notices follow.\n\n")
    for key, (_, base, lic) in SRC.items():
        if lic in seen or not os.path.exists(lic): continue
        seen.add(lic)
        f.write("=" * 78 + f"\n{base}\n" + "=" * 78 + "\n")
        f.write(open(lic).read() + "\n\n")
