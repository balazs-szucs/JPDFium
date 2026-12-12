# JP20 - Redaction proof (security-critical)

Branch: `fix/jp20-redact-regions` (worktree `~/IdeaProjects/wt-jp20-redact`, base `af02f44e2`)
Clone: `~/IdeaProjects/JPDFium-port-clone` · Real natives (darwin-arm64, copied from
port-clone `native/dist` staging into the fresh worktree; gitignored build artifacts).

Question: does redaction **actually remove** content - text, glyphs, raw
content-stream bytes, metadata, annotation contents - or just paint black boxes?

Answer in one line: **page content removal is real** (Tj/TJ/quote/Type3/CID-region/
form/multistream/invisible/OC/image all verified gone from content streams,
extraction and render), **but 1 CRITICAL incremental-save leak existed on the
apply-annotations path (fixed in this branch), and the opt-in sanitize stage -
the only mode that claims to scrub copies outside the page - still leaves
survivors in 7 of 23 canary channels.**

## Method

- Corpus: `gen_corpus.py` builds 21 pikepdf PDFs (`corpus/`), 23 unique canary
  words (`canaries.tsv`). Each file puts the canary on the page (redaction
  target) plus, for most channels, a copy in a second channel.
- Probe: `RedactLeakProbeTest` + `RedactApplyIncrementalProbeTest` drive every
  public entry point per file: `redactRegion`, `redactWordsEx`, `redactPattern`,
  `markRedactRegion`+`commitRedactions`, `markRedactRegion`+`applyRedactions`,
  `redactInRect`, `PdfRedactor` (metadata+sanitize, and incremental variant),
  and incremental-save attempts after each. Outputs in `out/` (173 PDFs).
- Scans (`scan.py`, `scan_out.tsv`): per output - raw bytes, pikepdf inflated
  streams, object-graph strings/streams, hex-string encoding, UTF-16BE,
  ToUnicode bfchar dst-concatenation, TJ-joined content, and an **orphan scan**
  (every raw `stream…endstream` segment inflated, including superseded
  revisions invisible to object resolution). Extraction channel: JPDFium
  `extractText()` on reopened output (`probe.tsv`, page text and /Info metadata
  recorded separately in round 2). Render channel: 72-dpi pixel stats for the
  image canary (`probe.tsv` render-stats rows) + pikepdf image-stream hashing.
- Join: `analyze.py` → `matrix.tsv` (23 canaries × 19 ops).

Commands:

```
python3 gen_corpus.py
./gradlew :jpdfium:integrationTest --tests "...RedactLeakProbeTest" \
  -Djp20.corpus=$PWD/subagents/jp20-redact/corpus -Djp20.out=$PWD/subagents/jp20-redact/out
./gradlew :jpdfium:integrationTest --tests "...RedactApplyIncrementalProbeTest" ...
python3 scan.py out/*.pdf > scan_out.tsv && python3 analyze.py
```

## BEFORE counts (canary survival in inputs)

23/23 canaries present in their input PDFs (image canary as pixels; TJ-split via
TJ-joined channel; CID via bfchar dst-concatenation). Page-text extraction
before redaction: 18/23 hits. Misses are themselves findings (see F-05/F-06):
02 TJ (extraction inserts a space: `JP20TJ SPLITCANARY02`), 05 CID ×2
(extraction returns raw CID control chars, ToUnicode not applied - fixture has
no FontFile), 06 annot-contents canary (not page text, expected), 18 image
(no text layer, expected).

## Canary matrix (summary; full join in `matrix.tsv`)

Modes: **default** = full save, sanitize off (documented default).
**sanitize** = `setSanitizeOnSave(true)` / `PdfRedactor.sanitizeStructure(true)`.
Counts are surviving canary rows of 23.

| Mode | clean | survivor | notes |
|---|---|---|---|
| region_default | 13 | 10 | page text gone; copies survive (see F-02/F-03) |
| words_default | 12 | 11 | + TJ/CID word-blind (F-05/F-06) |
| pattern_default | 12 | 11 | same |
| markcommit_default | 15 | 8 | overlapping annot removed here |
| inrect_default | 14 | 9 | overlapping annot survives (F-02) |
| region_sanitize | 16 | 7 | F-03/F-04 |
| words_sanitize | 15 | 8 | F-04 |
| pdfredactor_meta_sanitize | 15 | 8 | F-04 |
| apply_preexisting (default/sanitize) | 1/1 | 0 | page content removed cleanly; incremental leaked (F-01) |
| incremental after bridge redaction | refused when anything was removed | - | `RedactedSaveException` |
| incremental after apply (pre-existing annots) | **ALLOWED pre-fix** | **orphan survivor** | **F-01, fixed** |
| incremental after 0-match words/pattern | allowed | canary present, doc unmodified | caller-visible 0 for words; silent for pattern (F-05) |

