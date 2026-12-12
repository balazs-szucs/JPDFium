# jp20 - Flatten forms correctness

Branch: `fix/jp20-flatten-audit` (base `af02f44e2`). Fix commit: see git log on branch.
Worktree: `~/IdeaProjects/wt-jp20-flatten`. Repro harness: this directory
(`gen_corpus.py`, `analyze.py`, `corpus/`, `probe/FlattenJp20ProbeTest.java`, `results.json`).

## Inventory (flatten API exists - no design note needed)

| Entry | Path | Native |
|---|---|---|
| `PdfDocument.flatten()` / `flatten(mode[,dpi,includeNonPrintable])` | doc-wide | `jpdfium_doc_flatten_annotations_display` (ANNOTATIONS) / bake + raster + `doc_rebuild_clean` (FULL) |
| `PdfDocument.flattenPage(i[,mode,dpi])` | per-page | `jpdfium_page_flatten[_display]` / `convertPageToImage` (FULL) |
| `PdfPage.flatten()` / `flatten(mode,dpi)` | per-page handle | `jpdfium_page_flatten[_display]` / Java render+JPEG (FULL) |
| `transform.PageOps.flatten*` | delegates to above | - |
| `JpdfiumCli flatten` | `PdfPage::flatten` per page | - |
| Internal callers of `PdfPage.flatten()` | `PdfRedactor`/`RedactionSession` (option), `PdfLayers` (raster bake), `PdfSecurity` (`doc.flatten(ANNOTATIONS)`) | - |

Native bridge: `native/bridge/src/jpdfium_redact.cpp` `flattenPage()` wraps
`FPDFPage_Flatten(FLAT_NORMALDISPLAY)`; `displayOnly=true` clears NoView flags
(bakes no-view markup), `false` removes undisplayed (NoView|Hidden) annots first.
Appearance-safety qpdf guard exists (malformed-AP pages fail closed).

## Method (PROVE rule)

Corpus: 17 pikepdf-generated cases + 4 bundled fixtures (`all_form_fields`,
`click_form`, `combobox_form`, `text_form`). Probe (`probe/FlattenJp20ProbeTest.java`,
integration test, run with `-Djpdfium.test.jp20corpus/-Djpdfium.test.jp20out`)
flattens each case 4 ways: `docann` (`flatten(ANNOTATIONS)`), `pageann`
(`flattenPage(ANNOTATIONS)` loop), `docfull` (`flatten(FULL,150)`), `pagefull`
(`PdfPage.flatten(FULL,150)`). Analysis (`analyze.py`): MuPDF render
(`mutool draw -r 150`) pixel-diff % before-vs-after (pixel = max-channel diff >16),
pdftotext token recall, pikepdf structural walk (/AcroForm fields, /Annots,
Sig /V+/ByteRange, dangling field-kids), `qpdf --check`.

## Findings

