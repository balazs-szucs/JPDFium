"""Regenerate the FD680 CJK CID-subset fixtures in this directory.

Run: python3 generate-fixtures.py

Writes SynthCJK-Regular.otf (a synthetic CFF donor built with fontTools:
rectangular outlines for the CJK glyphs and pseudo-random polygons for 300
filler glyphs, so a whole-program embed is visibly larger than a subset;
no third-party font data) and the three programless Identity-H CID PDFs
plus a latin-width variant. The glyf CID cases are driven against the
bundled DroidSansFallbackFull donor (SimSun alias), whose glyph IDs for
U+4E2D/U+6587/U+65E5 are 8287/14265/14359.
"""

import os

OUT = os.path.dirname(os.path.abspath(__file__))


def build_donor():
    import random

    from fontTools.fontBuilder import FontBuilder
    from fontTools.pens.t2CharStringPen import T2CharStringPen

    random.seed(680)
    glyphs = ['.notdef', 'uni4E2D', 'uni6587', 'uni65E5', 'uni672C', 'A']
    fillers = [f'uniE{i:03X}' for i in range(300)]
    order = glyphs + fillers
    adv = {'.notdef': 1000, 'uni4E2D': 1000, 'uni6587': 1000, 'uni65E5': 1000,
           'uni672C': 1000, 'A': 600}
    for filler in fillers:
        adv[filler] = random.choice([500, 600, 750, 1000])

    def charstring(name):
        pen = T2CharStringPen(adv[name], None)
        if name == 'A':
            pen.moveTo((50, 0)); pen.lineTo((550, 0)); pen.lineTo((300, 700)); pen.closePath()
        elif name.startswith('uniE'):
            points = [(random.randint(0, 900), random.randint(0, 900)) for _ in range(60)]
            pen.moveTo(points[0])
            for point in points[1:]:
                pen.lineTo(point)
            pen.closePath()
        else:
            pen.moveTo((100, 100)); pen.lineTo((900, 100)); pen.lineTo((900, 900))
            pen.lineTo((100, 900)); pen.closePath()
            pen.moveTo((300, 300)); pen.lineTo((300, 700)); pen.lineTo((700, 700))
            pen.lineTo((700, 300)); pen.closePath()
        return pen.getCharString()

    builder = FontBuilder(1000, isTTF=False)
    builder.setupGlyphOrder(order)
    builder.setupCharacterMap({0x4E2D: 'uni4E2D', 0x6587: 'uni6587', 0x65E5: 'uni65E5',
                               0x672C: 'uni672C', 0x41: 'A'})
    builder.setupHead(unitsPerEm=1000)
    builder.setupHorizontalHeader(ascent=880, descent=-120)
    builder.setupHorizontalMetrics({g: (adv[g], 0) for g in order})
    builder.setupMaxp()
    builder.setupOS2(sTypoAscender=880, sTypoDescender=-120,
                     usWinAscent=880, usWinDescent=120)
    builder.setupPost()
    builder.setupNameTable({
        'familyName': 'SynthCJK', 'styleName': 'Regular',
        'uniqueFontIdentifier': 'SynthCJK Regular', 'fullName': 'SynthCJK Regular',
        'psName': 'SynthCJK-Regular', 'version': '1.0'})
    builder.setupCFF('SynthCJK-Regular', {
        'FullName': 'SynthCJK Regular', 'FamilyName': 'SynthCJK', 'Weight': 'Regular',
        'FontBBox': [0, 0, 1000, 1000]}, {g: charstring(g) for g in order}, {})
    builder.font['OS/2'].fsType = 0
    builder.font.save(os.path.join(OUT, 'SynthCJK-Regular.otf'))


def build_pdf_objects(objects):
    out = bytearray(b"%PDF-1.5\n%\xe2\xe3\xcf\xd3\n")
    offsets = []
    for i, body in enumerate(objects, start=1):
        offsets.append(len(out))
        out += f"{i} 0 obj\n".encode() + body + b"\nendobj\n"
    xref = len(out)
    out += f"xref\n0 {len(objects) + 1}\n".encode()
    out += b"0000000000 65535 f \n"
    for offset in offsets:
        out += f"{offset:010d} 00000 n \n".encode()
    out += (f"trailer\n<< /Size {len(objects) + 1} /Root 1 0 R >>\n"
            f"startxref\n{xref}\n%%EOF\n").encode()
    return bytes(out)


def stream_object(data):
    return f"<< /Length {len(data)} >>\nstream\n".encode() + data + b"\nendstream"


def to_unicode(mapping):
    lines = [f"{len(mapping)} beginbfchar"]
    lines += [f"<{cid:04X}> <{uni:04X}>" for cid, uni in mapping]
    lines.append("endbfchar")
    body = ("/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n"
            "/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n"
            "/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n"
            "1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n"
            + "\n".join(lines)
            + "\nendcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n")
    return body.encode()


def cid_pdf(filename, base_font, descendant_subtype, mapping):
    drawn = "".join(f"{cid:04X}" for cid, _ in mapping)
    content = f"BT /F1 24 Tf 72 700 Td <{drawn}> Tj ET".encode()
    descendant = (
        f"<< /Type /Font /Subtype /{descendant_subtype} /BaseFont /{base_font} "
        f"/CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >> "
        + ("/CIDToGIDMap /Identity " if descendant_subtype == "CIDFontType2" else "")
        + f"/DW 1000 /FontDescriptor 6 0 R >>").encode()
    objects = [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
        b"/Resources << /Font << /F1 4 0 R >> >> /Contents 8 0 R >>",
        f"<< /Type /Font /Subtype /Type0 /BaseFont /{base_font} /Encoding /Identity-H "
        f"/DescendantFonts [5 0 R] /ToUnicode 7 0 R >>".encode(),
        descendant,
        f"<< /Type /FontDescriptor /FontName /{base_font} /Flags 4 "
        f"/FontBBox [0 -120 1000 880] /ItalicAngle 0 /Ascent 880 /Descent -120 "
        f"/CapHeight 700 /StemV 80 >>".encode(),
        stream_object(to_unicode(mapping)),
        stream_object(content),
    ]
    with open(os.path.join(OUT, filename), 'wb') as handle:
        handle.write(build_pdf_objects(objects))


if __name__ == '__main__':
    build_donor()
    cid_pdf('cidfonttype2-remap-cjk.pdf', 'SimSun', 'CIDFontType2',
            [(1, 0x4E2D), (2, 0x6587), (3, 0x65E5)])
    cid_pdf('cidfonttype2-sameorder-cjk.pdf', 'SimSun', 'CIDFontType2',
            [(8287, 0x4E2D), (14265, 0x6587)])
    cid_pdf('cidfonttype0c-sameorder-cjk.pdf', 'SynthCJK-Regular', 'CIDFontType0',
            [(1, 0x4E2D), (2, 0x6587), (3, 0x65E5)])
    cid_pdf('cidfonttype2-width-latin.pdf', 'SimSun', 'CIDFontType2',
            [(1, 0x41), (2, 0x4E2D)])