Per-channel survivors in **sanitize** mode (the mode that claims scrubbing):

| # | Channel (file) | region_sanitize | words_sanitize | surviving copy (located) |
|---|---|---|---|---|
| 01 | plain text | clean | clean | - |
| 02 | TJ-split | clean | **SURVIVOR** | content stream (F-05) |
| 03 | quote ops `'`/`"` | clean | clean | - |
| 04 | Type3 + ToUnicode | clean | clean | - |
| 05 | CID hex + ToUnicode (+unused code) | clean | **SURVIVOR** | content + ToUnicode (F-06) |
| 06 | annot /Contents overlapping region | clean¹ | clean | default region/inrect: **SURVIVOR** (F-02) |
| 07 | annot outside: /Contents, Link URI, FreeText AP | **SURVIVOR all** | **SURVIVOR URI+AP** | `/A/URI` string; `/AP/N` stream (F-04) |
| 08 | /Info + XMP | **SURVIVOR (XMP)** | clean | XMP `dc:title` (F-03) |
| 09 | outline title | **SURVIVOR** | clean | outline `/Title` (F-03) |
| 10 | AcroForm /V + widget AP | **SURVIVOR** | **SURVIVOR (AP)** | widget `/AP/N` stream (F-04) |
| 11 | embedded file EF + Desc | **SURVIVOR** | **SURVIVOR** | filespec via catalog `/AF` (F-04) |
| 12 | JavaScript OpenAction + annot /A | **SURVIVOR (/A)** | **SURVIVOR (/A)** | annot `/A/JS` string (F-04) |
| 13 | page /Thumb + /PieceInfo | clean | clean | default save: SURVIVOR (documented) |
| 14 | ActualText/Alt/E structure | **SURVIVOR** | SURVIVOR (word-blind, F-07) | StructElem copies; sanitize report `struct_tree_removed:false` (F-04) |
| 15 | nested Form XObject | clean | clean | - |
| 16 | content array 2nd stream | clean | clean | - |
| 17 | object-stream input | clean | clean | default: /Info title survives (documented) |
| 18 | image XObject pixels | erased² | 0 matches (no text) | render all-black in region; image stream changed |
| 19 | invisible Tr 3 text | clean | clean | - |
| 20 | optional-content layer | clean | clean | - |
| 21 | pre-existing REDACT annots | clean | clean | incremental leaked (F-01) |

¹ region_sanitize drops overlapping annots by zone, so 06 is clean only with sanitize on.
² Region rect (60,688,460,30) covers image x∈[72,592] partially (to x=520); fission
rewrote the image stream (62400→20800 bytes, new hash) and render in-region is
uniformly black. Pixels right of the rect legitimately remain (scope).

## Findings

### F-01 CRITICAL - incremental save leaks after `applyRedaction(s)` on pre-existing marks → FIXED in this branch

`PdfPage.applyRedaction(int)` / `applyRedactions()` applied Acrobat-style
pre-existing REDACT annotations through the direct EPDF path
(`EmbedPdfAnnotations`), bypassing the bridge entry points that set
`contentRedacted`. Consequences (pre-fix proof, `probe2` file-backed + byte[]
opens, `21_preexisting_redact.pdf`):

- `saveBytesIncremental()` **succeeded** and the output contains the original
  revision verbatim: orphan scan inflates the superseded content stream and
  finds `JP20PREEXISTCANARY21` (`orphan=1`, 2× `%%EOF`, resolved page content
  clean - invisible to extraction/object scans). Same for single
  `applyRedaction(0)` (probe2 B).
- With `setSanitizeOnSave(true)`, the sanitize stage **never ran**
  (`apply_preexisting_sanitize` report empty): `needsBufferedSaveStages`
  requires `contentRedacted`.

Fix (Java, this branch): `PdfPage.applyRedaction/applyRedactions` now call
`markRedacted()` on success (and on failure, mirroring `redactInRect`, since a
partial apply may already have removed content). Existing bridge entry
`jpdfium_page_mark_redacted`; no native rebuild needed.

Discrimination (probe2, same harness before/after):

