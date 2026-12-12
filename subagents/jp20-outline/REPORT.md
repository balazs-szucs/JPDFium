# jp20-outline - OUTLINE/BOOKMARKS + DESTINATIONS API proof

Status: **complete**. Branch `fix/jp20-outline-truth`, base `af02f44e2`,
fix commit `b35b8db00` (+ this evidence commit). Pushed to fork
`balazs-szucs/JPDFium`, no PRs. Worktree `~/IdeaProjects/wt-jp20-outline`.

## Inventory (as found)

| Area | API | Mechanism |
|---|---|---|
| Read outline | `PdfDocument.bookmarks()` / `findBookmark()`, `PdfBookmarks.list/find` → `Bookmark(title, pageIndex, children, actionType, uri, filePath)` | PDFium `FPDFBookmark_*` (FFM) |
| Read named dests | `PdfNamedDestinations.list/find` → `NamedDestination(name, pageIndex, x, y, zoom, viewType)` (no `PdfDocument` facade) | PDFium `FPDF_CountNamedDests/GetNamedDest/GetNamedDestByName`, `FPDFDest_GetView` |
| Write outline | `PdfBookmarkEditor.setBookmarks` (doc/bytes/tree-builder overloads), incremental-appendix writer | Hand-built xref appendix on a PDFium classic-xref save |
| Merge/split carry | qpdf bridge (`native/bridge/src/jpdfium_qpdf.cpp` outline rebuild, depth cap 100) | pre-existing, regression-tested |

## Method

- Corpus: 9 PDFs generated object-by-object with pikepdf (`gen_corpus.py`,
  `cases/`, authored truth in `truth.json`), cross-checked with
  `mutool show <f> outline` and `qpdf --json-key=outlines` (`dump_truth.py` → `truth/`).
- JPDFium side: reflection-tolerant probe drivers (`probes/OutlineProbeMain.java`,
  `OutlineWriteProbeMain.java`) run on headless JVMs via `:jpdfium:run` against
  real natives; identical driver source run pre-fix, post-fix, and on a separate
  base-commit worktree for stash-free discrimination (outputs byte-identical).
- Comparator: `compare.py` (structure = depth+title sequence, page-correct =
  pageIndex equals authored target, with -1 expected for unresolvable/external).
- Permanent suite: `jpdfium/.../doc/OutlineTruthTest.java` (12 tests) +
  fixtures `jpdfium/src/test/resources/pdfs/outline/*.pdf`, run via
  `:jpdfium:integrationTest` (real natives).

## Coverage (before → after)

Outline entries authored: **86** across 9 cases (deep20 21, dest-types 9,
namedests 5, actions 9, broken 9, count-lies 11, openclosed 9, unicode 10, cycle 3).

| Metric | Before | After |
|---|---|---|
| Structure (depth+title sequence) | 86/86 (100%) | 86/86 (100%) |
| Page-correct | 83/86 (96%) | **85/86 (98%)** |
| Dest view observable on outline entries | 0/86 (no field) | all GOTO entries: viewType + raw params exact |
| Open/closed state observable | not exposed | raw `/Count` + `isOpen()` exact |
| Named-dest list (unique name+page) | 12/14 (+1 duplicate row) | **14/14**, duplicates collapsed |
| `PdfNamedDestinations.find()` | 14/15 rows (CJK name → null) | **14/14** |
| Write round-trip entries fully correct | 4/7 (see below) | **10/10** incl. XYZ view, FitH, closed parent |

Residual page mismatch (before and after): `ACT-both-dest-and-uri` carries both
`/Dest [page1 /Fit]` and `/A /URI`. ISO 32000 §12.3.3 says `/A` wins when both are
present - PDFium (and now JPDFium) follow spec; MuPDF and qpdf outline listings
prefer `/Dest`. Documented divergence, deliberately not "fixed" against spec.

## Truth tables (read path)

