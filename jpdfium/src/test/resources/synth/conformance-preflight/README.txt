Typed structural preflight fixture trio.

input.pdf is a valid PDF 1.7 file whose uncompressed XMP packet claims
pdfaid:part=2 and pdfaid:conformance=B. There is no separate expected PDF:
preflight produces a report, not a document. expected-report.txt lists the
findings PdfConformancePreflight.preflight(bytes, PDF_A_2B) should return:
the claim matches structurally, nothing fails, and the overall status stays
NOT_EVALUATED_EXTERNAL because full PDF/A validation is external (veraPDF).

Open input.pdf in a viewer to confirm one blank A4 page, then compare the
report with expected-report.txt. Automated checks are
PdfConformancePreflightTest (pure parsing) and
PdfConformancePreflightIntegrationTest (native-backed) under
jpdfium/src/test/java.
