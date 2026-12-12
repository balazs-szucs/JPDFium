# JP20 FONT API (list/embed/subset) - wrapper surface inventory & fixes

- Role: JPDFium expert 10/20, FONT API. Scope: Java wrapper surface correctness only.
  Font parsing/subsetting depth is the SOC-side FONT sibling's scope.
- Worktree: `~/IdeaProjects/wt-jp20-fontapi`, branch `fix/jp20-fontapi-inventory`
  - base `af02f44e2` (port-clone `fix/leapfrog-headerfooter` head; includes audit fixes)
  - fix commit `f54d8ebec` "fix(fonts): make font listing APIs report document truth"
  - this report commit: see `git log` on the branch (report follows the fix commit)
- Push target: fork `balazs-szucs/JPDFium` (branch pushed; no PRs opened, per instructions).
- Natives: real (FULL) darwin-arm64 `native/dist` staged from `~/IdeaProjects/JPDFium-port-clone`
  (libjpdfium md5 `a3ea123b70ceaaa6eac62bf9c4c54327`, gitignored, restored in worktree for re-runs).
  All runs: `./gradlew :jpdfium:integrationTest --offline --tests ...` (real natives, headless).
- Sibling cross-ref: FONT sibling (wt-font-jp, branch `fix/font-colour-subset-retention`,
  commit `0f6bd48c4` "test(fonts): pin hb-subset colour-table retention") - test-only pin that
  `FontNormalizer.subset` retains COLR/CPAL. No sibling REPORT.md existed in wt-font-jp at
  writing time. Subset numbers below are wrapper-level (bytes/glyphs/coverage/extraction/render)
  and consistent with that pin.

## API inventory (wrapper surface)

| Surface | Producer(s) | Fields reported | Verdict (pre-fix) |
|---|---|---|---|
| `fonts.FontInfo(name,type,embedded)` + `isStandard14()` | **none** (orphan record; only its own test constructs it) | name/type/embedded | Dead API; `isStandard14` substring match -> false positives |
| `PdfFontAuditor.audit(doc)` -> `doc.FontInfo` | PDFium page-object scan (text + form XObjects + annot appearances) | baseName, familyName, embedded, weight, flags, italicAngle, fontDataSize, pages | Drawn-only; PDFium strips `ABCDEF+` for some embedded TT; substitute family/size/weight leak when not embedded; same-name merge |
| `PdfFontAuditor.auditAll(doc)` | audit + qpdf inventory join | same FontInfo shape (no subtype field) | Join key mismatch loses flags/weight/size/family for subset fonts; aggregates by name only |
| `PdfFontAuditor.inventory(doc)` -> `FontResource` | native qpdf walk (pages, XObject/Pattern, annot AP, AcroForm DR, Type3 resources) | baseName, subtype, encoding, embedded(program readable), hasDescriptor, cid, cidKnown, hasToUnicode, cidToGidMap, pages, object | Best truth; Java dropped nameless rows; native misses some docs (below) |
| `PdfFontAuditor.listFonts(doc)` -> `fonts.FontInfo` | **new in f54d8ebec** | name (exact /BaseFont), subtype, embedded | Resurrects orphan record with a real producer |
| `PdfFontEmbedder.embed/embedMissing/diagnose/embedMissingTo` | Java resolution (bundled pack + system dirs, metric-compatible groups, fsType gate) -> native qpdf rewrite (implicit subsetting for eligible simple TT) | embedded/unresolved lists + per-font `FontStatus` (byte[] variant) | Works; `embedMissingTo` drops status reasons (residual) |
| `FontNormalizer.normalizePage/All, fixToUnicode, repairWidths` | native (FreeType/HarfBuzz/qpdf bridge; several exports are `ERR_NOT_FOUND`-tolerant stubs in FontLib) | counts only | OK as counts; per-font detail not exposed |
| `FontNormalizer.classify/subset/extractFontData` | FontLib (FreeType classify, hb-subset) | classification record / subset bytes / raw program | No input validation (NPE / PdfCorruptException); `extractFontData` takes a raw `long` page handle |
| `EmbedPdfFonts` (registry) | native `EPDFFont_*` | registerMemFont id, permission, family/weight/italic/instanced, embedding policy (SUBSET/FULL), fallback order | Works; unknown id -> -1/empty (clean) |
| `model.FontName.fromName`, `model.FontType.fromName` | pure Java enums | - | fromName silent HELVETICA fallback; FontType exact-case only |
| `PdfDocument` / `PdfPage` | - | no `fonts()` listing method exists | Discoverability gap: listing lives only in `doc.PdfFontAuditor` |

