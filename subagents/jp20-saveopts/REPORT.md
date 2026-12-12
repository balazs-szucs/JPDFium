# jp20 Save-Options Validity Matrix (expert 15/20)

Branch: `fix/jp20-saveopts-signed-guard` (base `af02f44e2`, worktree `wt-jp20-saveopts`), pushed to fork `balazs-szucs/JPDFium`. No PR.
Evidence in this directory: `matrix-before.tsv`, `validated-before.tsv`, `matrix-after.tsv`,
`validated-after.tsv` (56 rows each: 4 inputs × 13 options + 4 INPUT rows), `validate_matrix.py`.
Generated PDFs were deleted after validation; the TSVs are the surviving record.

## Verdict (CRITICAL finding, fixed)

**Before:** 11 of 13 save routes silently invalidated a real CMS signature - output was
well-formed (qpdf `--check` clean, JPDFium/MuPDF reopen with identical pages/text) but the
signature's `/ByteRange` covered stale bytes (`openssl cms -verify` fails; for linearize /
compress-streams / qpdf-encrypt the retained `/ByteRange` even pointed past EOF).
Only the incremental appends preserved it. `docs/editing.md` documented this as
"verify signatures yourself", i.e. no guard at any save entry point except
`PdfCompressor` (warn/preserve) and `PdfXConverter` (refuse).

**After:** plain full saves of an unedited signed document emit the open-time bytes
verbatim (signature preserved, CMS-VALID); full saves of an edited signed document throw;
linearize, all qpdf optimize/compress/object-stream routes, version rewrites,
encrypt-on-save, qpdf encrypt/decrypt/copyEncryption, and output-intent rewrites refuse
signed input; incremental appends are unchanged and preserve.

## Inventory (where each "save option" actually lives)

`SaveOptions` itself has no structural flags (only `maxOutputBytes`, `verifyReopen`,
`durable`). The options in the brief are scattered across APIs:

| Option | API route | Mechanism |
|---|---|---|
| Full save | `PdfDocument.saveBytes()` / `saveTo(Path|channel|OutputStream)` / `saveToTempFile()` | PDFium `FPDF_SaveAsCopy` (`Fpdf_NO_INCREMENTAL` in bridge) |
| Incremental | `PdfDocument.saveBytesIncremental()` | PDFium incremental append |
| Linearized (fast web view) | `PdfLinearizer.linearize(Path,Path)` | qpdf `LINEARIZE` + object streams generate |
| Object streams | `PdfOptimizer.optimize/compress(...)` modes `GENERATE/PRESERVE/DISABLE`; `PdfStreamOptimizer` | qpdf writer |
| Compress streams | `PdfOptimizer` flags `COMPRESS_STREAMS\|RECOMPRESS_FLATE`, `STREAM_DATA_COMPRESS` | qpdf writer |
| Encrypt-on-save | `PdfEncryption.setEncryption(raw)` then save; `PdfSecurity.encrypt/encryptBytes` (qpdf file) | EPDF AES-256 in-memory / qpdf |
| Version target | `PdfVersionConverter.saveWithVersion*` (PDFium `FPDF_SaveWithVersion`); `forceVersion` (qpdf) | header rewrite / qpdf |
| Signature handling | none exposed (docs: "verify yourself") | - this gap is the bug |

## Inputs

| Class | Fixture | Size | SHA-256 (prefix) | Notes |
|---|---|---|---|---|
| normal | `basic-text.pdf` | 74,656 | `382ac9ea60bb0ba4…` | 1 page, PDF 1.4 |
| damaged-but-openable | `pdfs/external/cabinet/corruptionOneByteMissing.pdf` | 39,512 | `7423451704ef9cb3…` | qpdf: "operation succeeded with warnings" (xref missing); PDFium/MuPDF reconstruct xref and open |
| signed | `irs_f1040.pdf` | 220,237 | `3d31c226df0d189c…` | 2 pages, 3 revisions; real Adobe.PPKLite CMS (`adbe.pkcs7.detached`, `/ByteRange[0 206928 219198 1039]`); openssl verifies the input itself (CMS-VALID) |
| encrypted-empty-user | `basic-text.pdf` encrypted in-harness (AES-256, user `""`, owner `owner-secret`) | 85,598 | `1dd9fa49c83a68c5…` | opens with empty password |

