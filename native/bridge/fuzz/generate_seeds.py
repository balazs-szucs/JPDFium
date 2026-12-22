#!/usr/bin/env python3
"""Deterministic seed corpus generator for JPDFium native libFuzzer targets.

Shared across .github/workflows/fuzz.yml, .clusterfuzzlite/build.sh, and
scripts/fuzz-local.sh so every environment starts from the same seed structure.

Usage:
    python3 native/bridge/fuzz/generate_seeds.py <out-dir> [--repo-root <path>]
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import pathlib
import shutil
import struct
import zlib

# Minimal valid 1x1 baseline JPEG for /DCTDecode and codec seeding.
TINY_JPEG = bytes([
    0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01, 0x01, 0x00,
    0x00, 0x01, 0x00, 0x01, 0x00, 0x00, 0xFF, 0xDB, 0x00, 0x43, 0x00, 0x03, 0x02, 0x02,
    0x03, 0x02, 0x02, 0x03, 0x03, 0x03, 0x03, 0x04, 0x03, 0x03, 0x04, 0x05, 0x08, 0x05,
    0x05, 0x04, 0x04, 0x05, 0x0A, 0x07, 0x07, 0x06, 0x08, 0x0C, 0x0A, 0x0C, 0x0C, 0x0B,
    0x0A, 0x0B, 0x0B, 0x0D, 0x0E, 0x12, 0x10, 0x0D, 0x0E, 0x11, 0x0E, 0x0B, 0x0B, 0x10,
    0x16, 0x10, 0x11, 0x13, 0x14, 0x15, 0x15, 0x15, 0x0C, 0x0F, 0x17, 0x18, 0x16, 0x14,
    0x18, 0x12, 0x14, 0x15, 0x14, 0xFF, 0xDB, 0x00, 0x43, 0x01, 0x03, 0x04, 0x04, 0x05,
    0x04, 0x05, 0x09, 0x05, 0x05, 0x09, 0x14, 0x0D, 0x0B, 0x0D, 0x14, 0x14, 0x14, 0x14,
    0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14,
    0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14,
    0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14, 0x14,
    0x14, 0x14, 0x14, 0x14, 0xFF, 0xC0, 0x00, 0x11, 0x08, 0x00, 0x01, 0x00, 0x01, 0x03,
    0x01, 0x22, 0x00, 0x02, 0x11, 0x01, 0x03, 0x11, 0x01, 0xFF, 0xC4, 0x00, 0x1F, 0x00,
    0x00, 0x01, 0x05, 0x01, 0x01, 0x01, 0x01, 0x01, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00,
    0x00, 0x00, 0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0A, 0x0B,
    0xFF, 0xC4, 0x00, 0xB5, 0x10, 0x00, 0x02, 0x01, 0x03, 0x03, 0x02, 0x04, 0x03, 0x05,
    0x05, 0x04, 0x04, 0x00, 0x00, 0x01, 0x7D, 0x01, 0x02, 0x03, 0x00, 0x04, 0x11, 0x05,
    0x12, 0x21, 0x31, 0x41, 0x06, 0x13, 0x51, 0x61, 0x07, 0x22, 0x71, 0x14, 0x32, 0x81,
    0x91, 0xA1, 0x08, 0x23, 0x42, 0xB1, 0xC1, 0x15, 0x52, 0xD1, 0xF0, 0x24, 0x33, 0x62,
    0x72, 0x82, 0x09, 0x0A, 0x16, 0x17, 0x18, 0x19, 0x1A, 0x25, 0x26, 0x27, 0x28, 0x29,
    0x2A, 0x34, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3A, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48,
    0x49, 0x4A, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5A, 0x63, 0x64, 0x65, 0x66,
    0x67, 0x68, 0x69, 0x6A, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7A, 0x83, 0x84,
    0x85, 0x86, 0x87, 0x88, 0x89, 0x8A, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99,
    0x9A, 0xA2, 0xA3, 0xA4, 0xA5, 0xA6, 0xA7, 0xA8, 0xA9, 0xAA, 0xB2, 0xB3, 0xB4, 0xB5,
    0xB6, 0xB7, 0xB8, 0xB9, 0xBA, 0xC2, 0xC3, 0xC4, 0xC5, 0xC6, 0xC7, 0xC8, 0xC9, 0xCA,
    0xD2, 0xD3, 0xD4, 0xD5, 0xD6, 0xD7, 0xD8, 0xD9, 0xDA, 0xE1, 0xE2, 0xE3, 0xE4, 0xE5,
    0xE6, 0xE7, 0xE8, 0xE9, 0xEA, 0xF1, 0xF2, 0xF3, 0xF4, 0xF5, 0xF6, 0xF7, 0xF8, 0xF9,
    0xFA, 0xFF, 0xC4, 0x00, 0x1F, 0x01, 0x00, 0x03, 0x01, 0x01, 0x01, 0x01, 0x01, 0x01,
    0x01, 0x01, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x01, 0x02, 0x03, 0x04, 0x05,
    0x06, 0x07, 0x08, 0x09, 0x0A, 0x0B, 0xFF, 0xC4, 0x00, 0xB5, 0x11, 0x00, 0x02, 0x01,
    0x02, 0x04, 0x04, 0x03, 0x04, 0x07, 0x05, 0x04, 0x04, 0x00, 0x01, 0x02, 0x77, 0x00,
    0x01, 0x02, 0x03, 0x11, 0x04, 0x05, 0x21, 0x31, 0x06, 0x12, 0x41, 0x51, 0x07, 0x61,
    0x71, 0x13, 0x22, 0x32, 0x81, 0x08, 0x14, 0x42, 0x91, 0xA1, 0xB1, 0xC1, 0x09, 0x23,
    0x33, 0x52, 0xF0, 0x15, 0x62, 0x72, 0xD1, 0x0A, 0x16, 0x24, 0x34, 0xE1, 0x25, 0xF1,
    0x17, 0x18, 0x19, 0x1A, 0x26, 0x27, 0x28, 0x29, 0x2A, 0x35, 0x36, 0x37, 0x38, 0x39,
    0x3A, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49, 0x4A, 0x53, 0x54, 0x55, 0x56, 0x57,
    0x58, 0x59, 0x5A, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69, 0x6A, 0x73, 0x74, 0x75,
    0x76, 0x77, 0x78, 0x79, 0x7A, 0x82, 0x83, 0x84, 0x85, 0x86, 0x87, 0x88, 0x89, 0x8A,
    0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9A, 0xA2, 0xA3, 0xA4, 0xA5, 0xA6,
    0xA7, 0xA8, 0xA9, 0xAA, 0xB2, 0xB3, 0xB4, 0xB5, 0xB6, 0xB7, 0xB8, 0xB9, 0xBA, 0xC2,
    0xC3, 0xC4, 0xC5, 0xC6, 0xC7, 0xC8, 0xC9, 0xCA, 0xD2, 0xD3, 0xD4, 0xD5, 0xD6, 0xD7,
    0xD8, 0xD9, 0xDA, 0xE2, 0xE3, 0xE4, 0xE5, 0xE6, 0xE7, 0xE8, 0xE9, 0xEA, 0xF2, 0xF3,
    0xF4, 0xF5, 0xF6, 0xF7, 0xF8, 0xF9, 0xFA, 0xFF, 0xDA, 0x00, 0x0C, 0x03, 0x01, 0x00,
    0x02, 0x11, 0x03, 0x11, 0x00, 0x3F, 0x00, 0xFD, 0x53, 0xA2, 0x8A, 0x28, 0x03, 0xFF,
    0xD9,
])

# Valid RFC 7932 Brotli uncompressed literal stream for "hello".
TINY_BROTLI = bytes([0x0B, 0x02, 0x80, 0x68, 0x65, 0x6C, 0x6C, 0x6F, 0x03])

PDF_CORPORA = [
    "corpus",
    "parse-corpus",
    "document-ops-corpus",
    "redact-corpus",
    "qpdf-corpus",
    "signature-metadata-corpus",
]


def write_seed(directory: pathlib.Path, name: str, data: bytes) -> None:
    directory.mkdir(parents=True, exist_ok=True)
    (directory / name).write_bytes(data)


def seed_pdfs(repo_root: pathlib.Path, out_root: pathlib.Path, include_large: bool) -> list[pathlib.Path]:
    pdf_root = repo_root / "jpdfium" / "src" / "test" / "resources" / "pdfs"
    reg_root = repo_root / "native" / "bridge" / "fuzz" / "regressions"
    sources: list[pathlib.Path] = []
    if pdf_root.is_dir():
        for p in sorted(pdf_root.rglob("*.pdf")):
            if p.is_file() and (include_large or p.stat().st_size < 512 * 1024):
                sources.append(p)
    if reg_root.is_dir():
        for p in sorted(reg_root.glob("*.pdf")):
            if p.is_file():
                sources.append(p)

    # Prefix each filename with a short SHA-256 digest so fixtures that share a
    # basename across subdirectories never overwrite each other.
    main_dir = out_root / "corpus"
    main_dir.mkdir(parents=True, exist_ok=True)
    copied: list[pathlib.Path] = []
    for src in sources:
        data = src.read_bytes()
        digest = hashlib.sha256(data).hexdigest()[:12]
        dst = main_dir / f"{digest}-{src.name}"
        if not dst.exists():
            dst.write_bytes(data)
        copied.append(dst)

    for cname in PDF_CORPORA[1:]:
        cdir = out_root / cname
        cdir.mkdir(parents=True, exist_ok=True)
        for src in copied:
            dst = cdir / src.name
            if not dst.exists():
                shutil.copyfile(src, dst)
    return copied


def seed_lifecycle(sources: list[pathlib.Path], out_root: pathlib.Path) -> int:
    lc_dir = out_root / "lifecycle-corpus"
    lc_dir.mkdir(parents=True, exist_ok=True)
    if not sources:
        return 0
    # Frame a stride sample across all subdirectories so the sample spans more
    # than the first sorted directory.
    step = max(1, (len(sources) + 39) // 40)
    sample = sources[::step][:40]
    # (opcode, slot) pairs: open slot 0, render, undersized render, progressive
    # start/continue, text, redact mark+commit, save variants, page-to-image
    # (invalidates), stale text check, close; then open slot 1, strip metadata
    # (invalidates), close.
    tail = bytes([
        0, 0, 2, 0, 3, 0, 4, 0, 5, 0, 8, 0, 9, 0,
        10, 0, 7, 0, 8, 0, 1, 0, 0, 1, 6, 0, 1, 1,
    ])
    for idx, src in enumerate(sample):
        data = src.read_bytes()
        (lc_dir / f"{idx:04d}.jplf").write_bytes(b"JPLF" + struct.pack("<I", len(data)) + data + tail)
    return len(sample)


def seed_filters(repo_root: pathlib.Path, out_root: pathlib.Path) -> int:
    fdir = out_root / "filter-corpus"
    fdir.mkdir(parents=True, exist_ok=True)
    # Leading selector byte indexes filter mode in jpdfium_filter_fuzz.cpp:
    #   0=ASCII85, 1=CCITT(K=-1), 2=RunLength, 3=LZW, 4=JBIG2, 5=Flate,
    #   6=ASCIIHex, 7=DCT, 8=JPX, 9=Flate+PNGpred12, 10=Flate+TIFFpred2,
    #   11=[ASCII85 Flate], 12=[ASCIIHex Flate], 13=CCITT(K=0/1)
    raw_8x8_1bit = b"\xAA\x55" * 4
    flate_raw = zlib.compress(raw_8x8_1bit)
    # 8 rows of PNG Up predictor (filter byte 2 + 1 byte per row at 8x1bpp).
    png_rows = b"".join(b"\x02" + bytes([i & 0xFF]) for i in range(8))
    seeds: dict[str, bytes] = {
        "ascii85.seed": b"\x0087cURD]~>",
        "ccitt_g4.seed": b"\x01\x00\x00\x00\x01\x00\x01",
        "runlength.seed": b"\x02\x01AB\x80",
        # Valid minimal LZW stream: clear(256), 'A'(65), 'B'(66), EOD(257), MSB-first 9-bit.
        "lzw.seed": b"\x03\x80\x10\x48\x50\x10",
        "flate.seed": b"\x05" + flate_raw,
        "asciihex.seed": b"\x064142>",
        "dct.seed": b"\x07" + TINY_JPEG,
        "flate_png_pred.seed": b"\x09" + zlib.compress(png_rows),
        "flate_tiff_pred.seed": b"\x0a" + flate_raw,
        # PDF /ASCII85Decode expects no leading "<~" delimiter, only trailing "~>".
        "chain_a85_flate.seed": b"\x0b" + base64.a85encode(flate_raw, adobe=True).removeprefix(b"<~"),
        "chain_hex_flate.seed": b"\x0c" + flate_raw.hex().encode("ascii") + b">",
        "ccitt_g3.seed": b"\x0d\x00\x10\x01\x00\x10\x01",
    }
    img_dir = repo_root / "jpdfium" / "src" / "test" / "resources" / "images" / "redact-codecs"
    for fname, mode in [("quad.jp2", 8), ("bilevel.jbig2", 4), ("bilevel.g4", 1), ("quad-cmyk.jpg", 7)]:
        p = img_dir / fname
        if p.is_file():
            seeds[f"fx_{fname}.seed"] = bytes([mode]) + p.read_bytes()
    for name, payload in seeds.items():
        write_seed(fdir, name, payload)
    return len(seeds)


def seed_codecs(repo_root: pathlib.Path, out_root: pathlib.Path) -> int:
    cdir = out_root / "codec-corpus"
    cdir.mkdir(parents=True, exist_ok=True)
    count = 0
    for rel in (
        "jpdfium/src/test/resources/images",
        "jpdfium-fuzz/src/main/resources/fuzz/images",
    ):
        img_root = repo_root / rel
        if not img_root.is_dir():
            continue
        for p in sorted(img_root.rglob("*")):
            if p.is_file() and p.stat().st_size < 2 * 1024 * 1024:
                digest = hashlib.sha256(str(p.relative_to(repo_root)).encode()).hexdigest()[:8]
                shutil.copyfile(p, cdir / f"{digest}-{p.name}")
                count += 1
    # 4x4 raw RGBA seed matching jpdfium_image_to_pdf format 3 (8B LE header + w*h*4).
    raw_rgba = struct.pack("<ii", 4, 4) + bytes([0xFF, 0x40, 0x80, 0xFF] * 16)
    write_seed(cdir, "raw_rgba_4x4.seed", raw_rgba)
    write_seed(cdir, "tiny.jpg", TINY_JPEG)
    return count + 2


def seed_streams(repo_root: pathlib.Path, out_root: pathlib.Path) -> int:
    sdir = out_root / "stream-corpus"
    sdir.mkdir(parents=True, exist_ok=True)
    count = 0
    res_root = repo_root / "jpdfium" / "src" / "main" / "resources"
    if res_root.is_dir():
        for p in sorted(res_root.rglob("*")):
            if p.is_file() and p.suffix.lower() in {".icc", ".br"}:
                shutil.copyfile(p, sdir / p.name)
                count += 1
    write_seed(sdir, "hello.br", TINY_BROTLI)
    # Minimal 132-byte ICC header stub with 'acsp' signature at offset 36.
    icc = bytearray(132)
    struct.pack_into(">I", icc, 0, len(icc))
    icc[16:20] = b"RGB "
    icc[36:40] = b"acsp"
    write_seed(sdir, "stub-rgb.icc", bytes(icc))
    return count + 2


def seed_fonts(pdf_sources: list[pathlib.Path], out_root: pathlib.Path) -> int:
    fdir = out_root / "font-corpus"
    fdir.mkdir(parents=True, exist_ok=True)
    count = 0
    for root in ("/usr/share/fonts", "/usr/local/share/fonts", "/System/Library/Fonts"):
        rp = pathlib.Path(root)
        if not rp.is_dir():
            continue
        for p in sorted(rp.rglob("*")):
            if p.is_file() and p.suffix.lower() in {".ttf", ".otf", ".ttc"} and p.stat().st_size < 5 * 1024 * 1024:
                # copyfile avoids propagating macOS restricted chflags onto scratch outputs.
                shutil.copyfile(p, fdir / f"{count:04d}.font")
                count += 1
                if count >= 40:
                    break
        if count >= 40:
            break
    # Include bundled repo fonts so CI/minimal hosts always have valid SFNT seeds.
    bundled_fonts = pathlib.Path(__file__).resolve().parents[3] / "jpdfium" / "src" / "test" / "resources" / "fonts"
    if bundled_fonts.is_dir():
        for p in sorted(bundled_fonts.rglob("*")):
            if p.is_file() and p.suffix.lower() in {".ttf", ".otf", ".ttc"} and p.stat().st_size < 5 * 1024 * 1024:
                shutil.copyfile(p, fdir / f"repo-{p.name}")
                count += 1
    # Include a stride spread of small PDFs so the %PDF- gated branch exercises
    # document font inspection, ToUnicode/width repair, and font extraction.
    small_pdfs = [p for p in pdf_sources if p.stat().st_size < 64 * 1024]
    if small_pdfs:
        step = max(1, (len(small_pdfs) + 15) // 16)
        for src in small_pdfs[::step][:16]:
            shutil.copyfile(src, fdir / f"pdf-{src.name}")
            count += 1
    return count


def seed_text_patterns(out_root: pathlib.Path) -> int:
    tdir = out_root / "text-pattern-corpus"
    tdir.mkdir(parents=True, exist_ok=True)
    # Wire format matches jpdfium_text_pattern_fuzz.cpp:
    #   [pcreFlags:1B] [pattern] \0 [text] \0 [keywordsJson]
    samples = {
        "ascii_regex.seed": b"\x0f[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\x00Contact user@example.com or 4111-1111-1111-1111.\x00[{\"keyword\":\"John Smith\",\"label\":\"PERSON\"}]",
        "unicode_bidi.seed": b"\x1f\\p{L}+\x00Dr. Hello \xd8\xa7\xd9\x84\xd8\xb9\xd8\xb1\xd8\xa8\xd9\x8a\xd8\xa9 \xe2\x80\xaeabc\xe2\x80\xac \xd7\xa9\xd7\x9c\xd7\x95\xd7\x9d!\x00[{\"keyword\":\"\xd8\xa7\xd9\x84\xd8\xb9\xd8\xb1\xd8\xa8\xd9\x8a\xd8\xa9\",\"label\":\"AR\"}]",
        "combining_zwj.seed": b"\x19\\X+\x00e\xcc\x81 \xf0\x9f\x91\xa8\xe2\x80\x8d\xf0\x9f\x91\xa9\xe2\x80\x8d\xf0\x9f\x91\xa7 1. First. 2. Second.\x00[{\"keyword\":\"e\xcc\x81\",\"label\":\"NFC\"}]",
        "backref_lookahead.seed": b"\x09(?i)(\\w+)\\s+\\1(?=\\b)\x00the the quick brown fox 4532 0151 1283 0366\x00[{\"keyword\":\"the\",\"label\":\"DUP\"}]",
        "invalid_utf8.seed": b"\x1f.+\x00\xc0\xaf\xed\xa0\x80\xff\xfe\x80abc\x00[{\"keyword\":\"abc\",\"label\":\"BAD\"}]",
        "json_edge.seed": b"\x00a*\x00aaa\x01\x02\"\\\x00[{\"keyword\":\"\",\"label\":\"\"},{\"keyword\":\"a\",\"label\":\"L\"},null,{\"keyword\":\"\\u202e\",\"label\":\"RLO\"}]",
        "redos_shape.seed": b"\x00((a+)+)$\x00aaaaaaaaaaaaaaaaaaaaaaaaaaaa!\x00[]",
    }
    for name, payload in samples.items():
        write_seed(tdir, name, payload)
    return len(samples)


def seed_media_rust(repo_root: pathlib.Path, out_root: pathlib.Path) -> int:
    mdir = out_root / "media-corpus"
    mdir.mkdir(parents=True, exist_ok=True)
    count = 0
    for rel in (
        "jpdfium-fuzz/src/main/resources/fuzz/images",
        "jpdfium/src/test/resources/images",
        "docs/images",
    ):
        img_root = repo_root / rel
        if not img_root.is_dir():
            continue
        for p in sorted(img_root.rglob("*")):
            if p.is_file() and p.suffix.lower() in {".png", ".jpg", ".jpeg", ".bmp", ".gif", ".tiff", ".webp", ".svg"} and p.stat().st_size < 512 * 1024:
                digest = hashlib.sha256(str(p.relative_to(repo_root)).encode()).hexdigest()[:8]
                shutil.copyfile(p, mdir / f"{digest}-{p.name}")
                count += 1
    svgs = {
        "svg_basic.svg": b'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><rect x="2" y="2" width="60" height="60" fill="#123456"/><circle cx="32" cy="32" r="16" fill="#abcdef"/></svg>',
        "svg_grad.svg": b'<svg xmlns="http://www.w3.org/2000/svg" width="64" height="64"><defs><linearGradient id="g"><stop offset="0%" stop-color="#f00"/><stop offset="100%" stop-color="#00f"/></linearGradient></defs><path d="M0 0 L64 0 L32 64 Z" fill="url(#g)"/></svg>',
        "svg_use.svg": b'<svg xmlns="http://www.w3.org/2000/svg" width="32" height="32"><defs><g id="b"><rect width="8" height="8"/></g></defs><use href="#b" transform="translate(4 4)"/><use href="#b" transform="rotate(45 16 16)"/></svg>',
        "svg_clip.svg": b'<svg xmlns="http://www.w3.org/2000/svg" width="40" height="40"><defs><clipPath id="c"><circle cx="20" cy="20" r="15"/></clipPath></defs><rect width="40" height="40" clip-path="url(#c)" fill="#0a0"/></svg>',
        "svg_href_block.svg": b'<svg xmlns="http://www.w3.org/2000/svg" width="16" height="16"><image href="file:///etc/passwd" width="16" height="16"/></svg>',
        "svg_huge_vb.svg": b'<svg xmlns="http://www.w3.org/2000/svg" width="1000000" height="1000000"><rect width="10" height="10"/></svg>',
    }
    for name, payload in svgs.items():
        write_seed(mdir, name, payload)
        count += 1
    write_seed(mdir, "raw_pixels.bin", bytes(range(256)))
    return count + 1


def seed_vips(repo_root: pathlib.Path, out_root: pathlib.Path) -> int:
    vdir = out_root / "vips-corpus"
    vdir.mkdir(parents=True, exist_ok=True)
    count = 0
    raw_samples: list[tuple[str, bytes]] = []
    for rel in (
        "jpdfium-fuzz/src/main/resources/fuzz/images",
        "jpdfium/src/test/resources/images",
        "jpdfium-vips/src/test/resources/images",
    ):
        img_root = repo_root / rel
        if not img_root.is_dir():
            continue
        for p in sorted(img_root.rglob("*")):
            if p.is_file() and p.stat().st_size < 512 * 1024:
                data = p.read_bytes()
                digest = hashlib.sha256(str(p.relative_to(repo_root)).encode()).hexdigest()[:8]
                write_seed(vdir, f"{digest}-{p.name}", data)
                raw_samples.append((p.name, data))
                count += 1

    loader_by_ext = {
        ".png": 1, ".jpg": 2, ".jpeg": 2, ".webp": 3, ".tif": 4, ".tiff": 4,
        ".heic": 5, ".heif": 5, ".avif": 5, ".jxl": 6, ".jp2": 7, ".gif": 8,
    }
    seen_loaders: set[int] = set()
    for fname, data in raw_samples:
        ext = pathlib.Path(fname).suffix.lower()
        loader = loader_by_ext.get(ext)
        if loader is None or (loader in seen_loaders and len(data) > 4096):
            continue
        seen_loaders.add(loader)
        saver = (loader - 1) & 0x07
        hdr = bytes([ord("J"), ord("P"), ord("V"), ord("F"), loader, 0, 0x3E, (saver | 0x28)])
        write_seed(vdir, f"jpvf-{loader}-{fname}.jpvf", hdr + data)
        count += 1

    edge_cases = {
        "edge-bigtiff-empty.tif": b"II+\x00\x08\x00\x00\x00\x10\x00\x00\x00\x00\x00\x00\x00",
        "edge-heif-ftyp-only.heic": b"\x00\x00\x00\x18ftypheic\x00\x00\x00\x00mif1heic",
        "edge-jxl-sig-only.jxl": b"\x00\x00\x00\x0cJXL \x0d\x0a\x87\x0a\x00\x00\x00\x10jxll",
        "edge-jp2-soc-only.jp2": b"\xff\x4f\xff\x51\x00\x29\x00\x00\x00\x00\x00\x01\x00\x00\x00\x01",
    }
    for name, payload in edge_cases.items():
        write_seed(vdir, name, payload)
        count += 1
    return count


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate deterministic JPDFium fuzz seed corpora.")
    parser.add_argument("out_dir", type=pathlib.Path, help="Output directory for corpus subdirs.")
    parser.add_argument(
        "--repo-root",
        type=pathlib.Path,
        default=pathlib.Path(__file__).resolve().parents[3],
        help="Repository root directory.",
    )
    parser.add_argument(
        "--include-large",
        action="store_true",
        help="Include PDF fixtures >= 512 KiB (intended for local deep fuzzing).",
    )
    args = parser.parse_args()
    out_root: pathlib.Path = args.out_dir.resolve()
    repo_root: pathlib.Path = args.repo_root.resolve()
    out_root.mkdir(parents=True, exist_ok=True)
    (out_root / "artifacts").mkdir(parents=True, exist_ok=True)

    pdfs = seed_pdfs(repo_root, out_root, include_large=args.include_large)
    lc = seed_lifecycle(pdfs, out_root)
    flt = seed_filters(repo_root, out_root)
    cod = seed_codecs(repo_root, out_root)
    stm = seed_streams(repo_root, out_root)
    fnt = seed_fonts(pdfs, out_root)
    txt = seed_text_patterns(out_root)
    med = seed_media_rust(repo_root, out_root)
    vps = seed_vips(repo_root, out_root)
    print(
        f"seeded pdfs={len(pdfs)} lifecycle={lc} filter={flt} "
        f"codec={cod} stream={stm} font={fnt} text_pattern={txt} media={med} vips={vps}"
    )
    if len(pdfs) == 0:
        raise SystemExit("ERROR: no seed PDFs found")
    if lc == 0:
        raise SystemExit("ERROR: no lifecycle seeds framed")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
