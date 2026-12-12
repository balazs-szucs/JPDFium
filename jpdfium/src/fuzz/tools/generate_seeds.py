#!/usr/bin/env python3
"""Generate the synthesized minimal PDF corpus seeds for PdfJazzerFuzzTest.

Deterministic: no timestamps vary between runs (fixed CreationDate and ID).
Each seed is a hand-built PDF with a correct xref table so PDFium (real
bridge) and the stub bridge both open it. Mutation-friendly on purpose:
content streams are uncompressed except compressed-page.pdf.

Usage:
    python3 generate_seeds.py [output-root]

Default output root is ../resources/stirling/software/jpdfium/fuzz/
PdfJazzerFuzzTestInputs relative to this script, with one subdirectory per
@FuzzTest method (jazzer-junit corpus convention).
"""

import sys
import zlib
from pathlib import Path

DOC_ID = "0123456789abcdef0123456789abcdef"


def build_pdf(objects: list[bytes], root: int) -> bytes:
    out = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    offsets = []
    for i, body in enumerate(objects, start=1):
        offsets.append(len(out))
        out += f"{i} 0 obj\n".encode()
        out += body
        out += b"\nendobj\n"
    xref = len(out)
    out += f"xref\n0 {len(objects) + 1}\n".encode()
    out += b"0000000000 65535 f \n"
    for off in offsets:
        out += f"{off:010d} 00000 n \n".encode()
    out += (
        f"trailer\n<< /Size {len(objects) + 1} /Root {root} 0 R "
        f"/ID [<{DOC_ID}> <{DOC_ID}>] >>\n"
        f"startxref\n{xref}\n%%EOF\n"
    ).encode()
    return bytes(out)


def stream(data: bytes, extra: bytes = b"") -> bytes:
    return b"<< /Length " + str(len(data)).encode() + extra + b" >>\nstream\n" + data + b"\nendstream"


def page_objects(content: bytes, contents_extra: bytes = b"", page_extra: bytes = b""):
    """Catalog/Pages/Page/Contents[/Font] object list for a one-page doc."""
    return [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
        b"/Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R " + page_extra + b" >>",
        stream(content, contents_extra),
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
    ]


def text_page() -> bytes:
    content = b"BT /F1 24 Tf 72 720 Td (Hello fuzz) Tj ET"
    return build_pdf(page_objects(content), root=1)


def blank_page() -> bytes:
    content = b"0 0 1 rg 72 72 468 648 re f"
    return build_pdf(page_objects(content), root=1)


def drawing_page() -> bytes:
    content = (
        b"1 0 0 RG 4 w 72 720 m 200 720 200 600 340 600 c S\n"
        b"0 1 0 rg 100 100 200 150 re f\n"
        b"0 0 0 rg 400 400 m 450 450 500 450 550 400 c f"
    )
    return build_pdf(page_objects(content), root=1)


def compressed_page() -> bytes:
    raw = b"BT /F1 24 Tf 72 720 Td (compressed) Tj ET"
    content = zlib.compress(raw)
    return build_pdf(page_objects(content, contents_extra=b" /Filter /FlateDecode"), root=1)


def two_page() -> bytes:
    def content(text: bytes) -> bytes:
        return b"BT /F1 24 Tf 72 720 Td (" + text + b") Tj ET"

    objects = [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"<< /Type /Pages /Kids [3 0 R 6 0 R] /Count 2 >>",
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
        b"/Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>",
        stream(content(b"Page one")),
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
        b"/Resources << /Font << /F1 5 0 R >> >> /Contents 7 0 R >>",
        stream(content(b"Page two")),
    ]
    return build_pdf(objects, root=1)


def annot_link_page() -> bytes:
    objects = page_objects(
        b"BT /F1 18 Tf 72 720 Td (link page) Tj ET",
        page_extra=b"/Annots [6 0 R]",
    )
    objects.append(
        b"<< /Type /Annot /Subtype /Link /Rect [72 700 300 740] /Border [0 0 0] "
        b"/A << /Type /Action /S /URI /URI (https://example.invalid/jrel19) >> >>"
    )
    return build_pdf(objects, root=1)


def bad_xref(pdf: bytes) -> bytes:
    idx = pdf.rfind(b"startxref")
    head = pdf[:idx]
    tail = pdf[idx:].split(b"\n", 2)
    return head + b"startxref\n9999\n" + tail[2]


def seeds() -> dict[str, bytes]:
    text = text_page()
    return {
        "text-page.pdf": text,
        "blank-page.pdf": blank_page(),
        "drawing-page.pdf": drawing_page(),
        "compressed-page.pdf": compressed_page(),
        "two-page.pdf": two_page(),
        "annot-link.pdf": annot_link_page(),
        "truncated.pdf": text[: len(text) // 2],
        "bad-xref.pdf": bad_xref(text),
    }


# Corpus subdirectories follow the @FuzzTest method names in PdfJazzerFuzzTest.
CORPUS: dict[str, list[str]] = {
    "opensArbitraryPdfBytes": [
        "text-page.pdf",
        "blank-page.pdf",
        "two-page.pdf",
        "compressed-page.pdf",
        "truncated.pdf",
        "bad-xref.pdf",
    ],
    "extractsFromArbitraryPdfBytes": [
        "text-page.pdf",
        "two-page.pdf",
        "compressed-page.pdf",
        "annot-link.pdf",
        "drawing-page.pdf",
    ],
    "rendersArbitraryPdfBytes": [
        "text-page.pdf",
        "blank-page.pdf",
        "drawing-page.pdf",
        "two-page.pdf",
    ],
}


def main() -> int:
    if len(sys.argv) > 2:
        print(__doc__)
        return 2
    if len(sys.argv) == 2:
        root = Path(sys.argv[1])
    else:
        root = (
            Path(__file__).resolve().parent.parent
            / "resources/stirling/software/jpdfium/fuzz/PdfJazzerFuzzTestInputs"
        )
    all_seeds = seeds()
    for method, names in CORPUS.items():
        dest = root / method
        dest.mkdir(parents=True, exist_ok=True)
        for name in names:
            (dest / name).write_bytes(all_seeds[name])
            print(f"wrote {dest / name} ({len(all_seeds[name])} bytes)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
