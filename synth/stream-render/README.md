# stream-render (ghfeat-perf)

Scaling fixture + bench for one-page-at-a-time rendering in `PdfRenderer`.

- `gen_fixture.py <pages> <out.pdf>`: N letter pages with
  deterministic text + vector art.
- `StreamBench.java`: per-rep wall/process-CPU, sampled peak-heap
  delta and GC count/time for `renderCombinedImage(Iterable)` and
  `renderToMultiPageTiff(Path)`. Usage: `StreamBench <fixture> <dpi> <reps>`
- `StreamCheck.java`: prints combined-image dims + pixel SHA-256 and
  writes the TIFF for byte comparison. Usage: `StreamCheck <fixture> <dpi> <tiffOut>`
- `StreamRenderTest.java`: committed copy lives at
  `jpdfium/src/test/java/stirling/software/jpdfium/StreamRenderTest.java`;
  asserts streamed combined/TIFF output matches the list-based output
  pixel for pixel and `forEachRenderedImage` visits pages in order.
- `GhfeatPerfBenchTest.java`: JUnit variant of the bench (env-gated:
  `GHFEAT_BENCH=true GHFEAT_FIXTURE=… GHFEAT_MODE=both GHFEAT_REPS=3 GHFEAT_DPI=72`).

Measured (200 pages @72dpi, 3 reps/process, load 80-110):
TIFF sampled peak heap 997-1242 MB → 367-372 MB; combined image at
`-Xmx600m`: baseline OOMs in `combineVertically` (all page images
retained while stitching), candidate completes. Combined pixel hash
and TIFF bytes identical to baseline on this fixture (no-vips env;
with libvips present the streaming writer uses the ImageIO TIFF path,
same as `renderToMultiPageTiffBytes` already did).
