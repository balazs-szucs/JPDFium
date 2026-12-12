#!/usr/bin/env python3
"""Build the jp20 image-zoo PDFs (pikepdf). Each PDF: page sized to the image
in points, image placed full-bleed, so a 72-dpi MuPDF render is 1:1 with pixels.
Writes zoo/*.pdf + zoo/manifest.json (expected dims/cs/filter per case)."""
import io, json, os, struct, zlib
from PIL import Image
import pikepdf

HERE = os.path.dirname(os.path.abspath(__file__))
ZOO = os.path.join(HERE, "zoo")
RES = os.path.normpath(os.path.join(HERE, "..", "..", "jpdfium", "src", "test",
                                   "resources", "images", "redact-codecs"))
os.makedirs(ZOO, exist_ok=True)
W = H = 16
manifest = []

def gradient_rgb(w=W, h=H):
    out = bytearray()
    for y in range(h):
        for x in range(w):
            out += bytes([(x * 255) // max(w - 1, 1), (y * 255) // max(h - 1, 1),
                          ((x + y) * 255) // max(w + h - 2, 1)])
    return bytes(out)

def quadrants_rgb(w=W, h=H):
    cols = [(0, 200, 0), (255, 0, 0), (0, 0, 255), (255, 255, 0)]
    out = bytearray()
    for y in range(h):
        for x in range(w):
            out += bytes(cols[(y >= h // 2) * 2 + (x >= w // 2)])
    return bytes(out)

def page_pdf(w, h):
    pdf = pikepdf.Pdf.new()
    pdf.add_blank_page(page_size=(w, h))
    return pdf

def place(pdf, xobj_name, content, res):
    page = pdf.pages[0]
    page.Resources = pdf.make_indirect(pikepdf.Dictionary(XObject=pikepdf.Dictionary(**res)))
    page.Contents = pdf.make_stream(content.encode("latin1"))

def image_xobj(pdf, w, h, cs, bpc, extra=None):
    s = pdf.make_stream(b"")
    s.Type = pikepdf.Name.XObject; s.Subtype = pikepdf.Name.Image
    s.Width = w; s.Height = h; s.ColorSpace = cs; s.BitsPerComponent = bpc
    for k, v in (extra or {}).items():
        s["/" + k] = v
    return s

def save(pdf, name, case):
    path = os.path.join(ZOO, name)
    pdf.save(path)
    manifest.append(case)
    print("wrote", name)

N, D = pikepdf.Name, pikepdf.Dictionary
def A(*items):
    return pikepdf.Array(list(items))

pdf = page_pdf(W, H); im = image_xobj(pdf, W, H, N.DeviceRGB, 8)
im.write(zlib.compress(gradient_rgb())); im.Filter = N.FlateDecode
place(pdf, "Im", f"q {W} 0 0 {H} 0 0 cm /Im Do Q", {"Im": im})
save(pdf, "01-flate-rgb8.pdf", dict(case="01-flate-rgb8", w=W, h=H, cs="DeviceRGB", bpc=8, filters=["FlateDecode"], samples=[[0, 0], [15, 0], [0, 15], [15, 15]]))

pdf = page_pdf(W, H); im = image_xobj(pdf, W, H, N.DeviceGray, 8)
im.write(zlib.compress(bytes((x * 17 + y * 3) % 256 for y in range(H) for x in range(W)))); im.Filter = N.FlateDecode
place(pdf, "Im", f"q {W} 0 0 {H} 0 0 cm /Im Do Q", {"Im": im})
save(pdf, "02-flate-gray8.pdf", dict(case="02-flate-gray8", w=W, h=H, cs="DeviceGray", bpc=8, filters=["FlateDecode"]))

pdf = page_pdf(W, H); im = image_xobj(pdf, W, H, N.DeviceCMYK, 8)
im.write(zlib.compress(bytes(v for y in range(H) for x in range(W) for v in (x * 17, y * 17, 128, 64)))); im.Filter = N.FlateDecode
place(pdf, "Im", f"q {W} 0 0 {H} 0 0 cm /Im Do Q", {"Im": im})
save(pdf, "03-flate-cmyk8.pdf", dict(case="03-flate-cmyk8", w=W, h=H, cs="DeviceCMYK", bpc=8, filters=["FlateDecode"]))

rows = bytearray()
for y in range(H):
    for xb in range(W // 8):
        b = 0
        for bit in range(8):
            b = (b << 1) | ((xb * 8 + bit + y) % 2)
        rows.append(b)
pdf = page_pdf(W, H); im = image_xobj(pdf, W, H, N.DeviceGray, 1)
im.write(zlib.compress(bytes(rows))); im.Filter = N.FlateDecode
place(pdf, "Im", f"q {W} 0 0 {H} 0 0 cm /Im Do Q", {"Im": im})
save(pdf, "04-flate-gray1.pdf", dict(case="04-flate-gray1", w=W, h=H, cs="DeviceGray", bpc=1, filters=["FlateDecode"]))

g4 = open(os.path.join(RES, "bilevel.g4"), "rb").read()
pdf = page_pdf(100, 100); im = image_xobj(pdf, 100, 100, N.DeviceGray, 1)
im.write(g4)
im.Filter = N.CCITTFaxDecode
im.DecodeParms = D(K=-1, Columns=100, Rows=100, BlackIs1=True)
place(pdf, "Im", "q 100 0 0 100 0 0 cm /Im Do Q", {"Im": im})
save(pdf, "05-ccitt-g4.pdf", dict(case="05-ccitt-g4", w=100, h=100, cs="DeviceGray", bpc=1, filters=["CCITTFaxDecode"]))

pil = Image.frombytes("RGB", (W, H), gradient_rgb())
buf = io.BytesIO(); pil.save(buf, "JPEG", quality=95)
jpeg = buf.getvalue()
pdf = page_pdf(W, H); im = image_xobj(pdf, W, H, N.DeviceRGB, 8)
im.write(jpeg); im.Filter = N.DCTDecode
place(pdf, "Im", f"q {W} 0 0 {H} 0 0 cm /Im Do Q", {"Im": im})
save(pdf, "06-dct-rgb.pdf", dict(case="06-dct-rgb", w=W, h=H, cs="DeviceRGB", bpc=8, filters=["DCTDecode"], raw_len=len(jpeg)))

cmyk_jpeg = open(os.path.join(RES, "quad-cmyk.jpg"), "rb").read()
pdf = page_pdf(100, 100); im = image_xobj(pdf, 100, 100, N.DeviceCMYK, 8,
    {"Decode": A(1, 0, 1, 0, 1, 0, 1, 0)})
im.write(cmyk_jpeg); im.Filter = N.DCTDecode
place(pdf, "Im", "q 100 0 0 100 0 0 cm /Im Do Q", {"Im": im})
save(pdf, "07-dct-cmyk.pdf", dict(case="07-dct-cmyk", w=100, h=100, cs="DeviceCMYK", bpc=8, filters=["DCTDecode"], raw_len=len(cmyk_jpeg)))

buf = io.BytesIO(); pil.save(buf, "JPEG2000")
jp2 = buf.getvalue()
pdf = page_pdf(W, H); im = image_xobj(pdf, W, H, N.DeviceRGB, 8)
im.write(jp2); im.Filter = N.JPXDecode
place(pdf, "Im", f"q {W} 0 0 {H} 0 0 cm /Im Do Q", {"Im": im})
save(pdf, "08-jpx-rgb.pdf", dict(case="08-jpx-rgb", w=W, h=H, cs="DeviceRGB", bpc=8, filters=["JPXDecode"], raw_len=len(jp2)))

jb2 = open(os.path.join(RES, "bilevel.jbig2"), "rb").read()
pdf = page_pdf(100, 100); im = image_xobj(pdf, 100, 100, N.DeviceGray, 1)
im.write(jb2); im.Filter = N.JBIG2Decode
place(pdf, "Im", "q 100 0 0 100 0 0 cm /Im Do Q", {"Im": im})
save(pdf, "09-jbig2.pdf", dict(case="09-jbig2", w=100, h=100, cs="DeviceGray", bpc=1, filters=["JBIG2Decode"], raw_len=len(jb2)))

pdf = page_pdf(W, H); im = image_xobj(pdf, W, H, N.DeviceRGB, 8)
im.write(__import__("base64").a85encode(zlib.compress(gradient_rgb())) + b"~>"); im.Filter = A(N.ASCII85Decode, N.FlateDecode)
place(pdf, "Im", f"q {W} 0 0 {H} 0 0 cm /Im Do Q", {"Im": im})
save(pdf, "10-ascii85-flate-rgb.pdf", dict(case="10-ascii85-flate-rgb", w=W, h=H, cs="DeviceRGB", bpc=8, filters=["ASCII85Decode", "FlateDecode"]))

raw = bytes((x * 17 + y * 3) % 256 for y in range(H) for x in range(W))
rl = bytearray()
for i in range(0, len(raw), 128):
    chunk = raw[i:i + 128]; rl.append(len(chunk) - 1); rl += chunk
rl.append(128)
pdf = page_pdf(W, H); im = image_xobj(pdf, W, H, N.DeviceGray, 8)
im.write(bytes(rl)); im.Filter = N.RunLengthDecode
place(pdf, "Im", f"q {W} 0 0 {H} 0 0 cm /Im Do Q", {"Im": im})
save(pdf, "11-runlength-gray8.pdf", dict(case="11-runlength-gray8", w=W, h=H, cs="DeviceGray", bpc=8, filters=["RunLengthDecode"]))

alpha = bytes(255 if x < W // 2 else 0 for y in range(H) for x in range(W))
pdf = page_pdf(W, H)
sm = image_xobj(pdf, W, H, N.DeviceGray, 8); sm.write(zlib.compress(alpha)); sm.Filter = N.FlateDecode
im = image_xobj(pdf, W, H, N.DeviceRGB, 8, {"SMask": sm})
im.write(zlib.compress(bytes([255, 0, 0] * W * H))); im.Filter = N.FlateDecode
place(pdf, "Im", f"q {W} 0 0 {H} 0 0 cm /Im Do Q", {"Im": im})
save(pdf, "12-smask-rgb.pdf", dict(case="12-smask-rgb", w=W, h=H, cs="DeviceRGB", bpc=8, filters=["FlateDecode"], smask=True))

pdf = page_pdf(W, H); im = image_xobj(pdf, W, H, N.DeviceGray, 1, {"ImageMask": True})
im.write(zlib.compress(bytes(rows))); im.Filter = N.FlateDecode
place(pdf, "Im", f"q 1 0 0 rg {W} 0 0 {H} 0 0 cm /Im Do Q", {"Im": im})
save(pdf, "13-imagemask.pdf", dict(case="13-imagemask", w=W, h=H, cs="DeviceGray", bpc=1, filters=["FlateDecode"], image_mask=True))

pdf = page_pdf(W, H)
data = gradient_rgb()
content = (f"q {W} 0 0 {H} 0 0 cm BI /W {W} /H {H} /CS /RGB /BPC 8 ID ".encode("latin1")
           + data + b" EI Q")
page = pdf.pages[0]
page.Contents = pdf.make_stream(content)
save(pdf, "14-inline-rgb.pdf", dict(case="14-inline-rgb", w=W, h=H, cs="DeviceRGB", bpc=8, filters=[], inline=True))

pdf = page_pdf(W, H)
im = image_xobj(pdf, W, H, N.DeviceRGB, 8); im.write(zlib.compress(quadrants_rgb())); im.Filter = N.FlateDecode
form = pdf.make_stream(b"")
form.Type = N.XObject; form.Subtype = N.Form; form.BBox = A(0, 0, W, H)
form.Resources = D(XObject=D(Im=im))
form.write(zlib.compress(f"q {W} 0 0 {H} 0 0 cm /Im Do Q".encode("latin1"))); form.Filter = N.FlateDecode
place(pdf, "Fm", "q 1 0 0 1 0 0 cm /Fm Do Q", {"Fm": form})
save(pdf, "15-form-nested.pdf", dict(case="15-form-nested", w=W, h=H, cs="DeviceRGB", bpc=8, filters=["FlateDecode"], form_nested=True))

pdf = pikepdf.Pdf.new(); pdf.add_blank_page(page_size=(32, 16)); pdf.add_blank_page(page_size=(16, 16))
im = image_xobj(pdf, W, H, N.DeviceRGB, 8); im.write(zlib.compress(gradient_rgb())); im.Filter = N.FlateDecode
for idx, pg in enumerate(pdf.pages):
    wpt = 32 if idx == 0 else 16
    pg.Resources = pdf.make_indirect(D(XObject=D(Im=im)))
    c = (f"q {W} 0 0 {H} 0 0 cm /Im Do Q q {W} 0 0 {H} {W} 0 cm /Im Do Q" if idx == 0
         else f"q {W} 0 0 {H} 0 0 cm /Im Do Q")
    pg.Contents = pdf.make_stream(c.encode("latin1"))
save(pdf, "16-duplicate.pdf", dict(case="16-duplicate", w=W, h=H, cs="DeviceRGB", bpc=8, filters=["FlateDecode"], placements=3))

pdf = page_pdf(W, H); im = image_xobj(pdf, W, H, N.DeviceRGB, 8); im.write(zlib.compress(gradient_rgb())); im.Filter = N.FlateDecode
place(pdf, "Im", f"q -{W} 0 0 {H} {W} 0 cm /Im Do Q", {"Im": im})
save(pdf, "17-flipped-rgb.pdf", dict(case="17-flipped-rgb", w=W, h=H, cs="DeviceRGB", bpc=8, filters=["FlateDecode"], flipped=True))

pdf = page_pdf(W, H); im = image_xobj(pdf, W, H, N.DeviceRGB, 8); im.write(zlib.compress(gradient_rgb())); im.Filter = N.FlateDecode
place(pdf, "Im", f"q 0 {H} -{W} 0 {W} 0 cm /Im Do Q", {"Im": im})
save(pdf, "18-rotated90-rgb.pdf", dict(case="18-rotated90-rgb", w=W, h=H, cs="DeviceRGB", bpc=8, filters=["FlateDecode"], rotated=True))

pdf = page_pdf(W, H); im = image_xobj(pdf, W, H, N.DeviceGray, 8, {"Decode": A(1, 0)})
im.write(zlib.compress(bytes((x * 17) % 256 for y in range(H) for x in range(W)))); im.Filter = N.FlateDecode
place(pdf, "Im", f"q {W} 0 0 {H} 0 0 cm /Im Do Q", {"Im": im})
save(pdf, "19-decode-inverted-gray.pdf", dict(case="19-decode-inverted-gray", w=W, h=H, cs="DeviceGray", bpc=8, filters=["FlateDecode"], decode_inverted=True))

pal = bytes([0, 200, 0, 255, 0, 0, 0, 0, 255, 255, 255, 0])
idx = bytes((y >= H // 2) * 2 + (x >= W // 2) for y in range(H) for x in range(W))
pdf = page_pdf(W, H); im = image_xobj(pdf, W, H, N.DeviceGray, 8)
im.ColorSpace = A(N.Indexed, N.DeviceRGB, 3, pal)
im.write(zlib.compress(idx)); im.Filter = N.FlateDecode
place(pdf, "Im", f"q {W} 0 0 {H} 0 0 cm /Im Do Q", {"Im": im})
save(pdf, "20-indexed-rgb.pdf", dict(case="20-indexed-rgb", w=W, h=H, cs="Indexed", bpc=8, filters=["FlateDecode"]))

g16 = b"".join(struct.pack(">H", (x * 4096 + y * 256) % 65536) for y in range(H) for x in range(W))
pdf = page_pdf(W, H); im = image_xobj(pdf, W, H, N.DeviceGray, 16)
im.write(zlib.compress(g16)); im.Filter = N.FlateDecode
place(pdf, "Im", f"q {W} 0 0 {H} 0 0 cm /Im Do Q", {"Im": im})
save(pdf, "21-gray16-flate.pdf", dict(case="21-gray16-flate", w=W, h=H, cs="DeviceGray", bpc=16, filters=["FlateDecode"]))

pred = bytearray()
raw = gradient_rgb()
for y in range(H):
    pred.append(0); pred += raw[y * W * 3:(y + 1) * W * 3]
pdf = page_pdf(W, H); im = image_xobj(pdf, W, H, N.DeviceRGB, 8)
im.write(zlib.compress(bytes(pred))); im.Filter = N.FlateDecode
im.DecodeParms = D(Predictor=15, Columns=W, Colors=3)
place(pdf, "Im", f"q {W} 0 0 {H} 0 0 cm /Im Do Q", {"Im": im})
save(pdf, "22-flate-predictor-rgb.pdf", dict(case="22-flate-predictor-rgb", w=W, h=H, cs="DeviceRGB", bpc=8, filters=["FlateDecode"], predictor=True))

with open(os.path.join(ZOO, "manifest.json"), "w") as f:
    json.dump(manifest, f, indent=1)
print("manifest", len(manifest), "cases")
