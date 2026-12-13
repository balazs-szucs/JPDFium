annot-flags synth trio (FD525): annotation flag (ISO 32000-1 Table 165) visibility
matrix across output intents: screen render, print render, ANNOTATIONS flatten
(bake into content), FULL flatten / raster conversion.

input.pdf: one 200x400pt page with 8 highlight annotations, one per 50pt row
(top to bottom), each with a generated appearance in a distinct colour:
  A flags=4  (print)            red     (255,0,0)
  B flags=0  (plain)            green   (0,180,0)
  C flags=36 (noView|print)     blue    (0,0,255)
  D flags=32 (noView)           orange  (255,165,0)
  E flags=6  (hidden|print)     purple  (128,0,255)
  F flags=2  (hidden)           cyan    (0,200,200)
  G flags=5  (invisible|print)  magenta (200,0,128)
  H flags=1  (invisible)        brown   (120,80,0)
Generated with PdfAnnotationBuilder + PdfAnnotations.setFlags (same recipe as
FlattenApiTest.annotFlagsFixture); regenerate by re-running that fixture builder.

output.txt: expected row visibility per intent, sampled at row centres
(x=100pt, y-centre of each row) in a 72dpi render.

Expected semantics:
- [screen]  show A,B,G,H. noView (C,D) and hidden (E,F) are not drawn; the
  print bit is irrelevant on screen. PDFium draws invisible annotations of a
  known type (G,H); per spec the invisible bit suppresses display only for
  annotation types the viewer does not understand.
- [print]   show A,C,G only: print-flagged and not hidden. noView+print (C)
  prints even though it is never shown on screen.
- [flatten-annotations] bake A,B,C,D: every drawable annotation including
  noView markup; hidden (E,F) and invisible (G,H) markup is not baked
  (PDFium's FPDFPage_Flatten skips invisible annotations).
- [flatten-full] bake A,B only: FULL flatten/rasterisation follows the
  on-screen view (PdfDocument.flatten(FULL) javadoc: no-view, hidden and
  invisible annotations are left out). PdfPage.flatten(FULL) instead renders
  the page directly with screen flags and therefore also shows G,H; that is
  a direct screen render, not a bake.

Regression coverage: FlattenApiTest (singlePageAnnotationsFlattenBakesNoViewMarkup,
singlePageFullFlattenLeavesNoViewOut, annotFlagsSynthTrio,
annotationFlagHelpers). FD525 findings: before the fix, the single-page
ANNOTATIONS paths dropped noView markup that the batched pass baked, and the
single-page FULL / convertPageToImage paths baked noView markup that the
batched FULL pass excluded.
