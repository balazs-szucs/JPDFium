TJ single-application render synth (FD579)
===========================================

input.pdf is a hand-written one-page PDF (base-14 Helvetica, no embedding,
612x792pt) whose content stream is a sequence of single-line text-showing
operations. Every line starts with "0 Tc 0 Tw" unless the line itself sets
Tc, because Tc/Tw persist across BT blocks in PDF text state. TJ numbers
are in thousandths of an em: displacement = -number/1000 * fontSize, so a
positive number tightens and a negative number loosens (12pt throughout).

Lines, top to bottom, and the pixel behaviour they pin at 144dpi:

  1  (Hello) Tj                                   control, ink width 26.0pt
  2  (AVa) Tj                                     control, ink width 22.0pt
  3  [(A)200(V)200(a)] TJ                         tightens by 4.8pt -> 17.0pt
  4  [(H)-400(e)-400(l)-400(l)-400(o)] TJ         loosens by 19.2pt -> 45.0pt
  5  [(Hello)-1000(world)] TJ                     12pt TJ word gap -> 66.0pt
  6  [(A)-1000(B)-1000(C)-1000(D)] TJ             4 clusters, centre span 61.2pt
  7  [(W)500(o)500(w)] TJ                         tightens by 12pt -> 14.0pt
  8  [(S)-300(P)-300(A)250(C)-300(E)250(D)] TJ    mixed -> 53.0pt
  9  (SPACED) Tj with 4 Tc                        Tc tracking -> 68.0pt

Expected widths are in output.txt (ink width in pt at 144dpi). They were
measured independently with MuPDF (`mutool draw -r 144`) and poppler
(`pdftoppm -r 144`): the two rasters agree to <0.5pt on every line width,
every ABCD cluster centre, and the Hello->world cluster gap (19.4pt).
Asserted by stirling.software.jpdfium.RenderTjKerningSynthTest, which
renders through PdfRenderer (native PDFium) and additionally checks the
relative single-application deltas (lines 3 and 4 vs their Tj controls)
and the line-6 cluster centre span. A double application of TJ would
roughly double those deltas/spans and fail every guard.

Render-path audit behind this synth (FD579): PdfRenderer, PdfPage,
PageOps, PdfImageConverter and PdfFormRenderer all delegate to the native
PDFium rasterizer, which applies TJ/Tc/Tw itself exactly once; no Java
code in those paths interprets TJ numbers or repositions glyphs. The
text-extraction word model (FD518, PdfTextExtractor.buildWords) consumes
TJ-derived synthetic spaces only to decide word breaks; it does not feed
any raster. The one native path that re-emits text, redaction fission
(jpdfium_redact_fission.cpp), detects non-uniform TJ deviations and
splits runs so survivors keep their original char origins instead of
re-adding TJ displacements. Watermark/HeaderFooter draw their own
literal strings and never consume extracted TJ geometry.

Regeneration: input.pdf was produced by a small Python script writing
the content stream above into a minimal xref-table PDF (objects: catalog,
pages, page with Helvetica Type1 font, one content stream). output.txt
widths were measured from the MuPDF raster as described above.
