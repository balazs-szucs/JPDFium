# JP20 — Metadata API round-trip (expert 11/20)

Branch `fix/jp20-meta-metadata-roundtrip` · base `af02f44e2a0129ae0ab5e648f6905b28d70b3365`
Worktree `~/IdeaProjects/wt-jp20-meta` (clone `~/IdeaProjects/JPDFium-port-clone`).
Fix commit: see `git log` on the branch (hash also in final session message).
Real natives: darwin-arm64 bundle built in the port-clone at the same base commit,
copied via the gitignored `native/dist/darwin-arm64/` staging path (no native source changes).

## Inventory (what exists)

| Surface | Read | Write | Notes |
|---|---|---|---|
| `PdfMetadata.of(handle)` | 8 standard tags via `FPDF_GetMetaText` | — | `all()` = 8 tags only, non-empty only |
| `PdfDocument.metadata()` / `metadata(tag)` | map / single | — | pre-fix: unknown tags always `empty` |
| `PdfDocument.setMetadata(tag, value)` | — | `EPDF_SetMetaText` (EmbedPDF ext) | live-doc path, then `save*` |
| `PdfMetadataEditor.update(byte[]/Path, fields[, pwd])` | — | QPDF `setDocInfo` (`newUnicodeString`, `null` removes) | XMP untouched (documented) |
| `XmpRedactor` / `PdfSecurity` | — | XMP+Info pattern-redact, key-strip, strip-all | **no raw XMP get/set API anywhere** |
| `PdfXConverter` | — | bootstrap XMP + GTS_/dates via `setMetadata` | only internal XMP writer |

## Method

1. pikepdf torture inputs (`make_torture.py`): conflicting Info vs XMP values,
   custom `/MyCustom`, `/Trapped /True`, no-Info doc, empty-string Info,
   invalid dates, malformed-XML `/Metadata` (same-length byte patch; pikepdf
   repairs invalid XMP on save).
2. Java probe (since replaced by committed `MetadataRoundTripTest`) exercised both
   write paths + plain saves; outputs verified independently with pikepdf
   (`verify.py`, `check.py`) and `qpdf --qdf` raw-string inspection.
3. Corpus spot-checks: `basic-text.pdf` (Skia producer), `irs_fw4.pdf`
   (Designer 6.5 + XMP), `imagemagick-CCITTFaxDecode.pdf` (NUL-suffixed Title).
4. Discrimination: test file alone on base `af02f44e2` in a separate worktree
   (stash-free): **5 fail / 6 pass**; on the fix branch **11/11 pass**.

## Field matrix (before → after)

| Case | Base (probe, pikepdf-verified) | Fix branch |
|---|---|---|
| Title unicode+emoji+CJK (both paths) | exact round-trip; UTF-16BE+BOM hex in file | exact (test) |
| Author Arabic/Hebrew | exact | exact (test) |
| Keywords 10k / 100k chars (both) | exact, no truncation | exact 100k (test) |
| Empty string `""` (both) | key present (`""` in file) but Java reads `empty` | unchanged, documented; test pins key-vs-value behavior |
| Removal, editor `null` | key absent in file (qpdf-verified), XMP copy remains | same (test) |
| Removal, `setMetadata(null)` | `JPDFiumException` wrapping NPE, no removal | `IllegalArgumentException` w/ removal instructions (test) |
| Custom key write (`MyCustom`, `GTS_PDFXVersion`) | stored in file (pikepdf ✓) but **unreadable** via Java (`Optional.empty`) | readable via new `PdfMetadata.get(String)` + `metadata(String)` fallback (test) |
| Lowercase `title` write | forks `/title`; `metadata("title")` misleadingly reads `/Title` | canonicalized to `/Title` both paths (test) |
| `/Subject` slash key, `My Key`, `Clé` keys (editor) | stored verbatim as distinct names | unchanged (canonicalization only for standard-8) |
| Embedded NUL in value (both) | **silently truncated** to `"A"` | `IllegalArgumentException` (test) |
| Null/empty fields map (editor) | **silently returns `null` bytes** | `IllegalArgumentException` (test) |
| Empty fields map on no-Info doc | rewrites file, creates no keys | same (probe) |
| Dates: `not-a-date`, ISO `2024-01-01T…`, `bogus` | **stored verbatim, invalid PDF date emitted** | rejected `IllegalArgumentException` both paths (test) |
| Dates: `D:2024`, `D:20241231115959+01'00'`, `Z` forms | stored verbatim, valid | accepted, exact round-trip (test) |
| `/Trapped` editor `False`/`/False`/`garbage-value` | `/False`, `/False`, **`/garbage-value`** (invalid name) | garbage rejected; `True/False/Unknown` normalized (test) |
| Producer on plain save (torture + 3 corpus) | **never stamped/rewritten**; original kept (Skia/Designer/imagemagick ✓) | same (test) |
| ModDate on plain/modified save | never auto-updated (stays source value) | same (test) |
| XMP packet through PDFium save / QPDF editor | **byte-identical** (sha256-verified, incl. corpus irs_fw4) | same (probe; no XMP writer added) |
| Info set vs XMP copy | XMP **not** synced (`dc:title` stale) both paths | same, now documented on `setMetadata` |
| Invalid-XML XMP: plain save, `stripKeys` | preserved verbatim, doc works | same (test) |
| Invalid-XML XMP: `XmpRedactor.redactPatterns` | `JPDFiumException: Native error -99 - xmpRedactFile`, nothing committed | same (test pins throw + doc still readable) |
| Valid XMP redact (`XMP Title Conflict`) | 1 field blanked in XMP, Info untouched | same (probe) |

