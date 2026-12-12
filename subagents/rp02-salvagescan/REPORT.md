# rp02 — Salvage scan robustness (Status: complete)

Branch `fix/rp02-salvage-scan` from `origin/main` (`8e753d923`), worktree `wt-rp02-soc`.
Title-only commit pushed; no PR comment posted (per repo rule).

## Objective

Probe `origin/main` with synthetic corrupt variants — fake `N G obj` headers inside
stream data, garbage after `%%EOF`, leading garbage beyond the header window, huge
`startxref` offsets — find the biggest recovery gap, and fix it so conversion/repair
succeeds best-effort with the *real* objects, not look-alikes.

## Research (read-only)

- ISO 32000-1:2008 (Adobe), §7.5.5: readers read a PDF from its end; last line is
  `%%EOF`, preceded by `startxref` + offset of the last cross-reference section.
  §7.5.4: classic xref entries are fixed 20-byte lines (10-digit offset, 5-digit
  generation, `n`/`f`); generation 65535 marks the free head. §7.3.8/§7.3.10: stream
  data and indirect-object grammar. Table 15 note: objects numbered above trailer
  `/Size` shall be ignored.
  https://opensource.adobe.com/dc-acrobat-sdk-docs/standards/pdfstandards/pdf/PDF32000_2008.pdf
- Adobe implementation practice (summarized in secondary sources): `%%EOF`/`startxref`
  sought within roughly the last 1024 bytes, and `%PDF-` within the first 1024 bytes —
  anything beyond those windows is invisible to strict readers.
  https://eliot-jones.com/2025/8/pdf-parsing-xref ,
  https://streampdf.com/blog/pdfjs-deep-dive-6-init_document
- qpdf xref reconstruction: on a bad/absent xref, `reconstruct_xref` scans the file
  for objects/trailers and rebuilds the table, with a 1000-warning sanity cap; upstream
  discussion lists further sanity checks added after runaway-recovery incidents.
  https://github.com/qpdf/qpdf/blob/main/libqpdf/QPDF_objects.cc ,
  https://github.com/qpdf/qpdf-dev/discussions/19
- Tokenizing (vs pattern-matching) recovery scans must skip opaque regions (strings,
  comments, stream payload) and corroborate `endstream` by a following `endobj`;
  pattern-only scans register phantom objects that shadow real ones.
  https://blog.loslab.com/en-us/delphi-pdf-library/pdflibpas-rebuild-damaged-pdf-xref-recovery-delphi.html
  (third-party write-up; used as design analogue, not authority).

**Caps question (`num<8M`, `gen<65535`):** no such caps exist in the JPDFium qpdf
path on `origin/main` (the probe's `999999999 0 obj` / `7 99999 obj` in-stream fakes
were handled only by generic qpdf warnings, while the plausible fake `3 0 obj`
shadowed the real page unchecked). The Stirling-PDF (SOC) tree is not present in this
worktree, so SOC-side caps could not be verified from here. The new scanner enforces
`0 < num < 8_000_000` and `0 <= gen < 65535` (65535 is the classic free-entry
sentinel, §7.5.4), and reports this honestly rather than claiming SOC parity.

## Probe on origin/main (before fix)

10 synthetic variants over one-page PDFs whose uncompressed content stream embeds
fake headers (`99 0 obj`, shadowing `3 0 obj` with MediaBox `[0 0 1 1]`, implausible
`7 99999 obj`, `999999999 0 obj`), repaired via `PdfRepair` and reopened with PDFBox:

| Variant | Before | After |
|---|---|---|
| valid control | 612×792 + text | unchanged (bytes untouched) |
| fake headers in stream, xref zeroed | **1×1, no text** | 612×792 + text |
| fake headers in stream, xref intact | OK | unchanged |
| garbage after EOF (fake tail + fake objs + 4 KiB junk), xref intact | **1×1, no text** | 612×792 + text |
| garbage after EOF, xref zeroed | **1×1, no text** | 612×792 + text |
| huge startxref (999999999), xref intact | **1×1, no text** | 612×792 + text |
| huge startxref, xref zeroed | **1×1, no text** | 612×792 + text |
| 4096 B leading garbage, xref intact | **1×1, no text** ("can't find PDF header") | 612×792 + text |
| 4096 B leading garbage, xref zeroed | **1×1, no text** | 612×792 + text |
| 8192 B plain junk after EOF | OK (qpdf reconstructs) | 612×792 + text |

Biggest gap: whenever qpdf had to reconstruct the xref (bad/missing startxref, header
beyond window, trailing fake tail), the reconstruction scan registered fake headers
from stream payload / trailing garbage, and the fake `3 0 obj` shadowed the real page —
repair reported FIXED/usable while silently replacing the page and losing its content.