```
before: A applied=true  A incremental=ALLOWED bytes=1504  (canary orphan=1)
        B incremental=ALLOWED bytes=1504                  (canary orphan=1)
after:  A incremental=REFUSED RedactedSaveException; A full=OK bytes=899
        B incremental=REFUSED RedactedSaveException
        C control (no redaction) incremental=ALLOWED      (unchanged)
        D words   incremental=REFUSED                     (unchanged)
```

Regression test: `ApplyRedactionGuardRedactTest` (issue-190 Acrobat fixture +
PDFBox-planted SECRET): incremental refused after both apply forms; sanitize
report runs when opted in; full save extraction clean, KEEP survives.
Verified: new test + `RedactionIssue190Test` + `SanitizeStageRedactTest` +
`RedactionSessionTest` all pass (`:jpdfium:integrationTest`, real natives).

### F-02 HIGH - `redactRegion`/`redactInRect` leave overlapping annotation contents (contradicts docs)

`docs/editing.md` states annotations intersecting a redacted region are removed.
Counterexample `06_annot_overlap`: Text annot rect overlaps the region,
`/Contents` carries a distinct canary. `region_default` and `inrect_default`
outputs still contain the annot with its `/Contents` (raw+objects). The fission
path never touches page annots; the EPDF paths (`redactWordsEx`, mark+commit)
do remove it, and sanitize drops it by zone. Audit passes because it audits
page objects/text, not annot dictionaries. Fix direction: region/inrect should
drop intersecting annots natively (as EPDF apply does), or docs/audit must say
otherwise. Not fixed here (native).

### F-03 HIGH - region/commit/inrect redaction harvests no literals, so sanitize cannot scrub copies

Sanitize scrubs by `redactedLiterals`, populated only by the words/pattern
native paths (`addRedactLiteral` call sites: `jpdfium_redact_words_ex`,
`jpdfium_redact_pattern`, `jpdfium_redact_mark_words`). `redactRegion`,
`redactInRect` and mark+commit (region marks) record zones only. With
sanitize on: 08 XMP title copy survives, 09 outline survives, 07 Text-annot
/Contents outside the zone survives (its rect doesn't intersect), 10 field
/V survives. Words+sanitize cleans 08/09 and the /Contents and /V copies -
proving the mechanism works when literals exist. Fix direction: harvest
removed-text literals in the fission/commit paths (native) and register them
like the words path. Not fixed here (native).

### F-04 HIGH - sanitize stage gaps (words+sanitize still leaks)

Even with literals, these copies survive `words_sanitize` /
`pdfredactor_meta_sanitize` (located with pikepdf, `out/*__words_sanitize.pdf`):

- **14 structure tree**: sanitize reports `struct_tree_removed:false`.
  `jpdfium_sanitize.cpp` removes `/StructTreeRoot` from the qpdf *trailer*,
  but the key lives in the catalog (`/Root/StructTreeRoot` in output).
  Alt/E/ActualText copies survive verbatim.
- **11 embedded files via `/AF`**: `/Names/EmbeddedFiles` is removed, but the
  filespec is also referenced from catalog `/AF`, which sanitize never removes;
  EF stream + `/Desc` survive through it. Docs claim embedded files removed.
- **12 annotation JavaScript**: OpenAction removed, but annot `/A/JS` strings
  are outside every removal scope (`removeActionKeys` covers root/page/AcroForm
  `/AA`+`/OpenAction` only).
- **07 Link URI + FreeText/Widget AP**: annot scan checks `/T`, `/Subj`,
  `/Contents` only. Link `/A/URI` containing the literal and FreeText `/AP/N`
  content streams showing the literal survive; widget `/AP/N` in 10 survives
  while `/V` is correctly blanked. The rendered form value is the leak.

Fix direction (small, localized to `jpdfium_sanitize.cpp`; not applied here -
no native rebuild available in this environment, left as designed patch):
remove catalog `/AF` together with EmbeddedFiles; remove `/StructTreeRoot`+`/MarkInfo`
from the catalog root as well as trailer; in the annot loop also drop/blank
`/A` when it is a JavaScript action or its URI/JS contains a literal, and drop
`/AP` from an annot when any AP stream's decoded bytes contain a literal
(report counters extended accordingly).

### F-05 MEDIUM - TJ-split text is word/pattern-blind; pattern API fails silently

02: `[(JP20TJ) -180 (SPLITCANARY02)] TJ` extracts as `JP20TJ SPLITCANARY02`
(PDFium inserts a space for the −180 offset). `redactWordsEx` returns 0,
`redactPattern` (void) silently no-ops, `PdfRedactor` total=0 - all saves
succeed with the canary intact in the content stream, and incremental save is
allowed (nothing removed). Region redaction removes it correctly. Caller risk
is highest for `redactPattern` (no count returned). Note the offset magnitude
is large; smaller kerning offsets that don't cross PDFium's word-break
threshold match fine (existing corpus covers kerning cases).

### F-06 MEDIUM - extraction-blind CID text is word/pattern-blind

05 (Type0/CIDFontType2, no FontFile, Identity-H + ToUnicode): extraction
returns CID-number control chars, not the mapped unicode, so words/pattern
match 0 and everything survives (content hex codes + ToUnicode bfchar,
including the unused-code mapping to a second canary). Region removes by
geometry. Fixture caveat: no embedded font program; real embedded CID fonts
extract via ToUnicode in the existing corpus tests. Still, a 0-match words
call gives no signal distinguishing "absent" from "unreadable".

### F-07 LOW - ActualText semantics defeat word search

14: visible glyphs spell `HIDDENACTUAL`, ActualText spells the canary.
Extraction returns the ActualText, so `redactWordsEx("HIDDENACTUAL")` matches
0 and incremental is allowed; `redactWordsEx(canary)` would match via
extraction. Region removes the content-stream ActualText correctly; the
structure-element copies are F-04.

### F-08 LOW (availability, fail-closed) - mark+apply leaves the document unsavable

`markRedactRegion` (bridge) increments `unappliedRedactMarksCount`;
`applyRedactions` (direct EPDF) never decrements it, so every later save -
full or incremental - throws `UncommittedMarksException` forever (all 21 files,
`apply_default`/`inc_apply`). Safe direction (nothing ships), but the pair is
documented as a workflow (`markRedactRegion` → `applyRedaction`) and currently
dead-ends. Needs a native decrement on the EPDF apply path (or route
`applyRedactions` through `jpdfium_redact_commit` after stripping `/RO`).
Not changed by F-01's fix (marking redacted doesn't clear the counter).

