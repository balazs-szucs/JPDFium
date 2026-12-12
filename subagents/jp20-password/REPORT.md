# JP20 - Password / Permissions Matrix

- Branch: `fix/jp20-password-open-matrix` (fork `balazs-szucs/JPDFium`, no PR)
- Base: `af02f44e2` (JPDFium-port-clone HEAD at worktree creation); worktree `wt-jp20-password`
- Fix commit: `3f07bb6f5` (this report landed in the following commit on the same branch)
- Truth engines: pikepdf 10.18.4 (fixture generation + open attempts), qpdf CLI 12.4.2 (`--json`, `--check`)
- JPDFium probe: `probe-before.txt` (pre-fix, port-clone prebuilt natives) / `probe-after.txt` (post-fix, rebuilt natives)
- Hermetic regression test: `jpdfium/src/test/java/stirling/software/jpdfium/doc/PasswordPermissionsTest.java` (PDFBox-generated fixtures, synthetic passwords only)
- Fixture generator: `gen/gen_fixtures.py`, truth extractor: `gen/truth.py` (both rerunnable; generated PDFs kept here as repros)

## Permission pattern used for every fixture

`print_lowres=T, print_highres=F, modify_other=F, extract=F, modify_annotation=T, modify_form=F, accessibility=T, modify_assembly=F`
→ stored `/P = -3356 (0xFFFFF2E4)` for R3+, `/P = -28 (0xFFFFFFE4)` for R2 (bits 9–12 do not exist pre-R3; reads back set).

## Open/deny matrix vs qpdf/pikepdf truth (identical BEFORE and AFTER except §Bugs)

Candidates: `none` = `PdfDocument.open(path)`, `empty` = `open(path,"")`, `user`/`owner`/`wrong` = `open(path,pw)`.
Byte[] overloads matched the path overloads in every cell probed.

| Fixture | none | empty | user | owner | wrong | qpdf/pikepdf truth |
|---|---|---|---|---|---|---|
| plain | OPEN | OPEN | OPEN | OPEN | OPEN | OPEN all (password ignored, unencrypted) |
| r2_rc4_40 (V1 R2) | DENY PwExc | DENY PwExc | OPEN | OPEN | DENY PwExc | same |
| r3_rc4_128 (V2 R3) | DENY PwExc | DENY PwExc | OPEN | OPEN | DENY PwExc | same |
| r4_aesv2_128 (V4 R4 AESV2) | DENY PwExc | DENY PwExc | OPEN | OPEN | DENY PwExc | same |
| r4_rc4_128 (V4 R4 RC4) | DENY PwExc | DENY PwExc | OPEN | OPEN | DENY PwExc | same |
| r5_aesv3_256 (V5 R5) | DENY PwExc | DENY PwExc | OPEN | OPEN | DENY PwExc | same |
| r6_aesv3_256 (V5 R6) | DENY PwExc | DENY PwExc | OPEN | OPEN | DENY PwExc | same |
| owneronly_r4_aesv2 (user="") | OPEN | OPEN | DENY PwExc | OPEN | DENY PwExc | same (none/empty = empty user password) |
| owneronly_r6_aesv3 (user="") | OPEN | OPEN | DENY PwExc | OPEN | DENY PwExc | same |
| pubsec (hybrid, see below) | DENY PwExc | DENY PwExc | OPEN | OPEN | DENY PwExc | same (qpdf warns + Standard fallback) |
| pubsec_pure (garbage O/U) | DENY PwExc | DENY PwExc | DENY PwExc | DENY PwExc | DENY PwExc | same (deny-all) |

`DENY PwExc` = typed `stirling.software.jpdfium.exception.PdfPasswordException`, no crash, no hang, in every cell.

Empty-user semantics match the SOC reference (`fix/encryption-empty-user-password`, commit `b55ef17a`):
owner-only files open transparently with no/empty password. Retained documented divergence:
`open(path, null)` throws `IllegalArgumentException` by design (pinned by `LifecycleTest.passwordContractMatrix`);
the transparent paths are `open(path)` and `open(path, "")`.

No local "killer encrypted set" corpus was found (searched `wt-killer` synth resources and
JPDFium test resources); the pikepdf-generated R2–R6 set above covers RC4-40/128, AESV2-128, AESV3-256 (R5+R6).

