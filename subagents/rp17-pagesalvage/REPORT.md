# rp17 — per-page salvage: one bad page must not kill whole conversion

Status: complete
Branch: `fix/rp17-page-salvage` (worktree `wt-rp17-soc`, base `origin/main` 8e753d923)
Push: title-only (commit pushed, no PR opened)

## Finding (probe first)

There are no `PdfToText`/`PdfToDocx`/`PdfToEpub` classes in this repo; those
converters live in the Stirling-PDF application. Their shared page-read seam
here is `PdfTextExtractor.extractAll` (`text` CLI op = the PdfToText
equivalent in this repo), plus `PdfRenderer.renderImages` for image-based
paths. Probed both seams against synthetic 3-page PDFs (distinct word per
page) with page 2 corrupted in 14 ways. Headless, 1 JVM per gradle run,
native built locally from this source tree (ABI 1; sibling `native/dist`
copies were ABI 2/3 and unusable).

Results:

- Content-stream garbage (binary junk, unterminated string), bad FlateDecode
  stream, missing `/Contents` target: PDFium tolerates all of them — page 2
  extracts as empty text, pages 1 and 3 unaffected. No wholesale failure.
- Broken resources (font ref `99 0 R`, missing `/Resources`, non-dict
  `/Font`, short/named `/MediaBox`, named `/Rotate`, garbage DCT image):
  PDFium recovers — page 2 text still extracted (default font/box) or image
  skipped. No wholesale failure.
- **Discriminating failure**: page-2 object is not a page dictionary
  (`4 0 obj 42 endobj`). `pageCount()` still reports 3, but
  `doc.page(1)` throws `JPDFiumException: Resource not found - pageOpen: 1`.
  Before this change, `PdfTextExtractor.extractAll` and
  `PdfRenderer.renderImages` therefore failed the whole document: no text
  from pages 1 or 3 was ever returned.

So the wholesale-kill is real but narrower than "any corruption": it happens
when a counted page cannot be loaded/extracted at all, which is exactly the
docuseal/PDFium failure mode below. PDFium-internal tolerance already covers
the softer corruptions.

## External research (read-only)

- docusealco/docuseal `lib/pdfium.rb` (via errors.standardbeagle.com):
  `FPDFText_LoadPage` NULL / `FPDF_LoadPage` NULL on a corrupt page raises
  `PdfiumError`; recommended pattern is literally "rescue per page and
  continue the job rather than failing the whole document", treat the bad
  page as no text, and optionally pre-repair externally (qpdf/Ghostscript).
  https://errors.standardbeagle.com/docusealco/docuseal/failed-to-load-text-page-page-index-pointer-is
  https://errors.standardbeagle.com/docusealco/docuseal/failed-to-load-page-page-index-pointer-is-null
- archestra-ai/archestra `pdf-utils.ts`: per-page outcomes
  (`text`/`textless`/`failed`) with a `partial` document status — a failed
  page is distinguished from a blank page, exactly the model adopted here.
  https://github.com/archestra-ai/archestra/blob/main/platform/backend/src/knowledge-base/connectors/pdf-utils.ts
- Adobe Community, "Is there a way to find a corrupt page…": one corrupt
  (image) page blocks printing the whole 3000-page document; accepted answer
  is Preflight "Report PDF syntax issues" to isolate the bad page, then
  remove/replace that page. Acrobat's own repair-on-open is whole-file.
  https://community.adobe.com/questions-9/is-there-a-way-to-find-a-corrupt-page-in-a-pdf-using-adobe-acrobat-pro-1314369
- Chromium issue 461650570: `FPDF_LoadPage` can also *crash natively* on
  malformed content streams (SIGBUS/SIGSEGV in color parsing). A Java-side
  catch cannot salvage a crashed process; this change therefore catches
  `RuntimeException` only and lets `Error`s propagate. Not observed in probe.
  https://issues.chromium.org/issues/461650570
- lopdf issue #449: PDFium/PDF.js "salvage" corrupt files in recovery mode
  where stricter parsers fail — consistent with probe finding that most page-2
  corruptions degrade to empty/recovered pages inside PDFium.
  https://github.com/J-F-Liu/lopdf/issues/449

## Change (shared page-read seam)

Opt-in best-effort seam; strict paths keep fail-fast contracts (important:
`EntityRedactor` uses `extractAll`, and silently treating an unreadable page
as empty there could leak unredacted content).

- `text/TextExtractionResult.java` (new): result record with
  `List<PageText> pages` (always one per source page, in order),
  `List<PageFailure> failures` (`pageIndex` + `error`), `pageCount()`,
  `isPartial()`, `failedPageIndices()`. Lists are defensively copied/sealed.
- `text/PdfTextExtractor.java`: `extractAllBestEffort(PdfDocument)` and
  `extractAllBestEffort(Path)`. Per page: `extractPage` in try/catch
  (`RuntimeException` → empty `PageText` at the same index + recorded
  failure). `pageCount()` failures and document-open failures still
  propagate (nothing per-page to salvage). `extractPage`/`extractAll`
  unchanged.
