#!/usr/bin/env python3
"""Render-fidelity probe cases: each PDF 200x200pt, solid cells sampled at centres.
Cells: A(50,150) B(150,150) C(50,50) D(150,50) in PDF coords (bottom-left origin).
Image coords at 72dpi: x=pt, y=200-pt.
"""
import zlib, pathlib
OUT = pathlib.Path(__file__).parent / "cases"; OUT.mkdir(parents=True, exist_ok=True)
def stream(extra, data):
    if extra.find(b"/Filter")>=0 or b"FlateDecode" in extra: pass
    return b"<< /Length %d %s >>\nstream\n%s\nendstream" % (len(data), extra, data)
def fstream(extra, data): return stream(b"/Filter /FlateDecode "+extra, zlib.compress(data))
def build(name, objs):
    out = bytearray(b"%PDF-1.7\n%\xe2\xe3\xcf\xd3\n"); offs=[0]
    for i,body in enumerate(objs,1):
        offs.append(len(out)); out += b"%d 0 obj\n%s\nendobj\n"%(i,body)
    xp=len(out); n=len(objs)+1
    out += b"xref\n0 %d\n0000000000 65535 f \n"%n
    for i in range(1,n): out += b"%010d 00000 n \n"%offs[i]
    out += b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n"%(n,xp)
    (OUT/name).write_bytes(bytes(out)); print(name)