## Coverage vs truth (225 PDFs swept: 215 test resources + 10 crafted; 222 with pdffonts truth, 441 font objects)

Truth: `pdffonts` (poppler, per-object rows; 3 docs unparseable by pdffonts) + `qpdf --qdf`
descriptor/object checks + hand-built crafted cases (`gen_cases.py`). Java side: one probe JVM
(`FontApiProbeTest`, kept in `repros/` below) emitting audit/inventory/auditAll rows per doc.
Scripts: `analyze.py` (v1), `analyze2.py` (object-deduped, pre-fix), `analyze_postfix.py`.

| Metric (object-deduped vs pdffonts) | Pre-fix | Post-fix |
|---|---|---|
| inventory name-object hit | 422/441 = **95.7%** (miss 19, extra 129) | 422/441 name-hit (misses are name-source diffs; see below), objects matched 434/441 by objID |
| inventory embedded agreement (by objID) | 422/423 = **99.8%** | 422/434 raw `program` field (11 Type3 rows: pdffonts `emb=yes` vs inventory `program=false`; consumers already treat Type3 as embedded) |
| audit() name hit | 203/441 = 46.0% | 205/441 = 46.5% (drawn-only by design; remainder mostly resource-only + subset-strip artifacts) |
| auditAll() name hit | 331/441 = 75.1% | 335/441 = 76.0% (name-keyed grouping remains; multiplicity preserved within subtype/embedding groups) |
| auditAll join-bug rows (size 0 in auditAll, >0 in audit) | **118** | **9** (PDFium strip collisions - native-bound) |
| audit() size leak (emb=false but fontDataSize>0) | **159 rows** | **0** |
| audit() weight=0 rows (doc promises -1 unknown) | **175** | **0** |
| auditAll resource-only sentinel (flags=0,w=-1,size=0) | 239 rows | flags now -1 (unknown); 13 rows with legit PDFium flags=0 remain |

Extras are mostly true positives pdffonts does not list (AcroForm DR, annot AP, unused
resources, Type3-nested, duplicate same-name objects e.g. `all_form_fields.pdf` Helvetica x9 -
verified against qpdf objects). Remaining inventory name misses (15 docs):
11 are unnamed Type3 fonts now **present by objID** after the parse fix but named `""` in
inventory vs pdffonts `[none]`/`SandT`/`FType3A`/`A` (poppler uses `/Name`/resource key);
`pdfjs_Brotli-Prototype-FileA` (5 fonts), `pdfjs_PDFBOX-4352`, `fuzz-flatten-malformed-ap`
inventory empty (native qpdf walk misses - Brotli streams/malformed AP, native-bound);
`utf8-name-font` `Café` vs `CafÃ©` is by-design Latin-1 byte preservation (pinned by existing test).

Flags spot-proof (embedded subsets, `irs_1099m.pdf`): PDFium audit flags == qpdf descriptor
`/Flags` for 7/7 fonts (32,32,32,32,96,34,32). Flags are trustworthy when a page font exists;
auditAll was discarding them (join bug), resource-only rows reported `0` instead of unknown.

## Crafted-case truth table (pre-fix behaviour; post-fix deltas noted)