### Documented residuals (default save, by design)

With sanitize off, full saves preserve /Info, XMP, outlines, annots, fields,
embedded files, JS, thumbs, PieceInfo and structure tree (08, 09, 10, 11, 12,
13, 14, 17 defaults) - `docs/editing.md` "audit scope" says neither audit
inspects these and sanitization is opt-in. These are **not** counted as
sanitize-mode failures above except where the sanitize text explicitly claims
removal (F-04) or the region claim does (F-02). Font programs are never
rewritten (`fonts_subset_skipped` reported) - documented; ToUnicode filtering
works when the font is scanned (04/05-region clean).

### Incremental-save summary

Refused with `RedactedSaveException` after every bridge redaction that removed
content (words/region/pattern/mark+commit/inrect, all files) ✓. Allowed only
when nothing was removed (0-match words/pattern cases above; unredacted
control) - plus the F-01 apply hole, now fixed. `UncommittedMarksException`
after mark+apply (F-08, fail-closed).

## Verification (this branch)

```
./gradlew :jpdfium:integrationTest \
  --tests "...ApplyRedactionGuardRedactTest" --tests "...RedactionIssue190Test"   PASS
./gradlew :jpdfium:integrationTest \
  --tests "...SanitizeStageRedactTest" --tests "...RedactionSessionTest"          PASS
./gradlew :jpdfium:integrationTest --tests "...RedactApplyIncrementalProbeTest"   PASS (probe2 after-fix REFUSED)
./gradlew :jpdfium:integrationTest --tests "...RedactLeakProbeTest"
  -Djp20.corpus=... -Djp20.out=...                                                PASS (probe matrix)
```

Changed files: `PdfPage.java` (F-01 fix), `ApplyRedactionGuardRedactTest.java`
(regression), `RedactLeakProbeTest.java` + `RedactApplyIncrementalProbeTest.java`
(probe harnesses, integration-gated), `subagents/jp20-redact/` (this report,
scripts, canaries/matrix/probe/scan TSVs, synthetic corpus + outputs).

Residuals not fixed here (need native work + rebuild): F-02 annot removal in
region/inrect, F-03 literal harvesting, F-04 sanitize gaps (patch sketched),
F-05/F-06 word-blindness signalling, F-08 apply counter decrement.
