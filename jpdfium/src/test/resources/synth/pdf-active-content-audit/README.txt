Synthetic fixture for PdfActiveContentAudit
============================================

input.pdf is a small, valid, hand-built one-page PDF 1.7 document generated with
exact byte offsets in the xref table and startxref value. The page displays the
text "PDF active content audit fixture" using the base-14 Helvetica font.

The catalog deliberately contains a benign, synthetic JavaScript OpenAction that
uses hex-obfuscated PDF names:

  /#4f#70enAction  -> /OpenAction
  /J#61vaScript    -> /JavaScript

The JavaScript payload is only a harmless app.alert string. It does not access
files, the network, or native code. The fixture exists so the static scanner can
be exercised against real obfuscation without requiring any native library.

expected.txt lists the expected overall risk, revision count, encryption and
active-content flags, plus the unique kind:severity pairs reported by
PdfActiveContentAudit.scan(input.pdf). The unit test compares the actual report
against this file.

How to inspect manually:

1. Confirm the header, xref offsets and startxref with a PDF validator such as
   qpdf --check input.pdf (when qpdf is installed).
2. Open input.pdf in a PDF viewer with JavaScript disabled, or inspect it as text
   with xxd or a text editor. The page renders as a normal one-page document.
3. Run the pure unit test PdfActiveContentAuditTest to verify that the scanner
   reports JAVASCRIPT, OPEN_ACTION and NAME_OBFUSCATION and overall risk HIGH.