## Permission-flag accuracy (`PdfDocument.permissions()`, BEFORE = AFTER)

Effective permissions (PDFium `FPDF_GetDocPermissions`), NOT always stored `/P`:

| Open mode | Readback | vs `/P=-3356` truth |
|---|---|---|
| user (or empty-user) | `0xFFFFF2E4` | exact per flag: print=T, printHi=F, modify=F, copy/extract=F, annot=T, fill=F, accessibility=T, assemble=F |
| owner | `0xFFFFFFFC` (-4) | all granted (effective owner access inflates past `/P`) |
| unencrypted | `0xFFFFFFFF` (-1) | all bits set |

API inventory: no boolean `canPrint/canCopy/...` helpers exist. Flags are the raw bitmask via
`PdfDocument.permissions()`, `PdfMetadata.permissions()`, `PdfEncryption.permissions(rawDoc)`, with constants
`PdfSecurity.PERM_*` (identical bits to `EmbedPdfDocumentBindings.EPDF_PERM_*`).
User-vs-owner distinction for callers: the `permissions()` value itself (owner ⇒ all-granted), plus
`QpdfLib.inspect(path,pw)` JSON `owner_password_matched`/`user_password_matched` (both probed correct in every cell),
plus `PdfEncryption.unlockOwner/isOwnerUnlocked(rawDoc)` on an already-open document.
Semantics now documented in javadoc (previously undocumented owner inflation).

Per-flag BEFORE→AFTER: unchanged (correct); only the documentation was missing.

## Bugs found (repro-first) and fixed

### 1. `encrypt(keyLength=128)` silently produced AES-256/R5 - native, both encrypt paths
- BEFORE (probe-before): `PdfSecurity.encrypt(...,128)` reopened with `rev=5`.
- Root cause: `native/bridge/src/jpdfium_qpdf.cpp` `encryptPdf()` and `applyEncryption()` called
  `setR5EncryptionParameters` (AES-256) in the non-256 branch.
- Fix: `setR4EncryptionParametersInsecure(..., encrypt_metadata=true, use_aes=true)` at both sites.
- AFTER (probe-after): `rev=4`, permissions preserved (`PERM_EXTRACT` denied as requested).
- Javadoc corrections: `PdfSecurity.encrypt/encryptBytes` said "128 for AES-128 (R5)"; now "(R4/AESV2)"
  (same stale comment in `QpdfIntegrationTest`).

### 2. `decrypt(Path, wrongPassword)` threw generic `JPDFiumException`, not typed
- BEFORE: `JPDFiumException: PDF decryption failed`. Native decrypt collapses all failures to rc=-1 / null.
- Fix (`PdfSecurity.decrypt`): on failure, PDFium-oracle probe (`passwordOpens`); if the password is the
  problem, throw `PdfPasswordException`. Non-auth failures keep the generic exception; no output published.
- AFTER: `PdfPasswordException: Invalid password for: <input>`.
- `decryptBytes` keeps its documented null-on-failure contract (pinned in test).

### 3. `securityHandlerRevision()` returned -1 for unencrypted files, documented as 0
- BEFORE: `rev=-1` on plain.pdf (PDFium native value leaked).
- Fix: normalize `<0 → 0` in `PdfDocument.securityHandlerRevision()` and `PdfMetadata.securityHandlerRevision()`
  (`PdfEncryption.securityRevision` delegates to the latter). Callers use `> 0`, unaffected.
- AFTER: `rev=0` on plain; encrypted revisions unchanged (2/3/4/5/6 per fixture).

### Minor
- `PdfEncryption.setEncryption` double-wrapped its own `JPDFiumException` in a new one; now rethrown as-is.

## Save-side matrix (BEFORE → AFTER)

| Producer | Reopen user | Reopen owner | Reopen wrong/none | Revision |
|---|---|---|---|---|
| `PdfSecurity.encrypt bits=128` | OPEN | OPEN | DENY PwExc | BEFORE rev=5 (bug) → AFTER rev=4 |
| `PdfSecurity.encrypt bits=256` | OPEN | OPEN | DENY PwExc | rev=6 |
| `PdfEncryption.setEncryption(user,owner,PRINT\|COPY)` + save | OPEN, perms=print+copy only | OPEN all-granted | DENY PwExc | rev=6 |
| `setEncryption("",owner,...)` (owner-only) | n/a (empty) OPEN transparent; `unlockOwner(owner)=true` | OPEN | DENY PwExc | rev=6 |