| Case (`cases/`) | Truth (pdffonts/qpdf) | audit() | inventory() | auditAll() |
|---|---|---|---|---|
| `std14.pdf` (2 drawn, 3 resource-only, 1 DR-only) | 5 page fonts + Courier-Bold DR | 2 drawn only; substitute fam/size leak | all 6 correct | 6 rows; resource-only flags=0 (now -1) |
| `embedded-tt.pdf` (ABCDEF+ArialMT, Flags 33, real program) | emb, TrueType | name stripped to `ArialMT`; flags33/size773236 correct | exact name, emb | **lost page data** (fam="",w=-1,flags=0,size=0) -> fixed |
| `bogus-embedded.pdf` (FontFile2 = 10 garbage bytes) | pdffonts emb=yes (presence) | emb=false (PDFium falls back to substitute "Chrom Sans OTF" 15025B) | emb=true (stream>0 only) | emb=true + substitute fam/size - native-bound divergence (unparseable program) |
| `empty-program.pdf` (0-byte FontFile2) | pdffonts emb=yes (presence) | emb=false | emb=false | emb=false - only api-vs-pdffonts embedded disagreement in corpus (422/423) |
| `same-name.pdf` (Helvetica Type1 plain p1 + Helvetica TrueType embedded p2) | 2 objects, emb no/yes | **1 merged row**, emb=false, substitute size | 2 correct rows (Type1 noemb p0, TrueType emb p1) | **1 merged row** -> fixed: 2 rows |
| `type0-nonemb.pdf` / `type0-emb.pdf` (Identity-H CID) | CID TrueType no/yes | correct emb; nonemb fam = PDFium substitute | correct (subtype Type0, cid, toUnicode, gid) | correct |
| `lookalikes.pdf` (7 resource-only lookalike names) | 8 fonts incl. drawn Helvetica | Helvetica only (drawn) | all 8 exact | all 8; resource-only sentinels -> fixed (-1) |
| `flags-noprogram.pdf` (descriptor Flags=33, no program) | TrueType, emb=no | flags=33 matches descriptor; fam/size = substitute | emb=false, desc=true | same as audit pre-fix (size leak fixed) |
| `missing.pdf` (NoSuchFamilyXYZ drawn) | TrueType emb=no | reported; fam="Courier New" (PDFium substitute!) | reported, emb=false | reported; `embedMissing` -> unresolved `[NoSuchFamilyXYZ]`, reason "no matching font", output==input ✓ |

## Subset / embed proofs (post-fix numbers, probe-postfix.tsv)

| Operation | Result |
|---|---|
| `FontNormalizer.subset(Arial 773236B, codepoints of "Embedded Arial", retainGids=true)` | 18588 B (2.40%), classify TRUETYPE/glyphs 86, covers kept 'A'=true, dropped 'Z'=false |
| `subset(..., retainGids=false)` | 16368 B (2.12%), glyphs 12, same coverage verdicts |
| Embed that subset into `std14.pdf` Helvetica slot (`PdfFontEmbedder.embed`) | extraction **identical** ("Hello Helvetica / Times drawn"); full-page render (612x792x4 = 1938816 B) diff **0.243%** bytes, meanAbsDiff 0.344 (Arial glyph shapes vs PDFium substitute) |
| `embedMissing(std14.pdf)` (macOS system fonts resolved: Helvetica.ttc/Times.ttc/Courier.ttc/Symbol.ttf/ZapfDingbats.ttf) | embedded=[Helvetica, Times-Roman, Courier, Symbol, ZapfDingbats, Courier-Bold], unresolved=[]; extraction identical; render diff **0.291%**, meanAbsDiff 0.102; output inventory: all TrueType emb=true (Helvetica 416420B, Times 379520B embedded whole-face - subsetting did not fire for TTC-extracted faces here) |
| `embedMissing(missing.pdf)` | embedded=[], unresolved=[NoSuchFamilyXYZ], status reason "no matching font", returned bytes == input ✓; `diagnose()` agrees |
| `classify(Arial)` | TRUETYPE sfnt cmap glyphs=3381 upem=2048 kerning family=Arial ✓; garbage bytes -> PdfCorruptException (native-bound); null/empty -> IAE after fix |
| `EmbedPdfFonts.registerMemFont(Arial)` | id=1, family=Arial, weight=400, italic=false, perm=1 (EDITABLE), editAuth=true; unknown id -> perm -1 / family empty; after clear -> -1 ✓ |

