# jp20 - Image extraction API fidelity

Status: **complete**. Branch `fix/jp20-imgapi-inventory` (worktree `~/IdeaProjects/wt-jp20-imgapi`, base `af02f44e2`).
Truth: MuPDF 1.28.5 `mutool extract` + 72-dpi `mutool draw` renders (`mutool_truth.py`, `mutool-out/truth.json`).
Corpus: 22 pikepdf-built zoo PDFs (`gen_zoo.py`, `zoo/`, each page sized to the image in points so renders are 1:1).

## APIs inventoried

| API | Surface |
|---|---|
| `PdfImageExtractor.extract(rawDoc, rawPage, page)` | list+extract per page (raw handles; no `PdfDocument`-level wrapper exists) |
| `PdfImageExtractor.stats(rawPage)` | counts, raw-byte total, first-filter breakdown |
| `ExtractedImage` record | dims/bpp/cs/filter/bounds/raw/decoded, `toBufferedImage()`, `save()`, `suggestedExtension()` |
| `PdfImageDpiReport.analyze(doc)` | per-image pixel size + effective DPI |
| `PdfStructureEditor` (consumer) | figures from extractor bounds |

## Diagnosis (pre-fix, probe-before.txt)

1. **Raw bytes always null.** The primary `FPDFImageObj_GetRenderedBitmap` path never fetched
   `GetImageDataRaw`; raw/decoded-sample fallback was unreachable when rendering succeeded.
   `save()` therefore wrote PNG even for DCT images while `suggestedExtension()` claimed `.jpg`
   (docs/images.md promised "a JPEG comes out as JPEG" - false).
2. **Metadata lies.** Rendered path forced `bpp=32`, `colorSpace=DEVICE_RGB` for every image
   (gray, CMYK, 1-bit, 16-bit, Indexed all misreported).
3. **Pixels were placement-rendered, not stored.** `GetRenderedBitmap` applies the placement
   matrix: flipped/rotated placements returned transformed pixels (diff vs stored = 100% of pixels).
4. **SMask RGB destroyed.** Rendered bitmap is premultiplied: RGB = 0 wherever alpha = 0.
   MuPDF extract preserves the base image (separate mask file).
5. **Form-nested images invisible.** Top-level `FPDFPage_CountObjects` only; `extract` and `stats`
   returned 0 for an image inside a form XObject (MuPDF extracts it).
6. **Only first filter reported** (and PDFium reports only `FlateDecode` for ASCII85+Flate -
   it strips ASCII85, raw length 491 = the zlib part, not the 616-byte stored stream).
7. Fallback `decodedBytes` (stored samples) was incompatible with `toBufferedImage()`'s BGRA
   assumption for non-32bpp spaces (unreachable pre-fix, fixed by provenance flag).

## Fix

- `PdfImageExtractor`: metadata first (true cs/bpp; bpp corrected from decoded-sample length for
  DeviceCMYK/gray16 where PDFium metadata under-reports 24; codestream filters excluded);
  **always** fetch `rawBytes`; `decodedBytes` = `FPDFImageObj_GetBitmap` normalised bitmap in
  stored orientation (palette expanded, `/Decode` applied, CMYK→RGB, SMask excluded);
  new `renderedBytes` = old BGRA rendered content; new `filters` list + `hasTransparency`;
  form XObject recursion (depth 32, cycle-guarded) in `extract` and `stats`;
  new hard pixel ceiling (`JpdfiumLib.HARD_MAX_RENDER_PIXELS` when `maxRenderPixels=0`) before bitmap copies.
- `ExtractedImage`: +4 record components with a deprecated 11-arg compatibility constructor;
  `toBufferedImage()` interprets by provenance (normalised vs stored samples) and uses ARGB for
  gray (TYPE_BYTE_GRAY gamma-shifted mid-grays on `getRGB` - caught by probe, diff mean 48→0);
  `save()` writes raw bytes for `.jpg` **and** `.jp2`.
- `PdfImageDpiReport`: form recursion.
- `docs/images.md`: byte-field semantics table.

## Per-image verdicts (probe-before → probe-after; diffs vs MuPDF 72-dpi render)

