Synthetic signature preflight fixture
=====================================

Files:
- input.pdf: minimal one-page PDF 1.7 with an AcroForm signature field
  named Signature1 (object 6) pointing to a signature dictionary. Object 5
  uses /SubFilter /adbe.pkcs7.detached, a valid /ByteRange, and a hex
  /Contents string containing a real CMS SignedData object. The CMS object
  embeds a self-signed RSA-2048 X.509 certificate and signs the document
  byte range with SHA-256 and RSA. The signature dictionary also carries a
  /Reference entry with /TransformMethod /DocMDP and /P 1.
- expected.txt: expected PdfSignaturePreflight report values.

How to inspect manually:
1. Open input.pdf in any PDF reader. The page is blank by design; the
   document exists to exercise the signature structures.
2. Check the xref table offsets with a text editor or with:
   qpdf --check input.pdf
3. Run PdfSignaturePreflight.inspect(Path.of("input.pdf")) and compare the
   report fields with expected.txt. The digest and embedded-key signature
   checks should both pass, and the trust-chain finding must remain
   NOT_EVALUATED_EXTERNAL because only the embedded certificate key is
   verified.
4. To inspect the certificate with OpenSSL, extract the hex between the
   /Contents <...> delimiters, decode it to DER, then run:
   openssl pkcs7 -inform DER -in contents.der -print_certs -text -noout
   openssl cms -cmsout -print -inform DER -in contents.der
   Trailing zero bytes after the DER object are the standard /Contents
   padding and are ignored by the preflight parser.

Notes:
- The embedded certificate is self-signed and has no trust anchor; it is
  used only to test embedded-key cryptographic verification offline.
- The document is cleanly signed with one revision, one matching %%EOF,
  no trailing bytes, and no post-signature updates.