### Deep nesting / counts / cycles - already correct before, pinned after

- deep20: 20-level chain + root sibling read exactly (titles, pages cycling 0–4).
- count-lies: root `/Count 777`, item counts −5/+99/0-with-kids and nonsense leaf
  counts have **no effect** on traversal (PDFium walks First/Next; MuPDF agrees).
- cycle: `/First` A↔B cycle and self-loop `/Next` terminate via the visited-set
  guard; all 3 entries read. (MuPDF aborts the whole listing on `broken.pdf`'s
  `[999 /Fit]`; JPDFium degrades per-entry.)
- open/closed (`openclosed.pdf`): after fix, `OC-closed` reads count=−2,
  `isOpen()=false`; open items positive. MuPDF `+`/`-` markers and qpdf `open`
  agree, except degenerate `/Count 0` with children: qpdf=open, MuPDF=closed -
  JPDFium follows qpdf (`count >= 0` ⇒ open; also keeps builder-created parents
  open). Leaves always report `isOpen()=true` (qpdf convention).

### Destination types (`dest-types.pdf`, outline `/Dest`)

Page resolution was 9/9 before and after; **view was invisible before**
(`Bookmark` had no field). After: XYZ `[72,700,2.5]`, Fit, FitH `[750]`, FitV `[100]`,
FitR `[10,20,300,400]`, FitB, FitBH `[650]`, FitBV `[50]`, XYZ-nulls `[0,0,0]`
(PDFium reports null params as 0 - no null-detection API exists) all exact.

### Named destinations (`namedests.pdf`: name tree 12 + `/Dests` dict 3, `ch1` duplicated)

- Outline refs (string `/Dest`, name-object `/Dest`, GoTo named `/D`, explicit
  GoTo `/D`, dict-form string): all 5 resolve to correct page **with correct view**
  after fix (PDFium even resolves the non-standard name-object form that qpdf drops).
- Bugs fixed:
  1. **View-param mis-mapping**: FitH top=720 landed in `x`, FitR right edge landed
     in `zoom` (400). Now per spec: FitH/FitBH→`y`, FitV/FitBV→`x`, FitR→`x,y`
     (left,bottom) with all raw params in new `viewParams`.
  2. **`find()` unicode failure**: `FPDF_GetNamedDestByName` takes PDFDocEncoding
     bytes; CJK name `章二` returned null. Fallback scans `list()` (wide API).
  3. **Duplicate rows**: `ch1` defined in both trees listed twice with different
     pages. `list()` now collapses by name, first (name-tree) wins - matching
     `find()` precedence.

### Actions (`actions.pdf`)

GoTo, GoToR (explicit + named `/D`), URI, Launch all read correctly before and
after. Fixes: GoToE now also surfaces `filePath` (was dropped). Header-only item
(no `/Dest`, no `/A`) reads `UNSUPPORTED`, page −1, count exposed after fix.

### Broken destinations (`broken.pdf`) - the headline read bug

Graceful (no crash) before, but **PDFium returns integer destinations verbatim**:
`[999 /Fit]` → `pageIndex=999`, `[-5 /Fit]` → `pageIndex=-5`, leaking bogus indexes
to consumers (split/merge remapping trusts `pageIndex`). Same leak in named dests
(`int999`/`intneg`). Fix: bounds-check against `FPDF_GetPageCount` in both readers
→ −1 (unresolvable). Non-page refs, orphaned (deleted) pages, missing named dests,
empty dest arrays already yielded −1; unknown view keyword still resolves its page.

### Unicode titles (`unicode.pdf`)

Read exact before and after: CJK, emoji (surrogate pairs), Arabic, combining
acute, empty, 400-char, Greek. One normalization: PDFium replaces tab/newline in
titles with spaces on read (`Tab\tand newline\ninside` → `Tab and newline inside`);
write side preserves the original bytes, so this is a PDFium read-side limitation,
now pinned by test expectation + comment.

