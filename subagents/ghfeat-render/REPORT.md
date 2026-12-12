# GH-FEATURE 4/10: Rendering fidelity (GH patterns → JPDFium + SOC)

Date: 2026-12-12. JP worktree `~/IdeaProjects/wt-ghfeat4-jp` @ ecc36904e,
SOC worktree `~/IdeaProjects/wt-ghfeat4-soc` @ f841530f. Dirty main checkouts
untouched. Note: `subagents/exp-render/REPORT.md` cited in the task does not
exist in this checkout (only dos/exp-*/jp20-* are present), so "don't duplicate"
was honoured by probing fresh classes and recording negatives explicitly.

Oracles: MuPDF (`mutool draw -r 72`), Poppler (`pdftoppm -r 72`), Ghostscript
for spot checks. JPDFium probe renders full 200×200 pt pages, cells sampled at
centres. Probe generator + raw output: `probes/gen_cases.py`, `probes/jpdfium.txt`,
`probes/RenderProbe.java`, PNGs in `probes/out/`.

## GH issue patterns scanned

| pattern | source |
|---|---|
| Blend modes over empty area blend with white | #2970 |
| Blend in isolated DeviceCMYK group computed in RGB (Ghent 16.2) | #3776 |
| Knockout/isolation groups unsupported | pdf.js (Apryse guide), hayro docs |
| SMask/global-alpha loss (box shadows) | pdf.js #16287/#14175 |
| Shading pattern with blend (`sh`) | pdf.js #10262 |
| Tiling pattern artwork beyond step clipped; BBox≫step panic/white | #1770, PR #5237 |
| PDFium blend rendering (ColorDodge/Overlay/Difference…) | Chromium 42270073 (Won't Fix) |
| Tr 7 clip text missing from extraction/find | #3109 |
| Patterns not rendered (case 1571) | MuPDF #703044 (Sumatra forum) |
| Overprint, spot colours missing | pdf.js Apryse guide |
| JPX/JBIG2 huge-declared-dimension bombs | (dos agent corpus, this repo) |

## Probe matrix (JPDFium pre-fix opaque vs MuPDF; transparent JPDFium noted)

Cells A(50,150) B(150,150) C(50,50) D(150,50) PDF pt. "FIXED" = post-fix.

| case | cell | expected (MuPDF) | JPDFium pre-fix opaque | verdict |
|---|---|---|---|---|
| blend_empty | A Screen green/empty | #00FF00 | #FFFFFF (transparent: #00FF00) | **FIXED (branch 1)** |
| blend_empty | B Screen green/red | #FFFF00 | #FFFFFF (transparent: #FFFF00) | **FIXED** |
| blend_empty | C Difference green/empty | #00FF00 | #FF00FF (transparent: #00FF00) | **FIXED** |
| blend_empty | D Overlay blue/empty | #0000FF | #FFFFFF (transparent: #0000FF) | **FIXED** |
| groups_iso_ko | A isolated Screen green | #00FF00 | #00FF00 | match |
| groups_iso_ko | C knockout group | #FF00FF | #FFFFFF (also transparent+PRINT) | native PDFium divergence, unfixed |
| cmyk_group_diff | A CMYK iso group Difference | #00A650 | #CA1D6C | native divergence (same class as #3776), unfixed |
| overprint | A OP/OPM1 magenta over cyan | #ED1C24 | #ED028C (magenta replaces) | native: overprint ignored, unfixed |
| tiling_beyond_step | A/B/C/D | red/blue/white/red | identical | match (hayro class does not apply to PDFium) |
| shading (axial+radial, pattern+`sh`) | all | - | all within ±3 | match |
| smask (luminosity) | gradient over red | #807E00 | #7F8000 | match (~1 LSB) |
| clip_eo (W* even-odd, nested) | all | - | identical | match |
| annot_square | red Square annot | #FF0000 | #FF0000 in default render | match: default flags already include ANNOT (negative) |
| img_decode_inv | Decode [1 0] | black | black | match |
| colour | CMYK swatches A/B/C | #ED1C24/#00A550/#524A48 | #EE1D23/#00A54F/#524A47 | match (±1); D Separation cell was malformed in probe 1 (see below) |
| type3 | d1 'A' own red vs text blue | blue (both engines) | blue | agreement (both ignore d1 colour; not a JP-vs-Mu split) |
| tr7clip (JP extraction) | CLIP/INVISIBLE3/VISIBLE0 | - | all extracted by PDFium | JP text path OK; SOC was not (branch 2) |

Separation follow-up probe: generator emitted a tint function MuPDF rejects
("too few sample function dimension sizes"); JP rendered no paint (white).
Classified generator-invalid, not counted as an engine finding.

JBIG2/JPX valid-stream rendering was not newly probed (no encoder available
in-lane); corrupt/huge-declared cases are already covered by the dos corpus
(graceful). ICCBased was not probed (no profile in-lane).

## Branch 1 (JPDFium): fix/ghfeat-render-blend-white-backdrop

Root cause: opaque renders filled the bitmap white *before* PDFium painted
(`native/bridge/src/jpdfium_render.cpp:367`, Java mirror in
`JpdfiumLib.renderPageImage` fill `0xFF`). PDFium then blends against that
white as if it were page content. Spec: page group backdrop is transparent;
composite over paper afterwards.

Fix (Java wrapper only, no native rebuild): `JpdfiumLib` now always renders
onto a transparent backdrop (negative-dpi bridge mode) and composites over
white afterwards for opaque output: in `renderPage` (byte[]), `renderPageView`
(in-place segment), and `renderPageImage` (int raster). The bridge's
opaque-mode default flags (ANNOT|LCD_TEXT) are preserved explicitly via
`effectiveRenderFlags`. Same-formula compositing as `RenderResult.toFrame`.

Remaining native white-fill sites with the same class (not fixed here; need a
bridge rebuild to test): `jpdfium_render.cpp:710` (flatten-page-to-image bake),
`jpdfium_redact_pattern.cpp:297` (redaction pattern bake).

Fixtures: `synth/blend-white-backdrop/` (input.pdf 2 pages × 4 blend cells,
MuPDF+Poppler+post-fix JPDFium PNGs, README table). Test:
`jpdfium/src/test/java/stirling/software/jpdfium/BlendWhiteBackdropTest.java`
(3 tests: opaque pixels both pages, renderer+PNG-encode agreement, alpha
invariants). Discrimination: base ecc36904e + test only, `--no-build-cache` →
2/3 fail (`cell A R: expected 0 got 255`), transparent test passes pre-fix.

## Branch 2 (SOC): fix/ghfeat-render-cliptext-tr7

Root cause: `GlyphCollector.processTextPosition` marked `NEITHER_CLIP` (Tr 7)
invisible → `PageReader.hidden` (OCR-layer list) → clip-filled title text
(gradient/image titles: Tr 7 glyphs, then fill/shading/image through the clip)
lost from TXT/DOCX/EPUB. MuPDF extracts it iff a paint follows in scope.

Fix: Tr 7 glyphs are provisionally hidden and promoted to visible when a
painting operator (path fill/stroke, `sh`, `Do`) occurs at the same or deeper
q/Q nesting; restore out of scope drops them back to hidden. `clippedAway` now
also checks prior clips for NEITHER_CLIP (NEITHER/Tr 3 unchanged). Limitation:
promotion by later *text* (Tr 0 overpaint) is not tracked, and /ActualText
span-merging a pending glyph orphans its promotion (identity-tracked).

Fixtures: `synth/cliptext-tr7/` in SOC worktree (input.pdf + nopaint/tr0
controls, MuPDF/JPDFium PNGs, before/after SOC txt). Tests:
`ClippedTextTest.clipTextPaintedThroughIsVisible` (+2 scope controls).
Discrimination: base f841530f + tests only, `--no-build-cache` → painted-through
test fails (`expected <TitleBody> but was <Body>`), controls pass.
CLI check post-fix: v2 fixture → `CLIP\nVISIBLE0`; nopaint fixture → `VISIBLE0`.

## Verification

- JP targeted (BlendWhiteBackdrop + PdfRenderer + ProgressiveAndQualityRender):
  BUILD SUCCESSFUL (`:jpdfium:spotlessApply` run first; full suite below ran on
  the formatted tree).
- SOC targeted (ClippedTextTest): BUILD SUCCESSFUL.
- JP full `:jpdfium:test`: 1487 tests, 540 skipped (platform-gated), 1 failure:
  `SaveTransportTest.saveToChannelMatchesSaveBytes` (byte diff at index 1498 of
  two saves of minimal.pdf). Reproduced identically on unmodified base
  ecc36904e in the discrimination worktree → pre-existing, unrelated to this
  change. BlendWhiteBackdropTest 3/3 green in the full run.
- SOC full `:core:test`: 533 tests, 0 failures, 1 skipped. BUILD SUCCESSFUL.
- Discriminations (second temp worktrees, `--no-build-cache`, no stash):
  JP base+test → 2/3 fail as above; SOC base+test → painted-through test fails.
- No PRs/comments made. Branches pushed to forks only.

## Unfixed catalogue (native PDFium, needs upstream/bridge work)

1. Knockout transparency groups: white cell vs MuPDF magenta (also breaks in
   transparent and PRINT modes → not the white-fill bug).
2. Isolated DeviceCMYK group blend computed in RGB space (Ghent 16.2 class).
3. Overprint (OP/op/OPM) ignored in all modes incl. PRINTING flag.
4. Bridge-level white pre-fill also in flatten-to-image and redaction bakes.

Status: complete.