| Case | Dims | cs before→after | bpp after | Raw after | decoded fmt | diff decoded vs render (max/mean) | diff rendered vs render | Verdict |
|---|---|---|---|---|---|---|---|---|
| 01 flate RGB8 | 16×16 ✓ | RGB→RGB | 24 | zlib 491B | BGR 768B | 0 / 0.00 | 0 / 0.00 | PASS (was cs-ok by luck, raw missing) |
| 02 flate Gray8 | ✓ | RGB→**Gray** | 8 | 267B | gray8 256B | 0 / 0.00 | 0 / 0.00 | FIXED |
| 03 flate CMYK8 | ✓ | RGB→**CMYK** | 32* | 275B | BGR conv. | 15 / 0.68 (12% px>2) | 15 / 0.68 | FIXED metadata; CMYK→RGB conversion differs from MuPDF (both approx.; MuPDF extract keeps CMYK PAM, samples recoverable via rawBytes) |
| 04 flate Gray1 | ✓ | RGB→**Gray** | 1 | 15B | gray8 256B | 0 / 0.00 | 0 / 0.00 | FIXED |
| 05 CCITT G4 | 100×100 ✓ | RGB→**Gray** | 1 | 41B | gray8 | 0 / 0.00 | 0 / 0.00 | FIXED (decodes) |
| 06 DCT RGB | ✓ | RGB→RGB | 24 | **JPEG 696B = embedded = MuPDF extract (md5 e54cfd…)** | BGR | 0 / 0.00 | 0 / 0.00 | FIXED (save() now byte-identical JPEG; was PNG-in-.jpg) |
| 07 DCT CMYK | ✓ | RGB→**CMYK** | 24† | Adobe JPEG 2020B, save==raw | BGR conv. | 3 / 0.42 | 3 / 0.42 | FIXED (MuPDF extract chooses PAM; raw-preserving choice documented) |
| 08 JPX RGB | ✓ | RGB→**UNKNOWN**‡ | 24 | JP2 codestream 375B, save==raw | BGR | 0 / 0.00 | 0 / 0.00 | FIXED bytes (MuPDF transcodes JPX→PNG on extract; cs UNKNOWN is PDFium metadata for JPX) |
| 09 JBIG2 | 100×100 ✓ | RGB→**Gray** | 1 | 86B | gray8 | 0 / 0.00 | 0 / 0.00 | FIXED (decodes) |
| 10 ASCII85+Flate | ✓ | RGB→RGB | 24 | 491B (PDFium strips A85) | BGR == 01 | 0 / 0.00 | 0 / 0.00 | Pixels PASS; filter list shows only FlateDecode (PDFium limitation, pinned) |
| 11 RunLength Gray8 | ✓ | RGB→**Gray** | 8 | 259B | gray8 | 0 / 0.00 | 0 / 0.00 | FIXED |
| 12 SMask RGB | ✓ | RGB→RGB, transp=true | 24 | 17B | BGR, red preserved | 255 / 85.00§ | 255 / 127.50§ | FIXED stored pixels (MuPDF: base PNG + separate mask PNG); §render composites on white, bitmaps do not |
| 13 ImageMask | ✓ | RGB→UNKNOWN, transp=true | 1 | 15B | stencil gray8 == MuPDF extract L | 255 / 212.50§ | 255 / 127.50§ | FIXED stencil semantics (was red-shape render); §by design vs render |
| 14 Inline RGB | ✓ | RGB→RGB | 24 | 768B stored samples | BGR | 0 / 0.00 | 0 / 0.00 | PASS - JPDFium sees inline images; MuPDF extract skips them (granularity diff, pinned) |
| 15 Form-nested | ✓ | -→RGB | 24 | 36B | BGR | 0 / 0.00 | 0 / 0.00 | FIXED (was 0 images; MuPDF extracts 1) |
| 16 Duplicate ×3 | ✓ | RGB→RGB | 24 | identical per placement | identical | 0 / 0.00 | 0 / 0.00 | PINNED per-placement (MuPDF dedups to 1 file by xref) |
| 17 Flipped | ✓ | RGB→RGB | 24 | 491B | **stored** == 01 | 255 / 68.00 vs render (by design) | 0 / 0.00 | FIXED orientation (was placement-transformed) |
| 18 Rotated 90° | ✓ | RGB→RGB | 24 | 491B | **stored** == 01 | 255 / 82.88 vs render (by design) | 0 / 0.00 | FIXED orientation |
| 19 Decode [1 0] Gray | ✓ | RGB→**Gray** | 8 | 28B | BGR-replicated inverted | 0 / 0.00 | 0 / 0.00 | FIXED metadata |
| 20 Indexed RGB | ✓ | RGB→**Indexed** | 8 | 24B | BGR palette-expanded | 0 / 0.00 | 0 / 0.00 | FIXED |
| 21 Gray16 | ✓ | RGB→**Gray** | 16* | 353B | BGR-replicated | 1 / 1.00 | 1 / 1.00 | FIXED bpp; ±1 systematic (PDFium truncates 16→8, MuPDF rounds) |
| 22 Flate+Predictor | ✓ | RGB→RGB | 24 | 499B | BGR == 01 | 0 / 0.00 | 0 / 0.00 | PASS (was raw-missing only) |

