Kern-writer spacing synth (FD567)
==================================

input.pdf is the hand-written one-page Helvetica PDF used to probe how
tracked/kerning text survives the JP text model that DOCX/PPTX/XLSX writers
consume. Construction is the FD518 TJ/Tc matrix (see synth/tj-kerning/ on
the FD518 branch for the per-line content stream); the lines that matter
here, top to bottom (12pt unless noted):

  1  [(A)150(V)80(a)60(n)40(c)50(e)] TJ     tight kerning -> "AVance", spacing 0
  2  [(H)-50(e)-50(l)-50(l)-50(o)] TJ       small TJ -> "Hello", spacing 0
  3  [(H)-120(e)-120(l)-120(l)-120(o)] TJ   TJ -120 -> "Hello", spacing 0
                                            (median ink gap 0.232em stays under
                                            the 0.20em baseline + 0.08em deadband)
  4  [(H)-200(e)-200(l)-200(l)-200(o)] TJ   letterspaced -> one word "Hello",
                                            letterSpacing > 0
  5-10 word gaps (TJ -180..-300, literal space, Tm fragments)
                                            -> "Hello world"
 11  [(S)-400(P)-400(A)-400(C)-400(E)-400(D)] TJ
                                            letterspaced heading -> one word
                                            "SPACED", letterSpacing ~4pt
 12  same + (D)-300(out)                  -> "SPACED out"
 13  (Tracked) Tj with 2 Tc                 -> "Tracked" (spacing under-reported, ~0)
 14  (Spread) Tj with 4 Tc                  -> "Spread", letterSpacing ~2.5pt
 15  (Tracked) Tj with 6 Tc                 -> "Tracked", letterSpacing ~4.4pt
 16  [(one)-450(two)-450(three)] TJ         -> "one two three"
 17-18 Big/Small gaps at 20pt/8pt           -> "Big gaps" / "Small gaps"

Probe on fork/main before the fix: lines 4, 11 and 12 extracted as
"H e l l o" / "S P A C E D" / "S P A C E D out" (PDFium synthetic spaces
split every tracked letter), and no spacing value was exposed at all, so a
writer joining words with spaces emitted literal spaced letters and could
never emit w:spacing/spc for Tc tracking. After the fix plainText is
output.txt and TextWord.letterSpacing() returns the estimates above
(consumers: DOCX w:spacing in twips via the 0.05pt threshold, PPTX spc in
centipoints clamped to +/-10%..50% of size; XLSX has no letter-spacing
attribute and relies on the intact word grouping).

Known residuals: Tc <= ~2pt and TJ word gaps <= 0.10em are not reported
(letterSpacing 0 / merged word) -- geometrically indistinguishable from
side bearings and intra-word TJ kerning.