## Standard-14 & missing-font fallback findings

- `fonts.FontInfo.isStandard14()` pre-fix: substring `contains` (case-insensitive) ->
  `HelveticaNeue-Bold`, `MyHelvetica`, `Symbola`, `ZapfDingbatsXYZ`, `MyCourierNew`,
  `NotCourier-Bold`, `CourierNew`, `HelveticaNeue` all **true** (8/10 lookalikes wrong).
  Post-fix: exact match after stripping `ABCDEF+` prefix (case-insensitive), null-safe.
  `ABCDEF+Helvetica` stays true; `Times`/`Arial` false (unchanged).
- `FontName.fromName()` pre-fix: unknown/null/empty/`Arial`/`TimesNewRoman`/trailing-space
  all silently -> HELVETICA (only callers: `Watermark.Builder.font(String)`,
  `HeaderFooter.Builder.font(String)`). Post-fix: trim + exact match, else
  `IllegalArgumentException` listing valid names. Note `helvetica` (lowercase) now rejected -
  PDF names are case-sensitive; builders fail fast instead of mis-setting text.
- `FontType.fromName()`: exact-case only (`truetype`/`Type 1`/`CIDFontType2` -> UNKNOWN).
  Native classify emits exact strings, so the classify path is unaffected. Left as-is (residual;
  a tolerant mapping would lose the distinction between unknown and unmapped-known).
- Missing-font reporting in embed path is good: per-font `FontStatus` with source/fsType/reason,
  unresolved list re-audited from output, CID/non-ASCII-without-ToUnicode refused with reason.
  Exception: file-backed `embedMissingTo` returns only lists (no statuses) - residual API asymmetry.

## Fixes in f54d8ebec (Java wrapper only; no native changes)

1. `fonts/FontInfo.isStandard14` exact-after-prefix-strip, null-safe. (`fonts/FontInfo.java`)
2. `model/FontName.fromName` fail-fast IAE on unknown/null (trim + exact). (`model/FontName.java`)
3. `PdfFontAuditor.auditAll`: join page data by subset-stripped name (prefer same embedding);
   group resources by (name, subtype, effective-embedded); rows keep inventory `/BaseFont`;
   append embedded page-only fonts (unnamed Type3) while excluding non-embedded PDFium
   fallbacks; resource-only flags sentinel `0 -> -1`. (`doc/PdfFontAuditor.java`)
4. `PdfFontAuditor.audit`: merge by (name, embedded) instead of name alone.
5. `FontInfo` contract honoured: `fontDataSize=0` when not embedded (PDFium substitute program
   no longer leaks, 159 corpus rows), weight `0 -> -1` (175 rows).
6. `parseInventory`: keep nameless font dictionaries (11 Type3 corpus fonts were dropped in Java).
7. New `PdfFontAuditor.listFonts(doc)` producing `fonts.FontInfo` (exact name + subtype + embedded).
8. `FontLib.classify/subset/getData`: null/empty (and negative fontIndex) -> IAE, mirroring `coversText`.

Tests: new `doc/PdfFontAuditorTruthTest` (7 tests), extended `fonts/FontInfoTest` (+2),
`fonts/FontNormalizerTest` (classify/subset validation pins updated).

## Verification (all `--offline`, real natives unless noted)

Fixed branch:
- `integrationTest` PdfFontAuditorTruthTest (7/7), PdfFontInventoryTest, FontInfoTest,
  FontNormalizerTest, Type3StructureFixtureTest, UncommonPdfStructuresTest - PASS
- `integrationTest` PdfFontEmbedderTest + PdfFontEmbedderRoundTripTest + BundledFontManifestTest
  + EmbedPdfFontsTest - PASS (10m49s)
- `integrationTest` PdfXConverterTest + PublicPdfFixturesTest + ExtendedPublicPdfFixturesTest
  + ContentModificationTrackingTest - PASS