`*` derived from decoded-sample length (PDFium metadata says 24). `†` DCT excluded from derivation (decoded length = codestream). `‡` PDFium returns cs=0 for JPX.

Pre-fix diffs vs MuPDF render were 0 for most rows because pre-fix pixels *were* the render -
the failures were metadata/raw/visibility/orientation, above. Full matrices: `probe-before.txt`, `probe-after.txt`.

## Verification

- Repro-first discrimination (stash-free): fidelity test written against the pre-existing API only,
  run before any fix: **14 of 15 tests FAILED** (duplicates pin passed). After fix: **18/18 pass**
  (`./gradlew :jpdfium:integrationTest --tests "stirling.software.jpdfium.jp20.PdfImageExtractorFidelityTest"`),
  including 3 tests for the new API added with the fix.
- Regressions: `PdfStructureEditorTest`, `PdfImageLosslessTest` pass in the same run.
- Pixel evidence: `probe-before.txt` → `probe-after.txt` (diffs vs MuPDF renders; gray8 mid-gray
  gamma regression caught by probe and fixed, mean 48.54→0.00).

## Remaining risks / documented non-parity

- JPX colour space reports UNKNOWN (PDFium metadata); ASCII85/ASCIIHex filters are stripped by
  PDFium from both filter list and raw bytes - byte-exact file-stream recovery is impossible via PDFium.
- DeviceCMYK→RGB conversion differs from MuPDF (max 15, mean 0.68 on case 03); raw CMYK samples
  remain available via `rawBytes` + flate decode by the caller.
- Gray16→8 truncation ±1 vs MuPDF rounding.
- Form-nested `bounds()`/`objectIndex()` are form-local; `PdfStructureEditor` figure bounds for
  nested images inherit this.
- Per-placement reporting (duplicates, inline) intentionally differs from `mutool extract` granularity.
- bpp derivation heuristic assumes whole-sample decoded lengths; exotic packings fall back to native metadata.
- Windows 32-bit `unsigned long` fill-handle widths are pre-existing and unchanged.

## Repro

```bash
python3 subagents/jp20-imgapi/gen_zoo.py          # rebuild zoo PDFs
python3 subagents/jp20-imgapi/mutool_truth.py     # MuPDF extract + renders into mutool-out/
cp subagents/jp20-imgapi/probes/ImgProbe*.java jpdfium/src/test/java/stirling/software/jpdfium/jp20/
JP20_LABEL=after ./gradlew :jpdfium:run -PmainClass=stirling.software.jpdfium.jp20.ImgProbe
./gradlew :jpdfium:integrationTest --tests "stirling.software.jpdfium.jp20.PdfImageExtractorFidelityTest"
```

Generated renders/extractions under `mutool-out/` were deleted after capture (truth.json retained);
natives for local runs were copied from the main clone's `native/dist/darwin-arm64/` (gitignored).
