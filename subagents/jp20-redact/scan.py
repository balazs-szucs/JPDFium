#!/usr/bin/env python3
"""Scan a PDF for canaries across channels.

Channels per file:
  raw       - literal ASCII bytes anywhere in the file
  inflated  - ASCII in any FlateDecode-decoded stream (via pikepdf read_bytes)
  objects   - pikepdf object graph: string values (decoded) + stream data
  hexascii  - hex-string encoding <4A503230...> in decoded streams/objects
  utf16be   - UTF-16BE encoding (PDFDocEncoding strings) in raw+inflated
  touni     - UTF-16BE byte sequence inside a ToUnicode CMap stream (same bytes
              as utf16be but reported against cmap streams only)

Usage: scan.py [--canaries canaries.tsv] FILE.pdf [FILE.pdf ...]
Prints TSV: file canary raw inflated objects hexascii utf16be
Exit 0 always (matrix is in stdout); missing canary in input is data.
"""
import sys, os, re, zlib

import pikepdf

HERE = os.path.dirname(os.path.abspath(__file__))


def load_canaries(path):
    rows = []
    with open(path) as fh:
        next(fh)
        for line in fh:
            parts = line.rstrip("\n").split("\t")
            if len(parts) >= 2:
                rows.append(parts)
    return rows


def utf16be(s: str) -> bytes:
    return s.encode("utf-16-be")


def hexenc(s: str) -> bytes:
    return s.encode().hex().upper().encode()


def collect(pdf):
    """Return (all_stream_bytes, object_strings_bytes, cmap_bytes)."""
    streams = []
    strings = []
    cmaps = []
    seen = set()

    def walk(obj, depth=0):
        if depth > 40:
            return
        try:
            og = obj.objgen if hasattr(obj, "objgen") else None
        except Exception:
            og = None
        if og and og != (0, 0):
            if og in seen:
                return
            seen.add(og)
        try:
            if isinstance(obj, pikepdf.Stream):
                try:
                    data = obj.read_bytes()
                except Exception:
                    try:
                        data = obj.read_raw_bytes()
                    except Exception:
                        data = b""
                streams.append(data)
                if b"beginbfchar" in data or b"beginbfrange" in data:
                    cmaps.append(data)
                for k in obj.keys():
                    walk(obj[k], depth + 1)
                return
            if isinstance(obj, pikepdf.Dictionary):
                for k in obj.keys():
                    walk(obj[k], depth + 1)
                return
            if isinstance(obj, pikepdf.Array):
                for item in obj:
                    walk(item, depth + 1)
                return
            if isinstance(obj, pikepdf.String):
                strings.append(bytes(obj))
                return
        except pikepdf.ObjectError:
            return

    walk(pdf.trailer)
    return streams, strings, cmaps


def orphan_view(raw: bytes) -> bytes:
    """Inflate every raw stream..endstream segment in the file, including
    orphaned objects from superseded revisions (incremental-save leakage)."""
    out = []
    idx = 0
    while True:
        s = raw.find(b"stream", idx)
        if s < 0:
            break
        s += 6
        if raw[s:s+2] == b"\r\n":
            s += 2
        elif raw[s:s+1] in (b"\n", b"\r"):
            s += 1
        e = raw.find(b"endstream", s)
        if e < 0:
            break
        seg = raw[s:e]
        if seg.endswith(b"\r\n"):
            seg = seg[:-2]
        elif seg.endswith(b"\n"):
            seg = seg[:-1]
        try:
            out.append(zlib.decompress(seg))
        except Exception:
            out.append(seg)
        idx = e + 9
    return b"\n".join(out)


def scan_file(path, canaries):
    raw = open(path, "rb").read()
    orphan = orphan_view(raw)
    results = {}
    try:
        pdf = pikepdf.open(path)
    except Exception:
        pdf = None
    streams, strings, cmaps = ([], [], [])
    if pdf is not None:
        streams, strings, cmaps = collect(pdf)
        pdf.close()
    inflated = b"\n".join(streams)
    objview = b"\n".join(strings) + b"\n" + inflated
    cmapview = b"\n".join(cmaps)
    joined = re.sub(rb"\)\s*-?\d+\s*\(", b"", inflated)
    cmapjoined = re.sub(rb"[<>\s]", b"", cmapview).upper()
    dstconcat = b""
    for m in re.finditer(rb"beginbfchar(.*?)endbfchar", cmapview, re.S):
        toks = re.findall(rb"<([0-9A-Fa-f]+)>", m.group(1))
        dstconcat += b"".join(toks[1::2]).upper()
    for c in canaries:
        cb = c.encode()
        results[c] = dict(
            raw=1 if cb in raw else 0,
            inflated=1 if cb in inflated else 0,
            objects=1 if cb in objview else 0,
            hexascii=1 if hexenc(c) in inflated or hexenc(c) in raw else 0,
            utf16be=1 if utf16be(c) in raw or utf16be(c) in inflated else 0,
            cmap=1 if utf16be(c).hex().upper().encode() in cmapview
                  or utf16be(c) in cmapview else 0,
            tjjoined=1 if cb in joined or utf16be(c).hex().upper().encode() in cmapjoined \
                  or utf16be(c).hex().upper().encode() in dstconcat else 0,
            orphan=1 if cb in orphan else 0,
        )
    return results


def main():
    args = sys.argv[1:]
    canary_file = os.path.join(HERE, "canaries.tsv")
    if args and args[0] == "--canaries":
        canary_file = args[1]
        args = args[2:]
    rows = load_canaries(canary_file)
    by_file = {}
    for r in rows:
        by_file.setdefault(r[0], []).append(r[1])
    print("file\tcanary\traw\tinflated\tobjects\thexascii\tutf16be\tcmap\ttjjoined\torphan")
    for path in args:
        base = os.path.basename(path)
        cans = by_file.get(base)
        if cans is None:
            cans = [r[1] for r in rows]
        res = scan_file(path, cans)
        for c in cans:
            v = res[c]
            print(f"{base}\t{c}\t{v['raw']}\t{v['inflated']}\t{v['objects']}"
                  f"\t{v['hexascii']}\t{v['utf16be']}\t{v['cmap']}\t{v['tjjoined']}\t{v['orphan']}")


if __name__ == "__main__":
    main()