- `:test` (stub) FontInfoTest (5/5), FontNormalizerTest (5/5), FontCoverageTest (3/3) - PASS
- Probe re-run post-fix (`out/probe-postfix.tsv`): coverage table above.

Discrimination (stash-free): detached worktree at base `af02f44e2` + only the new/updated tests
(listFonts test method removed there - API absent on base): **9 failures** -
PdfFontAuditorTruthTest 5/6 fail (join flags 32->0, same-name merge, size leak 15025,
flags sentinel 0, unnamed Type3 dropped; fallback-exclusion guard passes on base by design),
FontInfoTest 2 fail, FontNormalizerTest 2 fail (PdfCorrupt/NPE instead of IAE).
Base worktree deleted after the run.

## Residuals (native-bound or deferred - diagnosis only)

1. **PDFium subset-prefix stripping** (`FPDFFont_GetBaseFontName`): audit() names lose `ABCDEF+`
   for embedded TrueType (114/349 corpus audit rows affected). auditAll now compensates by
   stripped-name join, but two subsets with the same stripped name collide in audit()
   (9 corpus rows still lose page data, e.g. mozilla_tracemonkey Calibri-Bold x4). Proper fix
   belongs in the native PDFium patch. Also: audit() names are not valid `PdfFontEmbedder.embed`
   keys for such fonts - use inventory/listFonts names (documented in javadoc now).
2. **Native inventory blind spots** (qpdf C++ `inspectFonts`): empty inventory for
   `pdfjs_Brotli-Prototype-FileA`, `pdfjs_PDFBOX-4352`, `fuzz-flatten-malformed-ap`
   (Brotli streams / malformed AP resources PDFium handles but the qpdf walk misses).
   auditAll falls back to page audit only when inventory is wholly empty; partial misses
   (non-embedded dropped, embedded appended) remain - non-embedded page-only fonts are
   deliberately excluded because PDFium synthesizes fallback fonts (pinned by test).
3. **Bogus embedded programs**: inventory `embedded=true` when a FontFile stream is non-empty
   but unparseable (`bogus-embedded.pdf`); PDFium/audit() say false and substitute. No
   parseability check in the qpdf inventory - native-bound. pdffonts agrees with presence-only.
4. **`classify(garbage)`** surfaces native `PdfCorruptException` ("Invalid/corrupt PDF -
   fontClassify") - misleading exception type for raw font bytes; error mapping is native-side.
5. **audit() familyName** for non-embedded fonts is the PDFium substitute's family
   (`Chrom Sans OTF`, even `Courier New` for NoSuchFamilyXYZ). Documented in the record now;
   changing the value would break consumers expecting a resolved family.
6. **`embedMissingTo`** (file variant) has no `FontStatus` reporting - API asymmetry, Java-fixable later.
7. **`extractFontData(long pageHandle, ...)`** exposes a raw native handle in the public API
   (wrong/closed handle = native fault); should take `PdfPage`. Pre-existing, untouched here.
8. **No subtype in `PdfFontAuditor.FontInfo`**: auditAll rows still cannot report
   Type0/Type1/TrueType (use `inventory()`/`listFonts()`). Adding a record component is a
   breaking change; deferred.
9. `FontType.fromName` case/format sensitivity (see above) - left unchanged.

## Repros in this directory

- `gen_cases.py` + `cases/*.pdf` - 10 hand-built PDFs (regenerates with system Arial at
  `/System/Library/Fonts/Supplemental/Arial.ttf`).
- `FontApiProbeTest.java` - probe (copy to `jpdfium/src/test/java/stirling/software/jpdfium/jp20/`
  to re-run; writes `probe.tsv` next to `subagents/` by default path).
- `analyze.py`, `analyze2.py`, `analyze_postfix.py` - pdffonts-truth comparators.
- `out/analysis.txt` (pre-fix v1), `out/analysis2.txt` (pre-fix object-deduped),
  `out/analysis-postfix.txt`, `out/probe-postfix.tsv` (post-fix raw probe; pre-fix raw TSV was
  overwritten by the re-run - metrics preserved in the analysis files).