Chain honesty: neither save path stamps `Producer`, rewrites `Creator`, or bumps
`ModDate` — outputs keep the source tool's claim. (Modified saves therefore still
claim the original producer; that is preservation, not a JPDFium stamp.)

## Fix (Java only, 4 files)

- `MetadataTag`: `canonicalKey` (standard-8 case/slash-insensitive), `isDateKey`,
  `isValidPdfDate` (ISO 32000-2 grammar incl. partial `D:2024`; `""` allowed).
- `PdfDocument.setMetadata`: null/empty/NUL tag, null/NUL value, invalid date →
  `IllegalArgumentException`; canonical tag spelling.
- `PdfMetadataEditor`: null fields/input, NUL keys/values, invalid dates,
  invalid `/Trapped` → `IllegalArgumentException`; canonical keys; Trapped normalized.
- `PdfMetadata.get(String)` + `PdfDocument.metadata(String)` fallback: custom
  `/Info` keys readable (`FPDF_GetMetaText` arbitrary tag).

## Verification

- `./gradlew :jpdfium:integrationTest --tests "*MetadataRoundTripTest" --tests "*QpdfApiSurfaceTest"` → BUILD SUCCESSFUL (11/11 new + existing surface).
- Discrimination (base + test only, separate worktree): 5 FAIL as tabled
  (`customKeysAreWritableAndReadable`, `invalidDatesAreRejectedValidOnesRoundTrip`,
  `trappedValuesAreValidatedAndTypedAsNames`,
  `lowercaseStandardTagsCanonicalizeInsteadOfForking`,
  `nulAndNullArgumentsAreRejectedNotSilentlyTruncated`); 6 PASS (preservation).
- `:jpdfium:spotlessCheck :jpdfium:checkstyleTest` pass. `checkstyleMain` reports
  11 pre-existing warnings in untouched files (`PdfDiff`, `PdfAutoCrop`,
  `PdfDocument:1484` pre-existing line) — none in changed lines.

## Residuals / not fixed

- No public raw-XMP get/set API (only redact/strip + PDF/X bootstrap). Adding one
  needs a native surface; out of scope here. Invalid XML therefore cannot be
  *set* through the API; existing invalid packets survive verbatim.
- `PdfMetadata.all()` remains standard-8-only (PDFium has no `/Info` enumeration);
  custom keys need `get(String)`. Empty-vs-missing remains indistinguishable by design.
- `/Trapped` via `setMetadata` (PDFium string path) unvalidated — use
  `setTrappedFalse()` / the editor for name-typed values.
- Invalid-XMP redact surfaces as cryptic native `-99`; message improvement would
  need native error plumbing.
- QPDF-layer `QpdfLib.setDocInfo(input, null, …)` still returns `null` silently;
  the public editor above it now rejects nulls.
