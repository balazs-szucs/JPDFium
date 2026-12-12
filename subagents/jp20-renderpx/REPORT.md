# jp20 - Render scale / region / progressive correctness

Expert 8/20. Base: `fork/fix/dos-render-ceilings` (`b036941ae`, render ceilings).
Branch: `fix/jp20-renderpx-probe` (see commit hashes at bottom).
Oracle: MuPDF 1.28.5 (`mutool draw -r <dpi>`), pixel-compared with `compare.py`
(same dir; pure-python PNG decode, diff = %pixels with max channel delta > 8).
Probe PDFs + JPDFium render log kept in `probe/`; bulk PNGs deleted after comparison.
New permanent test: `jpdfium/src/test/java/stirling/software/jpdfium/RenderScaleRegionProgressiveTest.java`
(integrationTest, real natives).

Engine-noise baseline (exact dims, same page): PDFium vs MuPDF rasterizers differ
on **1.2–2.2%** of pixels (>8 delta, meanAbs ≈ 1.0–1.7) from AA/font differences.
All "vs MuPDF" diffs below must be read against that baseline; scale/region bugs
would show as dimension mismatches or diffs ≫ baseline.

## 1. DPI scaling linearity

Letter page 612×792 pt (`probe/letter.pdf`):

| dpi | JPDFium | MuPDF | dims | diff% (>8) | meanAbs | maxΔ |
|---|---|---|---|---|---|---|
| 72 | 612×792 | 612×792 | match | 1.80 | 1.44 | 205 |
| 150 | 1275×1650 | 1275×1650 | match | 2.20 | 1.66 | 243 |
| 300 | 2550×3300 | 2550×3300 | match | 1.19 | 1.03 | 255 |

Odd page 555.5×777.7 pt (`probe/odd.pdf`):

| dpi | JPDFium | MuPDF | dims | diff% (>8, overlap) | meanAbs |
|---|---|---|---|---|---|
| 72 | 555×777 | 556×778 | jp = floor, mu = ceil | 5.33 | 4.04 |
| 150 | 1157×1620 | 1158×1621 | jp = floor, mu = ceil | 2.48 | 1.79 |
| 300 | 2314×3240 | 2315×3241 | jp = floor, mu = ceil | 1.33 | 1.05 |

Verdict: JPDFium dims are **exactly** `max(1, floor(pt·dpi/72))` on all three
paths (`renderAt`, `renderImage`, `RenderOptions`) at 72/150/300 dpi, and
linearity holds (555→2314 px, ratio 4.169 vs 300/72=4.167, truncation only).
MuPDF uses ceil instead of floor - a documented convention difference
(JPDFium matches PDFBox/pdf.js truncation, see `measure_raster_target`);
the +1px/side explains the inflated odd-page overlap diffs at low dpi.
No drift.

## 2. Region / clip rendering

There is **no sub-region/clip render API**: `renderInto(w,h)` scales the whole
page to exactly w×h (no offset, no clip). Region rendering in practice =
CropBox-restricted page render, or cropping a full render. Both probed:

| case (150 dpi) | result |
|---|---|
| CropBox (96,192,300×300) render vs full-page crop at exact pixel offset (200,625) | **34 px differ / 0.0087%**, maxΔ 18 - float-scale AA noise only, no drift |
| CropBox (100,200,300×300) render vs full-page crop (fractional ⅓px origin) | 0.62% diff, maxΔ 250 - inherent resampling of AA/text at fractional offset, not misalignment |
| JPDFium CropBox render vs MuPDF CropBox render (625×625) | dims match, 1.21% diff (≈ engine baseline) |

Verdict: region renders align with full-page crops; only subpixel-origin AA
resampling differs, as in any rasterizer. `renderInto` javadoc now states the
full-page-scale semantics explicitly.

## 3. Progressive rendering

150 dpi, 1275×1650, `RenderQuality.SCREEN`, vs one-shot `renderAt(SCREEN)`:

| mode | diffPx | opaque-in-both diff | maxΔ |
|---|---|---|---|
| caller buffer unfilled (zeroed) | 162086 / 2103750 (7.70%) | **0** | 255 |
| caller buffer pre-filled 0xFF | **0 / 2103750 (0.0000%)** | 0 | 0 |
| `renderInto` pre-filled 0xFF | **0 / 2103750 (0.0000%)** | 0 | 0 |

Verdict: **no seams, no channel swap, no tile artifacts** - final progressive
image is byte-identical to one-shot when the buffer starts from the same
background. The unfilled diff is entirely page-background pixels
(transparent-black vs one-shot's opaque-white fill; 0 differing pixels where
both are opaque). This fill-contract asymmetry is now documented on
`PdfPage.startProgressiveRender` / `renderInto` (behaviour unchanged - covered
pixels identical either way; callers wanting one-shot parity pre-fill 0xFF).

## 4. Rotated pages

`probe/rot{0,90,180,270}.pdf` (letter, `/Rotate`), 150 dpi vs MuPDF:

| rot | reported size | JPDFium | MuPDF | diff% |
|---|---|---|---|---|
| 0 | 612×792 | 1275×1650 | 1275×1650 | 2.20 |
| 90 | 792×612 | 1650×1275 | 1650×1275 | 2.19 |
| 180 | 612×792 | 1275×1650 | 1275×1650 | 2.16 |
| 270 | 792×612 | 1650×1275 | 1650×1275 | 2.20 |

Verdict: no rotation drift; diffs equal the rot-0 engine baseline.
Arbitrary-angle rendering is not offered (PDF `/Rotate` is restricted to
multiples of 90°, and `PdfPageGeometry.setRotation` enforces that); a matrix
render API would be a new feature, not a correctness fix.

## 5. UserUnit - BUG (native-bound, not fixed here)

`/UserUnit 2.0` letter page (`probe/userunit2.pdf`), 72 dpi:

| | dims |
|---|---|
| JPDFium | **612×792** (UserUnit ignored) |
| MuPDF | **1224×1584** (= 612·2 × 792·2) |

`getUserUnit()` correctly returns 2.0, but `size()` and all renders use
`FPDF_GetPageWidth/Height`, which ignore `/UserUnit`; content renders at half
the correct linear scale (93.2% pixels differ vs MuPDF).

Fix location (requires native bridge rebuild, hence native-bound):
`measure_raster_target(FPDF_PAGE, dpi)` in `native/bridge/src/jpdfium_render.cpp`
must multiply by the page user unit (symbol `EPDF_GetPageUserUnitByIndex` is
exported by libpdfium; bridge PageWrapper carries the document/page index),
with parity in Java `checkRenderBounds`/`renderPageImage` (pageWidth0) and the
`RenderOptions` caller-supplied-size path. The correct-expectation test is
committed but `@Disabled` with this pointer; re-enable on the native fix.
(Note: `size()`/text coordinates in unscaled points should stay as-is -
PDFBox parity - only raster measurement scales.)

## 6. Huge-page render ceilings (dos branch verification + 1 fix)

Hard ceiling 268,435,456 px. Before/after (stash-free discrimination: same test
run pre-fix fails, post-fix passes):

| path | before (`b036941ae`) | after (this branch) |
|---|---|---|
| `PdfiumBuffers.allocateRenderBuffer(20000,20000)` | **no refusal - 1.6 GiB arena allocated** (test failure "nothing was thrown") | refused in 3 ms, hard-ceiling message |
| `startProgressiveRender(20000×20000)` into small buffer | refused (ceiling) | refused (ceiling) |
| `renderInto(20000×20000)` | refused | refused |
| huge page 20000×14400 pt `renderAt(72)` | refused (~0 ms) | refused (~0 ms) |
| huge page `RenderOptions` 72 dpi | refused | refused |
| configured cap 1,000,000 px: allocate / renderAt(300) / progressive | refused | refused |

Root cause of the one gap: `allocateRenderBuffer` checked only the configured
`jpdfium.maxRenderPixels` and skipped the check entirely when it was 0
("unlimited"), allocating before any later path could refuse. Fix: check
`JpdfiumLib.renderPixelCap()` (configured bound, else hard ceiling) - same
effective cap every other path uses (`PdfiumBuffers.java`).

## 7. Memory per megapixel (sanity)

Letter page, `renderAt`, heap retained after render (incl. transient overhead):

| dpi | size | MP | render ms* | retained MB/MP | byte[] MB/MP |
|---|---|---|---|---|---|
| 72 | 612×792 | 0.48 | 8 | 6.49 | 4.00 |
| 150 | 1275×1650 | 2.10 | 9 | 5.45 | 4.00 |
| 300 | 2550×3300 | 8.42 | 142 | 4.41 | 4.00 |

\* indicative only (shared machine, lane contention). The retained array is
exactly 4 B/px on every path; retained-heap/Mp converges to the array size as
MP grows - no superlinear blowup.

## Verification

- `./gradlew :jpdfium:integrationTest --tests "*RenderScaleRegionProgressiveTest*"` - PASS (1 disabled: UserUnit, above)
- Regression lane: `DosCeilingTest`, `ProgressiveAndQualityRenderTest`,
  `PdfiumDomainTest`, `RenderBoundsTest`, `PdfiumBufferReclamationTest` - PASS
- MuPDF oracle table regenerated via `compare.py` (output in `mupdf-compare.txt`)

## Native-bound list

1. **UserUnit-scaled raster measurement** (§5) - bridge rebuild required.
2. Arbitrary-angle/matrix region rendering - feature absence, not a defect (§2, §4).

## Branches / hashes

- Base `b036941ae` (`fork/fix/dos-render-ceilings`)
- This branch `fix/jp20-renderpx-probe`: `51dd814e0` (fix + tests + this report/repros). Pushed to fork `balazs-szucs/JPDFium`. No PR.
