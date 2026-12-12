# ef16 — spurious TOC/heading promotion (PDF heading detection)

Status: complete
Worktree: `wt-ef16-soc` on `origin/main` (8e753d923), branch `fix/ef16-heading-promotion`
Commit: title-only push, see branch tip.

## Bug (ea12)

A synthetic document produced a spurious heading outline: a synthetic
"Start chapter"-style entry plus a 16pt body paragraph promoted to a
heading in the outline/navigation (EPUB `nav toc` downstream).

## Diagnosis — source/threshold

No EPUB writer exists in JPDFium (`git grep -i epub` on `origin/main`:
only incidental matches). The promotion source in this repo is pure
font-size heading inference in three detectors, with no block-shape or
structure check:

1. `PdfBookmarkEditor.fromHeadings(doc, minFontSize)` (default 14pt):
   char-run based. Any run of chars at ≥ threshold, ≤200 chars, became a
   bookmark. Line-blind: a wrapped 16pt paragraph produced one outline
   entry per line.
2. `PdfTocGenerator.detectHeadings(doc, minHeadingFontSize)` (default conv. 14pt):
   a line qualified if **any** character reached the threshold; the whole
   line became a TOC entry.
3. `PdfStructureEditor.autoTag(doc)`: lines at ≥ median×1.3 were grouped
   into heading blocks; consecutive heading-sized lines merged regardless
   of size, so a 16pt paragraph directly followed by a 20pt heading
   became a single heading block.

There is no `"Start chapter"` string / synthetic-entry generation in
JPDFium; that entry is added downstream (Stirling-PDF/EPUB conversion)
when the inferred outline is consumed. Fixing the detectors here removes
the spurious entries it was built from.

### Research (read-only)

- W3C EPUB 3.3 §7.3: each `toc nav` list item "represents a heading,
  structure, or other item of interest" — spurious paragraphs pollute
  reading-system navigation.
- Adobe (PDF accessibility / auto-tag): headings are structure-tree
  roles (H1–H6), inferred from layout+structure for untagged PDFs, not
  from font size alone.
- GitHub pdf2epub converters: headings = "big **short** lines"
  (font-size relative to body **and** a max length / short-block shape),
  with PDF outline preferred over font inference.

## Fix (minimal, shared shape rule)

New package-private `HeadingHeuristics` (`doc` package), used by all
three detectors. A heading block must now:

- be 1–2 lines, ≤120 chars total, ≤90 chars per line;
- be predominantly (≥80% of non-whitespace chars) at/above the caller's
  size threshold (absolute min for bookmark/TOC, median×1.3 for structure);
- form size-homogeneous sub-blocks (lines within 1pt dominant size), so
  adjacent different-size large lines (16pt prose + 20pt heading) split.

Changes:

- `PdfBookmarkEditor.extractHeadings`: char-run → line-block grouping +
  `HeadingHeuristics.isHeadingBlock`.
- `PdfTocGenerator.detectHeadings`: any-char → dominant-size line blocks;
  multi-line headings now yield one entry (previously one per line).
- `PdfStructureEditor.autoTag`: flush via `flushAutoTagBlock` — heading
  candidates split by size bucket; prose-shaped sub-blocksdemote to `P`.

Public API/signatures unchanged. Callers passing custom thresholds keep
working; only paragraph-shaped large blocks stop being promoted.

Trade-off: legit headings longer than 120 chars or 3+ wrapped lines at
heading size are no longer auto-detected (manual bookmarks/structure
remain available). This matches the "big short line" convention above.

## Discriminating test (fixture trio)

- `jpdfium/src/test/resources/pdfs/general/ef16-heading-promotion.pdf`
  — hand-written synthetic 1-page PDF: 24pt "Chapter One Heading",
  11pt body, a 3-line wrapped **16pt** paragraph (marker `EF16PARA`),
  20pt "Chapter Two Heading", 11pt body.
- `.../ef16-heading-promotion-expected.txt` — expected headings.
- `jpdfium/src/test/java/.../doc/PdfHeadingPromotionEf16Test.java` — 4 tests:
  bookmark outline, TOC detection, structure auto-tag counts, and a
  written-outlines round-trip (`setBookmarks` → reopen → `bookmarks()`).

Pre-fix (red): bookmark & TOC both returned
`[Chapter One Heading, EF16PARA…, it is ordinary…, outline or…, Chapter Two Heading]`;
structure was `2 headings / 2 paragraphs` (16pt para merged with the
20pt heading). 3 of 4 tests failed (structure passed on net count).

Post-fix (green): all 4 pass — outline/TOC = exactly the two true
headings; structure = `2 headings / 3 paragraphs`.

## Verification

Headless, `--max-workers=1`, single test fork (≤1 JVM per run):

- `./gradlew :jpdfium:test --tests "...PdfHeadingPromotionEf16Test" --max-workers=1`
  → BUILD SUCCESSFUL (5m36s incl. compile).
- Adjacent regression: `PdfStructureEditorTest`, `PdfBookmarkEditorTest`
  → BUILD SUCCESSFUL (1m13s).

Environment note: fresh worktree has no `native/dist/`; staged the
ABI-1 darwin-arm64 natives used by sibling `wt-rp17-soc` (same
`origin/main` commit; main-repo dist is ABI-3 and Maven 1.3.0 is ABI-2,
both rejected by the loader). `native/dist/` is gitignored; no source
impact. No stash used; pre-existing dirty files in the main checkout
untouched.

## Risks / unresolved

- Long legit headings (>120 chars / >2 lines) will be missed by
  auto-detection — accepted trade-off, documented in `HeadingHeuristics`.
- Downstream EPUB "Start chapter" synthesis itself lives outside this
  repo; if it synthesizes an entry when the first heading is missing,
  that behaviour remains — it will now be built from correct headings.
