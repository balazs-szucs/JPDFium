ActualText replacement spacing with TJ adjustments inside (FD581)
==================================================================

input.pdf is a hand-written one-page PDF (base-14 Helvetica, no embedding).
Every span below shows placeholder "X" glyphs (unless noted) inside an
inline marked-content span with an /ActualText replacement; TJ numbers are
thousandths of an em (negative = extra space between shown glyphs). Lines
run top to bottom at 12pt; each BT sets "0 Tc 0 Tw" unless the line sets Tc.

 1  ActualText (Hello), (XXXXX) Tj                       -> Hello
 2  ActualText (Hello), [(X)-200...] TJ                  -> Hello
 3  ActualText (SPACED), [(X)-400...] TJ                 -> SPACED
 4  ActualText (Hello world), (XXXXXXXXXXX) Tj           -> Hello world
 5  ActualText (Hello world), TJ -400 between shown X    -> Hello world
 6  ActualText (one two three), TJ -300 shown word gaps  -> one two three
 7  ActualText (HelloWorld), TJ -300 shown word gap      -> HelloWorld
 8  (pro) Tj then ActualText (file) (XXXX) Tj, tight     -> profile
 9  ActualText (Hello) BT, (world) BT 3.36pt gap         -> Hello world
10  ActualText (Hello) then (world) Tj advance-tight     -> Helloworld
11  ActualText (Hello world), (XX) Tj + [(XX)-400(XX)] TJ in one span
                                                       -> Hello world
12  ActualText (AVance), positive TJ kerning shown       -> AVance
13  ActualText (Tracked), 6 Tc (XXXXXXX) Tj shown        -> Tracked
14  ActualText (Hello␣␣world) double space, TJ -400 shown -> Hello world
15  ActualText (Hi), TJ -400 over 8 shown X              -> Hi
16  ActualText (HelloWorldAgain), TJ -400 over 3 shown X -> HelloWorldAgain
17  ActualText (Hello) span then ActualText (world) span, tight
                                                       -> Helloworld
18  ActualText (Hello) span then [-300(world)] TJ        -> Hello world
19  (pro) BT, ActualText (file) TJ -400 BT at tight Tm   -> profile
20  same as 19 but Tm 3.36pt gap                         -> pro file
21  ActualText (Hello) TJ -400 BT, (world) BT tight Tm   -> Helloworld
22  same as 21 but Tm 3.36pt gap                         -> Hello world
23  ActualText (Hello␣) trailing space, TJ -400 shown, tight (world) BT
                                                       -> Hello world
24  (Hello) BT, ActualText (␣world) TJ -400 shown, tight Tm
                                                       -> Hello world
25  ActualText (HelloWorld) over two BT fragments in one BDC,
    second fragment Tm x=300 with TJ -400               -> HelloWorld
26  ActualText (Hello\tWorld) tab escape, TJ -400 shown  -> Hello World
27  ActualText (Hello\nWorld) newline escape, TJ -400 shown
                                                       -> Hello World
28  ActualText (Hello), hex-string TJ -400 shown [<58>...] -> Hello
29  ActualText (Hello), float TJ shown [-400.0...]       -> Hello
30  ActualText (HelloWorld), shown includes a space glyph
    with TJ -400 around it                             -> HelloWorld
31  ActualText (Hello world), TJ -150 shown              -> Hello world
32  ActualText (HelloWorld), TJ -100 shown               -> HelloWorld

Probe findings (PdfTextExtractor on origin/main, chars dumped):

* Replacement spacing is preserved in every case above. PDFium substitutes
  the whole /ActualText string for the span's first text object and skips
  the shown glyph items entirely (ProcessMarkedContent / kDone for later
  objects with the same marked-content dict), so TJ adjustments *inside*
  the span never generate synthetic spaces between replacement chars, and
  TJ word gaps in the shown text never split a replacement word. Spaces
  inside the replacement (edge cases 14, 23, 24, 26, 27:
  doubles collapse to one break; tab/newline become spaces) survive as
  sized space chars (width/height > 0) and break words normally.
* Word breaks *between* a span and neighbouring real text are decided by
  PDFium from the shown-glyph layout (ProcessInsertObject): tight Tm/Tj
  placement joins (lines 8, 10, 17, 19, 21), a 3.36pt gap splits via a
  size-1 synthetic space (lines 9, 18, 20, 22). Replacement-internal
  leading/trailing spaces override tight layout (lines 23, 24).
* Replacement char boxes are even tiles over the shown text object's rect
  (rect width / replacement length), so per-char widths are meaningless
  when replacement and shown lengths differ and TJ widened the rect
  (line 15: 48.6pt-wide chars; line 16: 2.2pt-wide chars). Word boxes
  still equal the shown rect. Upstream PDFium geometry; not changed here.
* Control (not in this trio): without /ActualText, [(H)-200(e)...] TJ
  extracts as "H e l l o" on origin/main (the FD518 TJ-kerning lane).
* Out of trio scope (probe-only, see FD581 report): structure-tree
  /ActualText reached via /MCID on a text-showing span is ignored by
  PDFium's text page (shown X glyphs extract, TJ-split); nested
  /ActualText spans duplicate/garble. Both need native/structured-tree
  work (leapfrog FD519 lane), not a small Java fix.

Regeneration: input.pdf was produced by a small Python script writing the
content stream above into a minimal xref-table PDF (objects: catalog,
pages, page with Helvetica Type1 font, one content stream). output.txt is
PageText.plainText() for page 0 and is asserted by
stirling.software.jpdfium.text.ActualTextSpacingSynthTest.