## Write path (`PdfBookmarkEditor.setBookmarks`)

Before (probe `write-before.pdf`, MuPDF-verified):

| Entry | Authored | Written/read back before |
|---|---|---|
| Remote GoToR `other.pdf` p3 | external action | **silently converted to internal `/Dest` page 3** |
| LaunchMe `reader.exe` | `/A /Launch` | **dropped → dead UNSUPPORTED item** |
| Web URI | `/A /URI https://…` | written UTF-16BE; PDFium returns raw bytes → **garbled `��https://…`** on JPDFium reopen |
| ClosedParent (n/a pre-fix API) | negative `/Count` | always written open/positive |
| XYZ/FitH dests | view params | always written `[p /Fit]` |

After (`write-after-extra.pdf`, verified by JPDFium reopen + MuPDF + qpdf --check
+ PDFBox in the JUnit suite): GoToR/Launch/GoToE written as `/A` with byte-string
`/F`; URI/file written as literal ASCII/UTF-8-octal byte strings (read back exact,
incl. parentheses in URL); dest view written from `viewType/destParams`; closed
items keep negative `/Count` with correct magnitude and root `/Count` counts only
visible items; 20-deep chains round-trip via both nested `Bookmark` and
`BookmarkTree.builder()`.

Known write-side limits: GoToR/GoToE with `pageIndex < 0` writes `/D [0 …]`
(no destination name is stored on `Bookmark`); XYZ null params round-trip as 0
(same PDFium limitation as read).

## Discrimination (stash-free)

Probe drivers (`probes/`) compile against both record shapes (reflection for the
new accessors). Same drivers run:
- pre-fix in this worktree → `probe-before.txt`, `writeprobe-before.txt`
- post-fix → `probe-after.txt`, `writeprobe-after.txt`, `writeprobe-after-extra.txt`
- on a fresh worktree at base `af02f44e2` → `probe-base-discrimination.txt`
  (byte-identical to probe-before) and `writeprobe-base-discrimination.txt`
  (identical modulo output path). Base worktree removed afterwards.

## Tests

```
./gradlew :jpdfium:integrationTest \
  --tests "stirling.software.jpdfium.doc.OutlineTruthTest" \
  --tests "stirling.software.jpdfium.doc.PdfBookmarkEditorTest" \
  --tests "stirling.software.jpdfium.PdfSplitFallbackTest"
→ BUILD SUCCESSFUL: OutlineTruthTest 12/12, PdfBookmarkEditorTest 8/8, PdfSplitFallbackTest 5/5
```

## Files changed (fix commit `b35b8db00`)

- `doc/Bookmark.java` - +`viewType`, `destParams`, `count`, `isOpen()`; 6-arg ctor kept.
- `doc/NamedDestination.java` - +`viewParams`; 6-arg ctor kept.
- `doc/PdfBookmarks.java` - page bounds, dest view, `/Count`, GoToE file, UTF-16BE URI/path decode.
- `doc/PdfNamedDestinations.java` - spec view mapping, bounds, dedupe, unicode `find()` fallback.
- `doc/PdfBookmarkEditor.java` - GoToR/Launch/GoToE actions, byte-string URI/path,
  dest-view writing, closed-count/visible-root-count, 0-page guard.
- `doc/OutlineTruthTest.java` + `src/test/resources/pdfs/outline/*.pdf` (new).

## Remaining risks / out of scope

- PDFium-level limits: title tab/newline normalization; XYZ nulls indistinguishable
  from 0; `/A`-vs-`/Dest` precedence is PDFium's (spec-correct, differs from MuPDF/qpdf).
- No `PdfDocument`-level named-destination facade exists (pre-existing API shape; unchanged).
- qpdf merge outline rebuild (`jpdfium_qpdf.cpp`, depth cap 100) untouched; its
  existing tests (incl. 60-deep merge, closed-item preservation via PDFBox) still pass.
