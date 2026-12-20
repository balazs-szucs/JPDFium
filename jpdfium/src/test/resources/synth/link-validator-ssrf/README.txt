PdfLinkValidator SSRF regression fixture
=======================================

input.pdf is a hand-built, single-page PDF 1.4 file with valid xref byte
offsets and a valid startxref. Open it in any PDF viewer to see four text
lines: one loopback web URL, one https URL, one web URL with user-info,
and one javascript: pseudo-URL.

How to inspect:
1. Open input.pdf in a PDF viewer; the text layer should show all lines.
2. Compare the expected enumeration and safety outcomes in expected.txt.
3. To exercise the code without network access, run the pure unit tests in
   jpdfium/src/test/java/stirling/software/jpdfium/doc/PdfLinkValidatorTest.java.
4. For a native-backed check, run sample S64_LinkValidation against input.pdf;
   enumerate() must report UNCHECKED and validate() must reject loopback and
   user-info URLs with INVALID_URL without connecting to those hosts.

The fixture is intentionally tiny (731 bytes) and contains no embedded files,
JavaScript actions, or external resources.
