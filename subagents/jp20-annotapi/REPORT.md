# JP20 - Annotation API completeness

Status: **complete (Java-side gaps fixed; one native subtype gap diagnosed, not fixable in Java)**
Branch: `fix/jp20-annotapi-zoo` · Base: `af02f44e2` (clone HEAD, clean tree) ·
Code commit: `deb3159bf` · Worktree: `~/IdeaProjects/wt-jp20-annotapi` (from `~/IdeaProjects/JPDFium-port-clone`)

## Inventory (what existed before)

| Surface | Exposed | Missing |
|---|---|---|
| `PdfPage.annotations()` / `PdfAnnotations.list/get` | subtype, rect, flags, `Contents` | `T`, `M`, `Subj`, `NM`, `C`, `Border`, `CA`, AP presence |
| `PdfAnnotations.create/setContents/setColor/setFlags/remove` | basic CRUD | generic string-value get/set |
| `PdfAnnotationBuilder` | create highlight/square/… with colour, opacity, rotation, overlay | - (out of scope, unchanged) |
| `EmbedPdfAnnotations` | colour, opacity, AP-gen, rotation, reply-type, overlay, intent/border-style setters, flatten, redact-apply | getters for border style/dash/effect, intent, rich content, name, line endings, text alignment, blend mode, AP modes, `/RD` |
| `PdfAnnotationExporter` (JSON) | rect, colour (lossy) | contents always `null`; rect top/bottom swapped; colour `0,0,0` for AP-bearing annots; no flags/title/date; import dropped contents |
| `PdfAnnotationExchange` (XFDF/FDF) | contents (XFDF), subset of subtypes | same rect swap at both export sites |
| `PdfAnnotationStats` | total, by-type, area | `byAuthor` always `{}` (never populated) |
| `AnnotationType` | codes 0–28 (UNKNOWN…REDACT, incl. XFA_WIDGET=27) | no `PROJECTION` - see Residuals |

## Method (repro-first, stash-free)

- Zoo: `gen_zoo.py` (pikepdf) → `zoo.pdf`: 28 task-list subtypes on page 1 + `XFAWidget` on page 2.
  Every annot carries distinct `Rect`, `Contents`, `T`, `M=D:20260101120000Z`, `F=4`, `C`, `Border`,
  `CA=0.5`, `Subj`, `NM`; AP form stream on {Square, Stamp, Text, FreeText, Projection, RichMedia, Screen, Circle};
  type-specific keys (QuadPoints, Vertices, InkList, L/LE, DA/Q, FS/EF, Sound, Movie, Widget FT/V, 3DD/3DV, …).
- Truth: `mutool show` per-object dump (`mutool-truth.txt`): MuPDF lists **29** annot dicts
  (28 + XFAWidget; plus inner `/U3D` subtype name). Manifest written by pikepdf: `truth.json`.
- Before-run: reflection-based probe test on **unmodified** code → FAIL, printed coverage (exit 1).
- After-run: direct-API test `AnnotApiZooTest` (2 tests: zoo + self-contained create/save/reopen/export/import
  roundtrip) → PASS under `:jpdfium:integrationTest` (real natives; worktree reuses the clone's gitignored
  `native/dist/darwin-arm64` build - same binary, no native changes).
- Killer files (copies deleted after probe; logs in `killer-run.log`): Java listing vs pikepdf-reachable annots.

## Coverage before → after

Fields per subtype: listed, rect, flags, contents, title(T), date(M), colour(C), border, opacity(CA), subject(Subj), name(NM), AP.
Denominator 29 × 12 = 348. "Primary" = `PdfAnnotations.list()` record; "any-API" also credits side getters
(`EmbedPdfAnnotations.getColor/getOpacity/hasAppearanceStream`).

| Field | Before (primary) | Before (any-API) | After (primary) |
|---|---|---|---|
| listed | 29/29 | 29/29 | 29/29 |
| rect | 29/29 | 29/29 | 29/29 |
| flags | 29/29 | 29/29 | 29/29 |
| contents | 29/29 | 29/29 | 29/29 |
| title `T` | **0/29** | 0/29 | 29/29 |
| date `M` | **0/29** | 0/29 | 29/29 |
| colour `C` | **0/29** | 29/29* | 29/29 |
| border | **0/29** | 0/29 | 29/29 |
| opacity `CA` | **0/29** | 29/29 | 29/29 |
| subject `Subj` | **0/29** | 0/29 | 29/29 |
| name `NM` | **0/29** | 0/29 | 29/29 |
| AP presence | **0/29** | 29/29 | 29/29 |
| **Total** | **116/348 = 33.3%** | **174/348 = 50.0%** | **348/348 = 100%** |

*Probe colour expectation bug on my side (expected 128/64, PDFium truncates 0.5→127, 0.25→63);
values were correct. Corrected in final test.

Subtype × field matrix after fix: **every row is 12/12** for all 29 subtypes, with these noted exceptions
that do not reduce field coverage:

- `Projection`: subtype resolves to `UNKNOWN` (code 0) - see Residuals. All 12 fields readable.
- `Widget`: `/T` is the AcroForm field name (`field1`), not an author - read correctly.
- `Link`: border width 1 (others 2) - read correctly.

Typed-subtype identification: 28/29 (Projection native gap). Listing completeness: 29/29.

## Bugs fixed (Java wrapper mapping only; zero native changes)

1. `Annotation` record: + `title, modDate, subject, name, color{rgb}, border{h,v,w}, opacity, hasAppearance`;
   old 5-arg constructor retained; arrays defensively copied; value equality preserved.
2. `PdfAnnotations.list()` populates the new fields (best-effort per field so one failing read cannot abort a listing).
   Colour reads via `EPDFAnnot_GetColor` first (stock `FPDFAnnot_GetColor` returns failure for AP-bearing annots).
   New public `getStringValue` / `setStringValue` / `hasAppearance`.
3. `AnnotationBindings`: new `FPDFAnnot_GetBorder` binding (exported by bundled libpdfium, verified with `nm`).
4. `PdfAnnotationExporter`: FS_RECTF offsets were misread (`4=top, 12=bottom`) on export **and** import
   (the two swaps cancelled internally but corrupted external JSON); `contents` was hardcoded `null` and dropped
   on import; colour fell back to black for AP annots. Now exports contents/title/modDate/flags, imports contents/title/date/flags.
5. `PdfAnnotationExchange`: same rect swap at XFDF and FDF export sites.
6. `PdfAnnotationStats`: `byAuthor` now populated from `Annotation.title()` (was permanently empty).
7. `EmbedPdfAnnotations`: new getters over existing bindings/native exports - `getBorderStyle`, `getBorderDashPattern`,
   `getBorderEffect`, `getIntent`, `getRichContent`, `getName`, `getLineEndings`, `getTextAlignment`,
   `getBlendMode`, `getAvailableAppearanceModes`, `getRectangleDifferences`.

## Killer annot files (Java listed vs reachable truth)

| File | Reachable annots | Java `list()` | Match |
|---|---|---|---|
| pdfbox `AnnotationTypes.pdf` | 36 (18 Square + 18 Popup) | 36 | ✓ |
| pdfbox `Annotations.pdf` | 9 | 9 (MuPDF raw grep says 10 - false positive; pikepdf objects = 9) | ✓ |
| pdfbox `PDSquareAnnotationTest.pdf` | 1 | 1 SQUARE | ✓ |
| openpreserve `fileAttachment_fileAttachmentAnnotation.pdf` | 1 | 1 FILE_ATTACHMENT | ✓ |

## Verification (all headless JVM, real natives, ≤2 lanes sequential)

- Before (unmodified code, reflection probe): `integrationTest AnnotApiZooTest` → **exit 1**, `TOTAL 174/348 = 50.0%`
  (any-API), exporter `contents=null` + swapped rects, `STATS byAuthor={}`. Log: `before-run.log` (local, gitignored).
- After: same command with direct-API test → **exit 0**, 2/2 tests pass.
- Regression lane: `AnnotApiZooTest` + `PdfAnnotationBuilderTest` + `AnnotationTypeTest` +
  `PdfAnnotationExchangeTest` + `CropAnnotationTest` → **BUILD SUCCESSFUL**, 33 tests, 0 failures.
- `spotlessApply` clean. `checkstyleTest` clean. `checkstyleMain` fails on **11 pre-existing warnings in untouched
  files** (`PdfDiff`, `PdfAutoCrop`, `PdfDocument`) - none in touched files; left alone (out of scope).

## Residuals / native-missing (diagnosed, not Java-fixable)

1. **Projection subtype**: MuPDF knows `/Projection`; PDFium `FPDFAnnot_GetSubtype` returns 0 and
   `FPDFAnnot_IsSupportedSubtype` has no Projection entry (binary has no EPDF subtype-name getter).
   Annot still lists with all fields; only the typed identity is lost. Fix requires a native/PDFium change.
   No fake `PROJECTION(29)` enum was added - that code would lie to `FPDFPage_CreateAnnot`.
2. `EPDFAnnot_GetIcon/SetIcon` are **not exported** by the bundled libpdfium (`nm` check) - bindings stay optional;
   `getIcon` returns -1, `setIcon` throws `JPDFiumException` (pre-existing behaviour, unchanged).
3. `/Border` 4th element (dash array) is not part of the record's border triple; use
   `EmbedPdfAnnotations.getBorderDashPattern`.
4. No DA (default-appearance) getter was added: `EPDFAnnot_GetDefaultAppearance`'s six out-params are not
   unambiguously documented in-repo; setter exists. Low value vs signature-guess risk.

## Repro files (committed)

`gen_zoo.py`, `zoo.pdf`, `truth.json`, `mutool-truth.txt` in `subagents/jp20-annotapi/`.
Test: `jpdfium/src/test/java/stirling/software/jpdfium/doc/AnnotApiZooTest.java`
(skips zoo assertions when `zoo.pdf` is absent; the roundtrip test is self-contained).