### F1 (fixed, Java) - per-page ANNOTATIONS ≠ doc ANNOTATIONS; orphan AcroForm
`flattenPage(ANNOTATIONS)` and `PdfPage.flatten()` used the non-display native
(remove-undisplayed), contradicting their own javadoc ("including no-view
markup") and the doc path. Removing a NoView/Hidden widget that way also left
its field orphaned in /AcroForm with dangling /Kids.
Fix: both now use `pageFlattenDisplay` (the doc contract). Existing test
`annotationsBatchMatchesPerPage` only compared annot counts, so it never caught
the pixel divergence.

### F2 (fixed, Java) - signed documents silently destroyed by flatten
Pre-fix, ANNOTATIONS flatten of a signed doc (`11_sig_signed_plus_text`):
pixdiff 0.0% (seal baked as static text), but /AcroForm gone → Sig field,
/V, /ByteRange, /Contents all deleted, no trace. FULL likewise (rebuild-clean).
Native has no selective flatten to spare the Sig widget.
Fix: fail closed. All flatten entry points (`PdfDocument.flatten*`,
`flattenPage`, `convertPageToImage`, `PdfPage.flatten*`, hence PageOps/CLI)
throw `JPDFiumException` when any signature field reports `signed=true`
(`signatureDetails(i).signed()`; `signatureCount()` alone also counts unsigned
Sig fields, and unreadable details fail closed). Unsigned Sig fields do not
block (nothing to invalidate; field removed like others - documented).

### F3 (fixed, Java) - `PdfPage.flatten(FULL)` lost widget values + dangling AcroForm
Pre-fix page-FULL rendered without baking appearances first (values missing;
e.g. radio pixdiff 0.31% vs doc-FULL 0.08%) and replaced the page without
rebuild-clean, leaving /AcroForm fields dangling to removed widgets on every case.
Fix: bake via `flattenForDisplay()` first (mirroring `convertPageToImage`), then
**close and reopen the page before rendering** - same-instance renders after an
in-place native flatten are stale (proven: PDFBox fixture dark=0 same-page vs
298 reopened; corpus dark=462 stale vs 704 reopened). Single-page docs then run
`docRebuildClean` (mirrors batch FULL) so no AcroForm dangles.
Residual: multi-page page-FULL still leaves that page's fields dangling in
/AcroForm (rebuild-clean would drop other pages' unbaked annots). Needs a
native/qpdf AcroForm-prune - diagnosis only.

### F4 (native diagnosis, not fixed) - widgets without /AP lose their value
`02/03/15/16` (text /V set, no /AP; incl. field-level /DA+/DR and
/NeedAppearances variants) and bundled `combobox_form` (/V=Banana, no AP):
MuPDF/poppler generate and show the value; PDFium `FPDFPage_Flatten` bakes only
existing appearances and drops the widget → value invisible and unextractable
after flatten in ALL modes (pixdiff ≈ text area, recall 0/1). qpdf-clean, silent.
Native fix needed: generate widget appearances (NeedAppearances semantics)
before flatten. Java-side pre-fill regeneration was rejected: no AP-existence
query, re-fill-all risks radio/choice/export-value semantics.

### F5 (native notes)
- Unsigned Sig widget AP is regenerated by PDFium on bake (case 10 pixdiff
  0.15%, text still extracted) - pixel-identical claim fails for unsigned-sig
  appearances only.
- `convertPageToImage` bakes via `flattenForDisplay`, whose native variant
  actually bakes NoView markup (naming inverted vs its javadoc): per-page FULL
  may include NoView content while doc-FULL excludes it. Pre-existing; noted,
  not changed (page-FULL now mirrors `convertPageToImage`).
- `PdfSelectiveFlatten.flatten(rawPage, types)` removes annots without baking
  APs (widgets of selected type are deleted, values lost); raw-handle API has
  no Sig guard possible. Same-class residual, out of scope.
- FULL mode dense-fixture pixdiff 2.3–2.8% is JPEG q0.85 @150dpi (identical
  doc/page now); recall 0 by design.

## Results - pre-fix (base af02f44e2)

pixdiff% / recall (expected tokens in pdftotext). All qpdf `--check` pass pre+post.

| case | docann | pageann | docfull | pagefull | structural pre-fix |
|---|---|---|---|---|---|
| 01 text AP | 0.00 / 1/1 | 0.00 / 1/1 | 0.08 / 0 | 0.11 / 0 | pagefull: dangling AcroForm |
| 02 noAP NeedApp | 0.07 / 0/1 | 0.07 / 0/1 | 0.13 / 0 | 0.13 / 0 | **value lost (F4)** |
| 03 noAP plain | 0.07 / 0/1 | 0.07 / 0/1 | 0.12 / 0 | 0.12 / 0 | **value lost (F4)** |
| 04a checkbox on | 0.00 / 1/1 | 0.00 / 1/1 | 0.08 / 0 | 0.14 / 0 | pagefull dangling |
| 04b checkbox off | 0.00 / 1/1 | 0.00 / 1/1 | 0.06 / 0 | 0.14 / 0 | pagefull dangling |
| 05 radio Opt2 | 0.00 / 1/1 | 0.00 / 1/1 | 0.08 / 0 | 0.31 / 0 | pagefull dangling, red lost |
| 06 choice combo AP | 0.00 / 1/1 | 0.00 / 1/1 | 0.09 / 0 | 0.12 / 0 | - |
| 07 inherited /V+DA parent | 0.00 / 1/1 | 0.00 / 1/1 | 0.10 / 0 | 0.12 / 0 | pagefull dangling |
| 08 rotated 90 | 0.00 / 1/1 | 0.00 / 1/1 | 0.09 / 0 | 0.10 / 0 | pagefull dangling |
| 09 scaled AP (BBox≠Rect) | 0.00 / 1/1 | 0.00 / 1/1 | 0.14 / 0 | 0.27 / 0 | pagefull dangling |
| 10 unsigned Sig + text | 0.15 / 2/2 | 0.15 / 2/2 | 0.25 / 0 | 0.19 / 0 | Sig field removed; AP regenerated (F5) |
| 11 signed Sig + text | 0.00 / 2/2 | 0.00 / 2/2 | 0.16 / 0 | 0.20 / 0 | **Sig+/ByteRange destroyed (F2)** |
| 12 FreeText + text | 0.00 / 2/2 | 0.00 / 2/2 | 0.13 / 0 | 0.15 / 0 | - |
| 13 NoView widget + visible | 0.07 / 2/2 | 0.00 / **1/2** | 0.09 / 0 | 0.10 / 0 | pageann: orphan field (F1) |
| 14 pushbutton | 0.00 / 1/1 | 0.00 / 1/1 | 0.10 / 0 | 0.13 / 0 | pagefull dangling |
| 15/16 noAP field DA/DR | 0.08 / 0/1 | 0.08 / 0/1 | 0.14 / 0 | 0.14 / 0 | **value lost (F4)** |
| 17 hidden widget | 0.00 / 1/2* | 0.00 / 1/2* | 0.06 / 0 | 0.06 / 0 | pageann orphan field (F1) |
| all_form_fields | 0.00 | 0.00 | 2.79 | 4.51 | pagefull dangling |
| click_form | 0.00 | 0.00 | 2.31 | 2.16 | pagefull dangling |
| combobox_form | 0.09 (**Banana lost**) | same | 0.15 | 0.15 | **value lost (F4)** |
| text_form | 0.00 | 0.00 | 0.12 | 0.12 | pagefull dangling |

*17 expected includes the hidden value, correctly invisible on screen.

Passes pre-fix: ANNOTATIONS pixel-identity (0.00%) for text/checkbox/radio/
choice/inherited/rotated/scaled/FreeText/pushbutton with APs; AcroForm fully
cleaned by doc/page ANNOTATIONS on normal widgets (no dangling, qpdf ok).

## Results - post-fix (`results.json`)

- `pageann ≡ docann` on every case (pixdiff+recall identical); case 13 pageann
  now 0.07% / 2/2, case 17 clean (no orphan).
- `pagefull ≡ docfull` on every case (incl. all_form_fields 2.79%, click_form
  2.31%); no dangling AcroForm (single-page), annots [], qpdf ok everywhere.
- Case 11: all four paths **refused** with
  `JPDFiumException: refusing to flatten a signed document…`.
- Unchanged (native F4): 02/03/15/16 + combobox_form no-AP value loss;
  case 10 unsigned-Sig AP regeneration (0.15%).

## Verification

New regression test `jpdfium/src/test/java/stirling/software/jpdfium/FlattenJp20RegressionTest.java`
(real natives, `@EnabledIfSystemProperty jpdfium.integration`):

- `signedDocumentRefusesEveryFlattenPath`, `unsignedSignatureFieldDoesNotBlockFlatten`,
  `perPageFlattenBakesNoViewMarkup`, `pageFullFlattenBakesWidgetValue`.

Discrimination (stash-free, separate base worktree at `af02f44e2` + test only):
base = 3 FAIL (signed silent, NoView dropped, pageFULL dark=0 vs control 296) / 1 PASS;
fixed = 4 PASS.

Existing suites run post-fix (all pass):
`:jpdfium:integrationTest` - `FlattenApiTest`, `FormFlattenValueTest`,
`FlattenMalformedWidgetTest`, `FlattenJp20RegressionTest`,
`redact.PdfRedactorOptionsTest`, `redact.RedactionSessionTest`,
`ContentModificationTrackingTest`, `PdfSignatureDetailsTest` (+ `JpdfiumCliTest` 25 skipped by its own assumptions);
`:jpdfium:test` - `FlattenApiTest`, `ContentModificationTrackingTest`.

Repro: `python3 subagents/jp20-flatten/gen_corpus.py`, then probe test with
`-Djpdfium.test.jp20corpus=$PWD/subagents/jp20-flatten/corpus -Djpdfium.test.jp20out=$PWD/subagents/jp20-flatten/out`,
then `python3 subagents/jp20-flatten/analyze.py`. Outputs (`out/`, `work/`) deleted per lane rules.