- `JpdfiumCli.opText`: now uses the best-effort seam. Bad pages are emitted
  as empty page frames (page count preserved in output) and reported as a
  stderr warning naming the failed pages; exit code stays 0. Clean documents
  produce byte-identical output frames.

Deliberately not changed: `PdfRenderer.renderImages` (still strict;
`renderImages` probe confirms it also dies on the discriminating fixture).
An unloadable page has no readable size, so a count-preserving placeholder
image has no well-defined dimensions — that needs a converter-level policy
(blank page size), i.e. a follow-up in the image seam, not a silent skip
that would shift page alignment. `PdfDocument.forEachPage` likewise keeps
consumer-action semantics.

## Tests (fixture trio, all synthetic/in-code per `JpdfiumCliTest.threePageBytes` precedent)

Trio: clean 3-page; page-2 content-stream garbage; page-2 object `42`
(not a dict).

- `text/PdfTextExtractorSalvageTest` (integration-gated, 3 tests):
  - clean: best-effort == strict `extractAll`, no failures, 3 pages.
  - garbage: page 2 empty, PAGEONE/PAGETHREE present, count 3.
  - page-not-dict (discriminating): strict `extractAll` still throws
    `JPDFiumException`; best-effort returns 3 pages, neighbours' text
    present, failure recorded at index 1 mentioning `pageOpen`.
- `text/TextExtractionResultTest` (pure unit, 3 tests): partial/failure
  reporting, defensive copy + unmodifiable lists.
- `JpdfiumCliTest.textSalvagesBadMiddlePageInsteadOfFailingWholesale`
  (smoke-gated): CLI `text` exits 0, output contains PAGEONE + PAGETHREE
  and all three page frames, no PAGETWO.

## Verification (commands, exit codes)

Native: fetched prebuilt PDFium (`native/fetch-prebuilt-pdfium.sh
darwin-arm64`) and built the ABI-1 bridge from this tree
(`PKG_CONFIG_PATH=$(brew --prefix icu4c)/lib/pkgconfig:$(brew --prefix)/lib/pkgconfig bash native/build-real.sh`, exit 0). Artifacts are gitignored (`native/dist/`, `native/pdfium/`); no source dirty beyond the diff below.

- `./gradlew :jpdfium:integrationTest --tests "*PdfTextExtractorSalvageTest" --tests "*TextExtractionResultTest" --no-build-cache` — BUILD SUCCESSFUL; 3+3 tests, 0 failures.
- `./gradlew :jpdfium:cliTest --tests "*JpdfiumCliTest.textSalvagesBadMiddlePageInsteadOfFailingWholesale" --no-build-cache` — BUILD SUCCESSFUL; 1 test green.
- `./gradlew :jpdfium:cliTest --no-build-cache` (full class, regression) — BUILD SUCCESSFUL; 26 tests, 0 failures.
- `./gradlew :jpdfium:test --tests "stirling.software.jpdfium.text.*"` — BUILD SUCCESSFUL; 43 tests, 0 failures (3 integration-gated skipped in unit run, expected).
- `./gradlew :jpdfium:javadoc :jpdfium:spotlessCheck` — BUILD SUCCESSFUL.

Probe evidence logs: test XML under `jpdfium/build/test-results/` (round 1:
14 corruption variants — tolerant/empty; round 2: page-not-dict throws at
open, kills `extractAll`+`renderImages`). Probe test class was deleted and
replaced by the salvage tests above.

## Changed files

- `jpdfium/src/main/java/stirling/software/jpdfium/text/TextExtractionResult.java` (new)
- `jpdfium/src/main/java/stirling/software/jpdfium/text/PdfTextExtractor.java`
- `jpdfium/src/main/java/stirling/software/jpdfium/JpdfiumCli.java`
- `jpdfium/src/test/java/stirling/software/jpdfium/text/PdfTextExtractorSalvageTest.java` (new)
- `jpdfium/src/test/java/stirling/software/jpdfium/text/TextExtractionResultTest.java` (new)
- `jpdfium/src/test/java/stirling/software/jpdfium/JpdfiumCliTest.java`

## Remaining risks / follow-ups

- Image seam (`renderImages`, CLI `render`) still fails wholesale on an
  unloadable page; needs a placeholder-policy decision (see above).
- A native crash inside PDFium (Chromium 461650570 class) cannot be caught
  in-process; would need the existing worker/process-pool isolation.
- If `PdfPage.close()` throws after a successful extraction, the page is
  recorded as failed and its text discarded (conservative; matches
  fail-closed semantics).
- Downstream app converters (PdfToText/Docx/Epub in Stirling-PDF) still
  need to opt into `extractAllBestEffort` to benefit; the CLI `text` op here
  already does.