Important detection fact: PDFium's native signature count returns **0** for the signed
fixture (its `/Perms` UR3 signature has no AcroForm signature field). Every guard below
therefore combines the native count with the byte scan `PdfCompressor` already uses
(`/ByteRange` + `/Type/Sig`|`/Type /Sig`|`/SubFilter`) - the same reason the compressor
falls back to markers for IRS forms.

## Method

- Harness: `SaveOptionsValidityMatrixTest` (integrationTest, real natives, headless JVM).
  Per input × option it saves, reopens in JPDFium (page count + per-page text hash), and
  records status/size/signature coverage. Probe mode emits `matrix.tsv`; strict mode
  asserts: successful outputs reopen equal, core routes succeed on `normal`, and signed
  rows either refuse or preserve the `/ByteRange`-covered SHA-256.
- External validator: `validate_matrix.py` - `qpdf 12.4.2 --check`,
  `mutool 1.28.5 info/draw -F txt`, linearized-dict parse (`/L`==file size, `/N`==pages,
  `/E`,`/H` in bounds), incremental checks (input is output prefix, `%%EOF` chain,
  3 successive edited incrementals), and for signed rows real CMS verification:
  extract `/Contents` DER + `/ByteRange` bytes, `openssl cms -verify -binary -noverify`.
- Discrimination (stash-free): strict mode on unfixed code **fails** (below); same test
  on fixed code **passes**. No stash was used; the fix was applied between the two runs.

## Before matrix (unfixed code)

Verdicts: **V** = valid (qpdf clean/warnings-only-as-noted, reopen pages+text identical
in JPDFium and MuPDF, structure checks pass). **SIG-INVALID** = signature destroyed
silently. **SIG-OK** = signature preserved (CMS-VALID).

| Option | normal | damaged | signed | encrypted-empty-user |
|---|---|---|---|---|
| full-saveBytes | V | V | **SIG-INVALID** (CMS rc4) | V |
| full-saveTo | V | V | **SIG-INVALID** (CMS rc4) | V |
| incremental | V | V (old broken xref retained → qpdf warnings) | SIG-OK | V |
| linearize | V (dict OK) | V (dict OK) | **SIG-INVALID** (ByteRange past EOF; dict itself OK) | V (dict OK) |
| objstm-generate | V | V | **SIG-INVALID** (CMS rc4) | V |
| compress-streams | V | V | **SIG-INVALID** (ByteRange past EOF) | V |
| objstm-disable-uncompress | V | V | **SIG-INVALID** (CMS rc4) | V |
| encrypt-on-save-pdfium | V | V | **SIG-INVALID** (CMS rc4) | V |
| encrypt-qpdf-file | V | V | **SIG-INVALID** (ByteRange past EOF) | V |
| version-1.4 | V | V | **SIG-INVALID** (CMS rc4) | V |
| version-2.0 | V | V | **SIG-INVALID** (CMS rc4) | V |
| version-force-qpdf-1.4 | V | V | **SIG-INVALID** (CMS rc4) | V |
| incremental-x3-edited | V (3 EOFs, prefix intact) | V | SIG-OK (CMS-VALID, 5 EOFs) | V |

Size sanity (before): outputs 0.5×–4.4× input, none zero-byte; signed full save 446,787 B
(2.0×), signed objstm-disable 959,100 B (4.4×) - inflated but valid PDFs. Linearized
outputs: `/L` equals actual file size, `/N` equals page count, first-page section (`/O`,`/E`,`/H`)
in bounds for normal/damaged/encrypted. Incremental: output has the input as a byte prefix;
successive edited incrementals reopen with the annotation/metadata edits visible and text
unchanged; old generations correctly shadowed.

Strict-mode discrimination run (before fix):
`./gradlew :jpdfium:integrationTest --tests "*SaveOptionsValidityMatrixTest*"` →
**BUILD FAILED**, 11 failures, each `signed/<option>: SILENT SIGNATURE INVALIDATION … coverMatch=false`.

