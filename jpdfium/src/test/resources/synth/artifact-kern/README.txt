Artifact-boundary stitching synth (FD592)
==========================================

input.pdf is a hand-written one-page PDF (base-14 Helvetica, no embedding,
12pt throughout, "0 Tc 0 Tw" set once). Its content stream emits body text
fragments with header/footer/page-number artifacts interleaved BETWEEN the
fragments of one visual line or word. Lines keep the stream position of
their first fragment after stitching, so output.txt is NOT sorted by y.

Stream order, band by band (y = baseline):

 1  (Hel)@720, /Artifact BMC (FooterXYZ)@30 EMC, (lo)@720 continuation
    -> word split by a footer artifact: "Hello", then "FooterXYZ"
 2  (Hello )@680, /Artifact BDC header (RunningHeader)@760,
    (World)@680 continuation after a trailing real space glyph
    -> "Hello World", then "RunningHeader"
 3  (Hel)@640, /FmHeader Do (FormHeader@740), (lo World)@640 continuation
    -> "Hello World", then "FormHeader"
 4  (Hel)@600, /Artifact BMC graphics-only rule EMC, (lo)@600
    -> "Hello" (control: no text object intervenes, already extracted so)
 5  (Hello )@560, /Artifact page number (7)@540,560, (World)@560
    -> "Hello World 7" (control: same-baseline, PDFium itself reorders
       the chunks by x and already extracted correctly)
 6  (Hello)@520, /Artifact BMC (HDR)@780, ( World)@520 leading space
    -> "Hello World", then "HDR"
 7  (A)@480, /Artifact BMC (KernMark)@500, [(V)120(a)] TJ continuation@480
    -> "AVa" (TJ kerning-tight continuation), then "KernMark"
 8  (Hello)@440, /Artifact BMC (GapMark)@460,
    (World)@440 at one space-width advance gap, no space glyph
    -> "Hello World" (junction stays a word break), then "GapMark"

Probe findings behind the stitching in PdfTextExtractor.buildLines
(chars dumped via PdfTextExtractor on the case PDFs):

* PDFium includes artifact text and Form XObject text in the char stream,
  in stream (object) order. Between text objects on different baselines
  it inserts a synthetic CR (13) + LF (10) pair, width 0, height 0,
  size 1, at the end of the preceding chunk. Between same-baseline
  objects it instead reorders chunks by x and inserts a synthetic space
  (size 1) for word-sized gaps - same-baseline artifacts (case 5) and
  tight TJ continuations across them extracted correctly before the fix.
* A graphics-only artifact between fragments inserts no separator at
  all (case 4), and neither does a plain BT/boundary split at exact
  advance continuation (control): the split is caused specifically by
  the intervening different-baseline TEXT object, whose CR/LF plus the
  sequential y-grouping in buildLines put the continuation fragment in
  its own line ("Hel / FooterXYZ / lo" before the fix).
* Stitching re-joins sequential groups only when they share a baseline
  (|minY diff| <= half the smaller line height) and their x intervals
  are near-touching (gap <= 0.5em), which keeps neighbouring columns
  apart. Fragments are appended in stream order at the first fragment's
  position; no global geometric line sort is performed (that would
  reorder multi-column and right-to-left text).
* At a stitch junction the synthetic CR/LF pair is dropped. The junction
  stays a word break when a whitespace glyph sits on either side, or
  when the junction ink gap is >= 0.25em (one synthetic space is inserted
  in buildWords' terms); tight continuations merge into one word. This
  keeps case 8 ("Hello" + gap + "World") two words while case 1/7 merge.

Known residual ambiguity (not in this synth): a continuation placed at
a word-sized ink gap (>= 0.25em) with no space glyph is indistinguishable
from a real word gap and stays split ("Hel lo"); a continuation fragment
emitted before its left-hand fragment in the stream stays in stream
order. Artifacts that merely follow the body in the stream (no split
run) keep their stream position - lines are not globally re-sorted.

Regeneration: input.pdf was produced by a small Python script writing
the content stream above into a minimal xref-table PDF (objects:
catalog, pages, page with Helvetica Type1 font, one content stream, one
Form XObject /FmHeader). Continuation x positions use Helvetica AFM
advances (Hel = 18.00pt at 12pt, "Hello " = 30.67pt). output.txt is
PageText.plainText() for page 0 and is asserted by
stirling.software.jpdfium.text.ArtifactKernSynthTest.