## PubSec verdict

- Hybrid fixture (real Standard AESV2 file with `/SubFilter /PubSecV1` added by incremental update):
  qpdf warns "file uses encryption SubFilters, which qpdf does not support" then falls back to Standard
  O/U validation (opens with user/owner). JPDFium/PDFium behaves identically - cell-for-cell parity.
- Pure fixture (PubSecV1 dict, garbage O/U, on a plain base): qpdf deny-all
  (`invalid password` after the SubFilter warning); pikepdf `PasswordError` deny-all;
  JPDFium `PdfPasswordException` deny-all - clean refusal, no crash/hang.
- Real certificate-secured PubSec content is undecryptable without the recipient key for every
  password-based engine; refusal is the correct verdict. SOC-side judgement (BC absent → refuse)
  is consistent with the JPDFium pure-cell result.

## Native-bound functions exercised

- Open/auth: `FPDF_LoadDocument(path,password)`, `FPDF_LoadMemDocument(bytes,len,password)`
  (bridge `jpdfium_doc_open{,_protected,_bytes,_bytes_protected}` → `translatePdfiumError`
  `FPDF_ERR_PASSWORD → JPDFIUM_ERR_PASSWORD (-3)` → `JpdfiumLib.check` → `PdfPasswordException`)
- Permissions/revision: `FPDF_GetDocPermissions`, `FPDF_GetSecurityHandlerRevision`
- In-memory encrypt-on-save: EmbedPDF `EPDF_SetEncryption`, `EPDF_RemoveEncryption`,
  `EPDF_UnlockOwnerPermissions`, `EPDF_IsEncrypted`, `EPDF_IsOwnerUnlocked`
- File/bytes encrypt/decrypt/inspect/copy-encryption: qpdf `QPDFWriter::setR4EncryptionParametersInsecure`
  (fixed), `setR6EncryptionParameters`, `setPreserveEncryption(false)`;
  `QPDF::processFile/processMemoryFile` password validation; inspect JSON matched-flags

## Verification (commands + results, real natives, discrimination without stash)

Natives rebuilt locally for the C++ fix: `fetch-prebuilt-pdfium.sh darwin-arm64`
(pdfium-20261207-d70edea, component) + `build-real.sh` with
`PKG_CONFIG_PATH=/opt/homebrew/opt/icu4c/lib/pkgconfig` (rust + cmake; `native_smoke`/`handle_safety` built).

- Before/after discrimination: `probe-before.txt` (pre-fix code + prebuilt natives) vs
  `probe-after.txt` (post-fix code + rebuilt natives); `diff` shows exactly the three bug cells
  flipping (rev 5→4, decrypt generic→typed, plain rev -1→0) plus the new pubsec_pure deny-all cell. No `git stash` used.
- `./gradlew :jpdfium:integrationTest --tests PasswordPermissionsTest --tests QpdfIntegrationTest --tests PdfMergerAndSecurityTest --tests LifecycleTest --tests PdfEncryptionCopyTest`
  → BUILD SUCCESSFUL; PasswordPermissionsTest 6/6, QpdfIntegrationTest 9/9, LifecycleTest 22/22,
  PdfEncryptionCopyTest 26/26, PdfMergerAndSecurityTest 3/3 (0 skipped, real natives).
- Re-run after PMD restructure: PasswordPermissionsTest 6/6 again.
- `:jpdfium:pmdMain` / `:jpdfium:checkstyleMain`: fail only on pre-existing violations
  (12 PMD / 11 checkstyle in untouched files); zero in touched files.

## Residual risks / notes

- `QpdfLib.inspect` JSON reports `permissions:0` for unencrypted files (native inspect channel only;
  `PdfDocument.permissions()` correctly returns -1). Cosmetic; not fixed here.
- `decryptBytes(wrong)` still returns `null` by documented contract; only the file API is typed.
- R2 files have no bits 9–12; `printHi` reads back set from reserved bits (matches `/P=-28` truth).
- Owner-open permission inflation is PDFium effective-permissions semantics, now documented; callers
  needing literal stored `/P` should use qpdf inspection.