## Fix

- `PdfSignatures`: `hasEmbeddedSignature(byte[]|Path)` (byte scan; streaming chunked scan
  for files) and `assertNotSigned(...)` guards for bytes/file/live-handle (live = native
  count + probe-serialization byte scan, which catches the count-invisible `/Perms` case).
  Shared refusal marker `REFUSAL_MARKER`.
- `PdfDocument`: full saves (`saveBytes`, `saveTo` path/channel/stream, `saveToTempFile`)
  of a signed document: unedited + source known → verbatim open-time bytes (verified by a
  pristine-open serialization comparison, mirroring `PdfCompressor`, so untracked
  read-handle edits are detected and refused); edited or sanitize-on-save → throw.
  Detection is cached per document. `saveBytesIncremental` javadoc documents the
  append-preserves-seal semantics and caller-side DocMDP/UR3 enforcement.
- Refuse signed input in: `PdfLinearizer.linearize`, all `PdfOptimizer`/`PdfStreamOptimizer`
  routes, `PdfVersionConverter` (saveWithVersion probe + forceVersion), `PdfEncryption.setEncryption`,
  `PdfSecurity.encrypt/encryptBytes/decrypt/decryptBytes/copyEncryption`,
  `PdfOutputIntent` rewrites.
- `PdfCompressor`: added `serializeLive()` raw-bridge fallback used only after its existing
  signed-modified warning, so its documented warn-and-serialize contract (and tests) are
  unchanged. This is the sole intentional exception: it warns where plain saves now refuse.
- `JpdfiumLib.saveBytesToTempFile` for the verbatim temp-file path (same staging validation).
- Docs: `docs/editing.md` (signatures + save semantics), `README.md`, `CHANGELOG.md`.
- Test fixture adjustments (incidental signed fixtures, see Risks):
  `HyphenatedWordRedactTest` now redacts unsigned `basic-text.pdf` instead of signed `irs_w2.pdf`;
  `PdfCompressorGateTest` builds its protected-signed fixture via the lower qpdf layer
  directly, since the public encrypt route now refuses signed input.

## After matrix (fixed code)

| Option | normal | damaged | signed | encrypted-empty-user |
|---|---|---|---|---|
| full-saveBytes | V | V | SIG-OK (verbatim, 220,237 B, CMS-VALID) | V |
| full-saveTo | V | V | SIG-OK (verbatim, CMS-VALID) | V |
| incremental | V | V | SIG-OK (CMS-VALID) | V |
| linearize | V | V | **REFUSED** | V |
| objstm-generate | V | V | **REFUSED** | V |
| compress-streams | V | V | **REFUSED** | V |
| objstm-disable-uncompress | V | V | **REFUSED** | V |
| encrypt-on-save-pdfium | V | V | **REFUSED** (at `setEncryption`) | V |
| encrypt-qpdf-file | V | V | **REFUSED** | V |
| version-1.4 | V | V | **REFUSED** | V |
| version-2.0 | V | V | **REFUSED** | V |
| version-force-qpdf-1.4 | V | V | **REFUSED** | V |
| incremental-x3-edited | V | V | SIG-OK (CMS-VALID) | V |

Refusals leave no output file. All non-signed rows are byte-for-byte the same verdicts as
before (same sizes except where the verbatim path applies), externally re-validated:
qpdf clean (damaged-input incremental rows still warn, by append-only design), MuPDF text
equal, linearized dicts OK, CMS-VALID on every signed success.

## Verification commands (all in `wt-jp20-saveopts`, real natives, headless)

