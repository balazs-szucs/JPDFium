#!/usr/bin/env python3
"""Pure-python PNG decode + pixel-diff for JPDFium vs MuPDF renders.
Usage: compare.py <jpdfium.png> <mupdf.png> [label]
Prints: label jp=W xH mu=W xH diffPct(>8) meanAbs maxDelta (overlap if dims differ)
"""
import struct, sys, zlib

def decode_png(path):
    data = open(path, 'rb').read()
    assert data[:8] == b'\x89PNG\r\n\x1a\n', path
    pos = 8
    idat = b''
    w = h = None
    bitdepth = ctype = interlace = None
    plte = None
    while pos < len(data):
        ln, typ = struct.unpack('>I4s', data[pos:pos+8])
        chunk = data[pos+8:pos+8+ln]
        if typ == b'IHDR':
            w, h, bitdepth, ctype, _comp, _filt, interlace = struct.unpack('>IIBBBBB', chunk)
        elif typ == b'PLTE':
            plte = chunk
        elif typ == b'IDAT':
            idat += chunk
        pos += 12 + ln
    assert bitdepth == 8 and interlace == 0, (path, bitdepth, interlace)
    ch = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}[ctype]
    raw = zlib.decompress(idat)
    stride = w * ch
    out = bytearray(w * h * ch)
    prev = bytearray(stride)
    p = 0
    for y in range(h):
        f = raw[p]; p += 1
        row = bytearray(raw[p:p+stride]); p += stride
        if f == 1:
            for i in range(ch, stride):
                row[i] = (row[i] + row[i-ch]) & 0xFF
        elif f == 2:
            for i in range(stride):
                row[i] = (row[i] + prev[i]) & 0xFF
        elif f == 3:
            for i in range(stride):
                a = row[i-ch] if i >= ch else 0
                row[i] = (row[i] + ((a + prev[i]) >> 1)) & 0xFF
        elif f == 4:
            for i in range(stride):
                a = row[i-ch] if i >= ch else 0
                b = prev[i]
                c = prev[i-ch] if i >= ch else 0
                pa, pb, pc = abs(b-c), abs(a-c), abs(a+b-2*c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                row[i] = (row[i] + pr) & 0xFF
        out[y*stride:(y+1)*stride] = row
        prev = row
    if ctype == 6:
        return w, h, bytes(out)
    if ctype == 2:
        rgba = bytearray(w*h*4)
        for i in range(w*h):
            rgba[i*4:i*4+3] = out[i*3:i*3+3]
            rgba[i*4+3] = 255
        return w, h, bytes(rgba)
    if ctype == 0:
        rgba = bytearray(w*h*4)
        for i in range(w*h):
            v = out[i]
            rgba[i*4:i*4+3] = bytes([v, v, v])
            rgba[i*4+3] = 255
        return w, h, bytes(rgba)
    if ctype == 4:
        rgba = bytearray(w*h*4)
        for i in range(w*h):
            v, a = out[i*2], out[i*2+1]
            rgba[i*4:i*4+3] = bytes([v, v, v])
            rgba[i*4+3] = a
        return w, h, bytes(rgba)
    raise ValueError('unsupported ctype %d for %s' % (ctype, path))

def compare(jp_path, mu_path, label=None):
    jw, jh, jp = decode_png(jp_path)
    mw, mh, mu = decode_png(mu_path)
    label = label or jp_path
    ow, oh = min(jw, mw), min(jh, mh)
    diff = 0; mx = 0; total = 0
    for y in range(oh):
        jo = y * jw * 4
        mo = y * mw * 4
        for x in range(ow):
            ji = jo + x*4; mi = mo + x*4
            m = 0
            for c in range(3):
                d = abs(jp[ji+c] - mu[mi+c])
                if d > m: m = d
                total += d
            if m > 8: diff += 1
            if m > mx: mx = m
    n = ow * oh
    print('%s jp=%dx%d mu=%dx%d overlapDiffPct=%.4f meanAbs=%.3f maxDelta=%d dimsMatch=%s' % (
        label, jw, jh, mw, mh, 100.0*diff/n if n else 0, total/(n*3) if n else 0, mx, jw == mw and jh == mh))
    return jw, jh, mw, mh, 100.0*diff/n if n else 0, total/(n*3) if n else 0, mx

if __name__ == '__main__':
    compare(sys.argv[1], sys.argv[2], sys.argv[3] if len(sys.argv) > 3 else None)