def base(content, res=b"", extra_objs=(), page_extra=b""):
    objs=[b"<< /Type /Catalog /Pages 2 0 R >>",
          b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
          b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> %s >> %s >>"%(res,page_extra),
          fstream(b"", content),
          b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"]
    objs+=list(extra_objs); return objs

def rect(x,y,w,h): return b"%d %d %d %d re f\n"%(x,y,w,h)

# A blend over empty: Screen green (0,1,0) alone at A; Screen green over red at B (control);
# Difference green over empty at C; Overlay blue(0,0,1) over empty at D
content=b"""
/GSscreen gs 0 1 0 rg 20 120 60 60 re f
1 0 0 rg 120 120 60 60 re f
/GSscreen gs 0 1 0 rg 120 120 60 60 re f
/GSDiff gs 0 1 0 rg 20 20 60 60 re f
/GSover gs 0 0 1 rg 120 20 60 60 re f
"""
gs=b"/ExtGState << /GSscreen << /Type /ExtGState /BM /Screen >> /GSDiff << /Type /ExtGState /BM /Difference >> /GSover << /Type /ExtGState /BM /Overlay >> >>"
build("blend_empty.pdf", base(content, res=gs))

# B isolated group: backdrop red full; inside isolated group Screen green over nothing => green; then composited normal.
# Non-isolated control cell B: Screen green directly over red backdrop => yellow.
# Knockout cell C: backdrop red; group K=true non-isolated: circle1 red?? Standard: inside group first obj opaque green full, second Screen blue with ca .5? simpler below.
content=b"""
1 0 0 rg 0 0 200 200 re f
q /GrpIso gs /Fiso Do Q
0 1 0 rg /GSscreen gs 120 120 60 60 re f
q /GrpKO gs 0 1 0 rg 20 20 60 60 re f /GSscreen gs 0 0 1 rg 20 20 60 60 re f Q
"""
# Form Fiso (obj6): Screen green rect 20,120 60x60 (PDF coords in form space = page)
fiso=fstream(b"/Type /XObject /Subtype /Form /BBox [0 0 200 200] /Resources << /ExtGState << /GSscreen << /Type /ExtGState /BM /Screen >> >> >>",
              b"/GSscreen gs 0 1 0 rg 20 120 60 60 re f")
# KO group form obj7: /K true /I false: first green opaque, then blue Screen: knockout => blue should NOT see green, blends only with backdrop outside group (red) => magenta-ish; non-KO would blend with green => cyan-ish/green?
fko=fstream(b"/Type /XObject /Subtype /Form /BBox [0 0 200 200] /Group << /Type /Group /S /Transparency /K true /I false /CS /DeviceRGB >> /Resources << /ExtGState << /GSscreen << /Type /ExtGState /BM /Screen >> >> >>",
              b"0 1 0 rg 20 20 60 60 re f /GSscreen gs 0 0 1 rg 20 20 60 60 re f")
gs2=b"/ExtGState << /GSscreen << /Type /ExtGState /BM /Screen >> >> /XObject << /Fiso 6 0 R /GrpKO 7 0 R /GrpIso 7 0 R >>"
# need iso form distinct: use obj6 as iso, obj7 as KO; page refs: /Fiso 6, /GrpKO 7 ; but content above uses /GrpIso name -> fix resource mapping
gs2=b"/ExtGState << /GSscreen << /Type /ExtGState /BM /Screen >> >> /XObject << /Fiso 6 0 R /GrpKO 7 0 R >>"
content=b"1 0 0 rg 0 0 200 100 re f\n1 0 0 rg 0 100 200 100 re f\n/Fiso Do\n/GSscreen gs 0 1 0 rg 120 120 60 60 re f\n/GrpKO Do\n"
# iso form needs its own Group /I true: rebuild obj6 with group
fiso=fstream(b"/Type /XObject /Subtype /Form /BBox [0 0 200 200] /Group << /Type /Group /S /Transparency /I true /K false /CS /DeviceRGB >> /Resources << /ExtGState << /GSscreen << /Type /ExtGState /BM /Screen >> >> >>",
              b"/GSscreen gs 0 1 0 rg 20 120 60 60 re f")
build("groups_iso_ko.pdf", base(content, res=gs2, extra_objs=[fiso,fko]))

# C CMYK isolated group Difference: group CS DeviceCMYK, I true. Inside: magenta (0,1,0,0) rect A, then black (0,0,0,1) Difference over it (same cell). Control B: same but non-isolated direct over white? Use nested forms.
fcmyk=fstream(b"/Type /XObject /Subtype /Form /BBox [0 0 200 200] /Group << /Type /Group /S /Transparency /I true /K false /CS /DeviceCMYK >> /Resources << /ExtGState << /GSD << /Type /ExtGState /BM /Difference >> >> >>",
              b"0 1 0 0 k 20 120 60 60 re f /GSD gs 0 0 0 1 k 20 120 60 60 re f 0 1 0 0 k 120 120 60 60 re f")
build("cmyk_group_diff.pdf", base(b"1 g 0 0 200 200 re f\n/Fc Do\n", res=b"/XObject << /Fc 6 0 R >>", extra_objs=[fcmyk]))

# D tiling pattern beyond step: BBox 40x40 step20 artwork red full 40x40 at A; artwork at B: blue rect offset (30,30)-(50,50) extending past step/bbox corner; pattern matrix scaled x2 at C (rect 20,20..)
pat_stream=fstream(b"/Type /Pattern /PatternType 1 /PaintType 1 /TilingType 1 /BBox [0 0 40 40] /XStep 20 /YStep 20 /Resources << >>",
                    b"1 0 0 rg 0 0 40 40 re f\n")
# separate patterns per cell would need 3 pattern objs; simpler two patterns 6,7
pat2=fstream(b"/Type /Pattern /PatternType 1 /PaintType 1 /TilingType 1 /BBox [0 0 40 40] /XStep 20 /YStep 20 /Matrix [2 0 0 2 0 0] /Resources << >>",
              b"0 0 1 rg 30 30 20 20 re f\n")
content=b"/Pattern cs /P1 scn 20 120 60 60 re f\n/Pattern cs /P2 scn 120 120 60 60 re f\n/Pattern cs /P2 scn 20 20 60 60 re f\n/Pattern cs /P1 scn 120 20 60 60 re f\n"
build("tiling_beyond_step.pdf", base(content, res=b"/Pattern << /P1 6 0 R /P2 7 0 R >>", extra_objs=[pat_stream,pat2]))

# E shading pattern type2 + sh operator, extend
content=b"""
/Pattern cs /Sh1 scn 20 120 60 60 re f
/Sh2 sh
/Pattern cs /Sh2 scn 120 20 60 60 re f
0 1 0 rg /Sh1 sh
"""
sh1=b"<< /Type /Shading /ShadingType 2 /ColorSpace /DeviceRGB /Coords [20 150 80 150] /Function << /FunctionType 2 /Domain [0 1] /C0 [1 0 0] /C1 [0 0 1] /N 1 >> /Extend [true true] >>"
sh2=b"<< /Type /Shading /ShadingType 3 /ColorSpace /DeviceRGB /Coords [150 50 20 150 50 20] /Function << /FunctionType 2 /Domain [0 1] /C0 [0 1 0] /C1 [0 0 0] /N 1 >> /Extend [true true] >>"
shpat=b"<< /Type /Pattern /PatternType 2 /Shading %s /Matrix [1 0 0 1 0 0] >>"%sh1
build("shading.pdf", base(content, res=b"/Shading << /Sh1 %s /Sh2 %s >> /Pattern << /Sh1 %s >>"%(sh1,sh2,shpat)))

# F overprint: cyan(OP off diag?) cells: A cyan then magenta OP=true OPM0; B same OP=false; C magenta OP0; D cyan alone
content=b"""
0 1 1 0 k 20 120 60 60 re f /GSop gs 0 1 0 0 k 20 120 60 60 re f
0 1 1 0 k 120 120 60 60 re f /GSnop gs 0 1 0 0 k 120 120 60 60 re f
/GSnop gs 0 1 0 0 k 20 20 60 60 re f
0 1 1 0 k 120 20 60 60 re f
"""
gsop=b"/ExtGState << /GSop << /Type /ExtGState /OP true /op true /OPM 1 >> /GSnop << /Type /ExtGState /OP false /op false /OPM 0 >> >>"
build("overprint.pdf", base(content, res=gsop))

# G Tr7 clip text with pattern-like fill + extraction; also Tr3 invisible control text
content=b"""
BT /F1 72 Tf 20 100 Td 7 Tr (CLIP) Tj ET
1 0 0 rg 20 120 120 60 re f
BT /F1 12 Tf 20 40 Td 3 Tr (INVISIBLE3) Tj ET
BT /F1 12 Tf 20 20 Td 0 Tr (VISIBLE0) Tj ET
"""
build("tr7clip.pdf", base(content if isinstance(content,str) else content))

# H annot: no content, Square annot red appearance A, Text annot icon B
annot_app=fstream(b"/Type /XObject /Subtype /Form /BBox [0 0 60 60] /Resources << >>", b"1 0 0 rg 0 0 60 60 re f")
objs=base(b"0 0 0 rg BT /F1 12 Tf 20 180 Td (annot-base) Tj ET\n", page_extra=b"/Annots [6 0 R 7 0 R]")
objs.append(b"<< /Type /Annot /Subtype /Square /Rect [20 120 80 180] /Contents (red square) /AP << /N 8 0 R >> /F 4 >>") #6
objs.append(b"<< /Type /Annot /Subtype /Text /Rect [120 120 140 140] /Contents (note) /Open true /F 4 >>") #7
objs.append(annot_app) #8 -- wait order: objs list index: 1..5 base, appends become 6,7,8 correct
build("annot_square.pdf", objs)

# I CMYK swatches + Separation + Indexed
content=b"""
0 1 1 0 k 20 120 60 60 re f
1 0 1 0 k 120 120 60 60 re f
0.5 0.5 0.5 0.5 k 20 20 60 60 re f
/CSsep cs 1 scn 120 20 60 60 re f
/CSidx cs 2 scn 120 120 10 10 re f
"""
func=b"<< /FunctionType 2 /Domain [0 1] /C0 [1 0 1 0] /C1 [0 1 0 0] /N 1 >>"
# Separation All -> tintfunc obj9? manage: extra objs appended after 5: 6=func
res=b"/ColorSpace << /CSsep [/Separation /All 7 0 R %s] /CSidx [/Indexed /DeviceRGB 3 <ff0000 00ff00 0000ff>] >>"%b"<< /FunctionType 2 /Domain [0 1] /C0 [1 0 1 0] /C1 [0 1 0 0] /N 1 >>"
build("colour.pdf", base(content, res=res))

# J Type3: glyph 'A' d1 (own colour red) but text colour blue; glyph 'B' d0 (text colour) 
# Type3 glyphs
charA=fstream(b"", b"1000 0 0 0 1000 700 d1 1 0 0 rg 0 0 1000 700 re f\n")
charB=fstream(b"", b"1000 0 0 0 1000 700 d0 0 0 1000 700 re f\n")
type3=b"<< /Type /Font /Subtype /Type3 /Name /F3 /FontBBox [0 0 1000 1000] /FontMatrix [0.001 0 0 0.001 0 0] /CharProcs << /A 6 0 R /B 7 0 R >> /Encoding << /Type /Encoding /Differences [65 /A /B] >> /FirstChar 65 /LastChar 66 /Widths [1000 1000] /Resources << >> >>"
content=b"BT /F3 60 Tf 0 0 1 rg 20 120 Td (AB) Tj ET\nBT /F1 12 Tf 20 40 Td 0 Tr (normal) Tj ET\n"
objs=base(content, extra_objs=[charA,charB,type3])
objs[2]=objs[2].replace(b"/F1 5 0 R", b"/F1 5 0 R /F3 8 0 R")
build("type3.pdf", objs)

# K soft mask: red rect, then green rect with SMask luminosity gradient form (white->black) over left half?
maskform=fstream(b"/Type /XObject /Subtype /Form /BBox [0 0 200 200] /Group << /Type /Group /S /Transparency /CS /DeviceGray >> /Resources << /Shading << /S1 << /Type /Shading /ShadingType 2 /ColorSpace /DeviceGray /Coords [20 150 80 150] /Function << /FunctionType 2 /Domain [0 1] /C0 [1] /C1 [0] /N 1 >> /Extend [true true] >> >> >>",
                   b"/S1 sh\n")
# ExtGState obj7 with SMask referencing form 6 ; form is obj6 appended first
content=b"1 0 0 rg 20 120 60 60 re f\n/GSm gs 0 1 0 rg 20 120 60 60 re f\n0 0 1 rg 120 120 60 60 re f\n"
gsmask=b"/ExtGState << /GSm << /Type /ExtGState /SMask << /Type /Mask /S /Luminosity /G 6 0 R >> >> >> /XObject << >>"
build("smask.pdf", base(content, res=gsmask, extra_objs=[maskform]))

# L clip even-odd + nested: clip ring (outer minus inner via W*) fill blue at A; normal clip B
content=b"""
1 0 0 rg 0 0 200 200 re f
q 20 130 60 60 re W n 30 140 40 40 re W* n 0 0 1 rg 0 0 200 200 re f Q
q 120 130 60 60 re W n 0 1 0 rg 0 0 200 200 re f Q
"""
build("clip_eo.pdf", base(content))

# M image decode inverted + SMask image: 2x1 gray image Decode [1 0], and JPX-like? just flate
imgdata=zlib.compress(bytes([0,255]))
img=stream(b"/Type /XObject /Subtype /Image /Width 2 /Height 1 /BitsPerComponent 8 /ColorSpace /DeviceGray /Decode [1 0] /Filter /FlateDecode", imgdata)
content=b"q 60 0 0 60 20 120 cm /Im1 Do Q\nq 60 0 0 60 120 120 cm /Im1 Do Q\n"
build("img_decode_inv.pdf", base(content, res=b"/XObject << /Im1 6 0 R >>", extra_objs=[img]))

# N annotation appearance with /OC? skip. O: text Tr modes extraction all cells handled in G.
print("done")