## Fix

New package-private `SalvageScan.normalize(byte[])` pre-pass in `PdfRepair.execute()`
(byte[] route only), running before the native core; the untouched bytes stay the
fallback if the salvaged core repair fails, so existing cascade behaviour is preserved:

1. **Truncate** everything after the last *valid* tail — `startxref <off> %%EOF` where
   `off` really points at `xref` or an `N G obj` header (fake tails pointing nowhere
   are skipped, per §7.5.5/§7.5.6 incremental-tail reasoning).
2. **Strip leading garbage** before `%PDF-` when beyond the 1024-byte header window,
   or when `startxref` demonstrably ignores the prefix.
3. **Rebuild + append** a classic xref/trailer/`startxref`/`%%EOF` when the tail is
   missing/bogus or classic-xref entries disagree with a token scan. The scan skips
   stream payload (corroborated `endstream`+`endobj`), literal/hex strings and
   comments, applies the caps above, takes the latest definition per object number,
   and recovers `/Root` (trailer, else `/Type /Catalog` search), `/Info`, `/ID`,
   `/Encrypt` refs. Xref-stream tails are trusted untouched (compressed objects a
   scan cannot see). Valid files return the identical byte[] reference — no rewrite.

`PdfRepair.repairFile` (native file route) is unchanged; see Risks.

## Discriminating tests + fixture trio

`SalvageScanRepairTest` (5 tests), reopening output with **PDFBox** and asserting
page count, MediaBox 612×792 and extracted text `probe page` — assertions that fail
on origin/main despite `isUsable()` being true there:

- `rp02-fake-headers-in-stream-xref-zeroed.pdf`
- `rp02-garbage-after-eof-fake-tail.pdf`
- `rp02-leading-garbage-huge-startxref.pdf`

(fixtures under `jpdfium/src/test/resources/pdfs/repair/`, regenerated by
`SalvageScanRepairTest.main` / `writeFixtures`). Plus: valid file left reference-identical,
and huge-startxref + zeroed-xref in-memory variant.

## Verification (headless, 1 test JVM fork per run)

- `./gradlew :jpdfium:test --tests "*SalvageScanRepairTest*" --tests "*PdfRepairTest*"`
  → SalvageScanRepairTest 5/5 pass; PdfRepairTest 21 pass, 1 skip (pre-existing PDFio assumption).
- `./gradlew :jpdfium:integrationTest --tests "*RepairCorpusIntegrationTest*"`
  → 78/78 pass; trio fixtures report CLEAN usable (previously poisoned FIXED).
- `PdfRepairFileBackedTest` (2 skipped, gated) and `PathologicalCorpusTest` (1 skipped, gated): no failures.

**Environment caveat (important):** this fresh worktree had no matching natives.
Local verification used the published `jpdfium-natives-darwin-arm64` **1.3.0** set
(bridge ABI 2) with a *temporary, uncommitted* `EXPECTED_ABI_VERSION = 2` bump in
`JpdfiumLib`, reverted before commit (`git diff` excludes it; committed code expects
ABI 1 per `jpdfium.h` on this branch). The qpdf linked in that published bridge may
differ slightly from main's vendored qpdf, so probe numbers are representative, not
bit-identical to CI. CI must build ABI-1 natives from this tree and re-run the suites
above; the Java fix itself is bridge-version independent.

## Changed files

- `jpdfium/src/main/java/stirling/software/jpdfium/doc/SalvageScan.java` (new)
- `jpdfium/src/main/java/stirling/software/jpdfium/doc/PdfRepair.java` (pre-pass wiring)
- `jpdfium/src/test/java/stirling/software/jpdfium/doc/SalvageScanRepairTest.java` (new)
- `jpdfium/src/test/resources/pdfs/repair/rp02-*.pdf` (fixture trio, new)
- `subagents/rp02-salvagescan/REPORT.md` (this file)

## Remaining risks / follow-ups

- File-backed `repairFile` route bypasses the Java pre-pass (native qpdf only);
  plain-junk cases already recover there, fake-poisoned rebuilds would need a
  bytes-level equivalent or a native-side scan.
- Xref-stream files with bogus tails are trusted, not rebuilt (scan cannot see
  object-stream members); qpdf reconstruction remains their fallback.
- Rebuilt trailer copies only ref-valued `/Info`/`/Encrypt` and the `/ID` array;
  exotic trailer keys are dropped on the rebuild path only (fallback bytes untouched).
- A stream whose payload contains `endstream`+`endobj` look-alikes *and* whose real
  terminator is missing can still desynchronize the scan; accepted best-effort limit.
