a11y-check — synth trio for PdfAccessibilityChecker (FD505)

input.pdf  Genuinely tagged 1-page PDF (StructTreeRoot + ParentTree + MCIDs,
           /MarkInfo << /Marked true >>) built with pikepdf: Document element
           with /Lang en-US, H1, P, and two Figure elements.
           Defects by construction:
             - no outline/bookmarks                    -> OUTLINE_MISSING
             - Helvetica Type1 (not embedded)          -> FONT_NOT_EMBEDDED
             - first Figure has neither /Alt nor /Title -> ALT_TEXT_MISSING
               (second Figure carries /Alt "Bar chart")
           Present by construction: tagged flag, /Title metadata
           ("A11y Check Fixture"), element /Lang, structure tree on page 1.
output.txt Expected PdfAccessibilityChecker.Report.toText() for input.pdf,
           captured from a real native-backed run (not hand-written).
           Asserted by PdfAccessibilityNativeSmokeTest (smoke-gated).

Regenerate input.pdf (pikepdf): 1 page, MediaBox 612x792, content stream with
MCIDs 0=H1 text, 1=P text, 2=Figure rect (no Alt), 3=Figure rect (/Alt of
second Figure set on its StructElem); StructElems Document(/Lang en-US) >
[H1, P, Figure, Figure(/Alt "Bar chart")]; ParentTree Nums [0, [H1,P,Fig1,Fig2]].

Verify:
  pure core (stub, no native):
    ./gradlew :jpdfium:test --tests "stirling.software.jpdfium.doc.PdfAccessibilityCheckerTest"
  native (real libjpdfium on java.library.path or via -Pjpdfium.testNatives=<platform>):
    ./gradlew :jpdfium:nativeSmokeTest --tests "*PdfAccessibilityNativeSmokeTest"
    ./gradlew :jpdfium:cliTest        --tests "*JpdfiumCliTest.checkAccessibilityReportsSignalsAndStrictGates"
  CLI: jpdfium check-accessibility input.pdf [--strict]   (alias: --check-accessibility)

Honest scope: heuristic triage of accessibility signals only. This is NOT a
PDF/UA conformance claim: no RoleMap resolution, no catalog /Lang read (no
wrapper binding exposes it), no marked-content/artefact validation, no
contrast measurement. Use veraPDF for conformance.