| Command | Result |
|---|---|
| Probe matrix (before): `integrationTest --tests "*SaveOptionsValidityMatrixTest*" -Djpdfium.test.saveoptsProbe=true -Djpdfium.test.saveoptsOut=…/work-before` | BUILD SUCCESSFUL (probe) |
| `python3 subagents/jp20-saveopts/validate_matrix.py subagents/jp20-saveopts/work-before` | 56 rows; signed: 2 CMS-VALID, 8 CMS-INVALID, 3 ByteRange-out-of-file |
| Strict matrix (before fix) | **BUILD FAILED** - 11× `SILENT SIGNATURE INVALIDATION` |
| `:jpdfium:compileJava :jpdfium:compileTestJava` (`-Werror -Xlint:all`) | BUILD SUCCESSFUL |
| Strict matrix (after fix) → `work-after` | BUILD SUCCESSFUL |
| `python3 …/validate_matrix.py …/work-after` | signed: 4 CMS-VALID (2 full verbatim + 2 incremental), 9 REFUSED; all other rows valid |
| Targeted suites: `PdfCompressorGateTest, PdfDocumentTest, PdfSignatureDetailsTest, QpdfIntegrationTest, HyphenatedWordRedactTest, ContentModificationTrackingTest, PdfXConverterTest, PdfEncryptionCopyTest, PdfMergerAndSecurityTest, QpdfApiSurfaceTest` | BUILD SUCCESSFUL |
| `PdfMergeCorpusTest, PdfSplitCorpusTest, CropAllocationTest, RedactionSessionTest, RedactResultTest, SaveEncodingNativeSmokeTest, PdfMergeSplitFilesTest` | BUILD SUCCESSFUL |
| `:jpdfium:test --tests "*PdfRepairTest*" --tests "*PdfRepairFileBackedTest*" --tests "*RepairResultTest*" --tests "*RedactOptionsTest*"` | BUILD SUCCESSFUL |

## Residual risks / limitations

- Documents opened from a stream (no retained source bytes/path): verbatim preservation is
  unavailable. The native signature count still catches AcroForm signatures (edited → refused),
  but a `/Perms`-only signature on a stream-opened document can evade detection and take the
  serialize path. Same limitation as `PdfCompressor`'s marker gate.
- A signature dictionary compressed inside an object stream evades the byte scan
  (live-handle routes also probe-serialize after a full rewrite serialization, so a
  retained-but-stale dictionary is still caught there; pure file/bytes qpdf routes rely on
  the scan). The PDF spec discourages object-stream signature dictionaries.
- `PdfSignatures.assertNotSigned(MemorySegment)` probe-serializes the document, so
  `PdfVersionConverter.saveWithVersion*` and `PdfEncryption.setEncryption` now serialize
  twice. Correctness over speed; noted in code.
- Incremental appends to a signed file preserve the sealed revision but add post-signing
  revisions. Enforcing DocMDP/UR3 modification permissions remains the caller's duty
  (documented); the matrix "edited incremental" row proves the seal itself survives.
- Full-save refusal for edited signed documents is a breaking behavior change for callers
  that edited via tracked APIs and saved in full (previously silently invalidating).
  `PdfCompressor` is unaffected (warn-and-serialize retained). Callers must switch to
  `saveBytesIncremental()` or strip the signature first.
- MuPDF page counts show `?` for user-password-encrypted outputs (`mutool info` in 1.28.5
  has no password flag); those rows are verified by JPDFium reopen + qpdf with password.
- The full integration suite was not run (targeted suites above cover every touched class
  and the signed-fixture flows found by grep); a corpus-wide run may still surface a
  signed-fixture save in an untested path.

## Changed files

Main: `PdfDocument.java`, `panama/JpdfiumLib.java`, `doc/PdfSignatures.java`,
`doc/PdfLinearizer.java`, `doc/PdfOptimizer.java`, `doc/PdfStreamOptimizer.java`,
`doc/PdfVersionConverter.java`, `doc/PdfEncryption.java`, `doc/PdfSecurity.java`,
`doc/PdfOutputIntent.java`, `doc/PdfCompressor.java`.
Tests: `doc/SaveOptionsValidityMatrixTest.java` (new), `doc/PdfCompressorGateTest.java`,
`redact/HyphenatedWordRedactTest.java`. Docs: `docs/editing.md`, `README.md`, `CHANGELOG.md`.
Evidence: `subagents/jp20-saveopts/{REPORT.md,validate_matrix.py,matrix-before.tsv,validated-before.tsv,matrix-after.tsv,validated-after.tsv}`.
