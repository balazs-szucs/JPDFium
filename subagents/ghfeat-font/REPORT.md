# GH-FEATURE 7/10: FONT territory: census + extrapolated features

Status: complete. 2 branches implemented, pushed to forks, no PRs/comments.

## Sibling audit overlap (not repeated)

Sibling `wt-font-jp` (commit `0f6bd48c4`, COLR/CPAL hb-subset retention pin) and
`wt-font-soc` (uncommitted in that worktree: COLR refusal in `Sfnt.subset`,
truncated-TT → SUBSTITUTE, missing-glyph verdict) own deep font audit. No
`subagents/font/REPORT.md` existed in any checkout at probe time. This report
targets extrapolated features neither covered: fallback chains, missing-glyph
subset policy, variable-font subsetting. Colour fonts were already taken by the
sibling and are not re-implemented here.

## GH census (searched, then rate-limited: `gh search issues`)

| Repo / source | Hit | Relevance |
|---|---|---|
| fonttools/fonttools #2606, #1059, #2977, #3833, #4086, #4448 | variable-font merge/instancer/fvar naming pain | VF data is easily lost or mislabelled by subsetters |
| fonttools/fonttools #2461 + web | "error while subsetting Bungee COLR"; COLR v0/v1 subsetting support added after bugs | colour subsetting (sibling took this) |
| fonttools/fonttools #1170 | subsetter drops nameIDs → font unusable | writer-side table retention |
| fonttools/fonttools #3649, #1393 | CFF2 instancing wrong shapes; output-flavour requests | CFF2/VF flavour handling |
| mozilla/pdf.js #11955, #4244 (via local FONT_RESEARCH matrix) | `disableFontFace` mutually exclusive: embedded vs fallback rendering cannot mix | per-font/per-codepoint fallback instead of global switch |
| apache/pdfbox-fonts / PDFBOX-922, -490, -940, PDFBOX-4036, -6293 | WinAnsi-only writer, missing name/post breaks AWT, missing predefined CMaps, invalid ToUnicode (glyphs mapping to 0), non-embedded CIDFontType2 wrong glyphs under Identity substitute | CMap/ToUnicode + CID horror stories (already addressed in local matrix RP/CP items) |
| PyMuPDF #530, PrinceXML forum | broken/incomplete ToUnicode CMaps corrupt extraction | same class |
| fontkit (foliojs/pdfkit #528, #121) | multiple faces under one family, TTF without Unicode cmap fails | font indexing by PostScript name |

Local matrix (`FONT_RESEARCH_ACTION_MATRIX.md`, untracked in main checkout)
already dispositions most CMap/CID/Type3/subset issues as ADDRESSED. Remaining
uncovered extrapolation ranked below.

## Extrapolated features, ranked

1. **Missing-glyph policy on subset (JP): IMPLEMENTED.** `FontNormalizer.subset`
   silently mapped uncovered codepoints to `.notdef` via hb-subset. pyftsubset/
   fontkit pain: blank characters, no signal. Fix: FAIL policy pre-checks coverage.
2. **Per-codepoint fallback chain (JP): IMPLEMENTED (same branch).** pdf.js's
   all-or-nothing `disableFontFace` is the ecosystem anti-pattern; browsers resolve
   per character. Ours had `coversText` per font and hardcoded script chains inside
   `PdfFontEmbedder`, but no public resolver. Fix: `FontFallbackChain.resolve`.
3. **Variable-font subset guard (SOC): IMPLEMENTED.** SOC `Sfnt.subset` keeps only
   RENDERING+LOOKUP tables, dropping `fvar/gvar/HVAR/...` while `sameGlyphs` still
   passes at the default instance: silent freeze to default axes. Sibling guarded
   COLR the same way; VF was the uncovered twin. Fix: refuse (return null).
4. Colour-font classification in `FontClassification` (JP): NOT implemented;
   sibling pins hb-subset COLR retention, classification reporting is follow-up.
5. TTC face indexing in classify/subset (JP): NOT implemented; pure-Java container
   inspector possible follow-up, lower pain evidence.
6. VF axis reporting (`fvar` inspector) (JP/SOC): NOT implemented; guard (3) removes
   the data-loss path without needing axis exposure.

## Branches

| Repo | Branch | Base | Commits (tip first) | Push |
|---|---|---|---|---|
| JPDFium (fork balazs-szucs/JPDFium) | `fix/ghfeat-font-fallback-chain` | `e4bac5f5e` | `6f34a51ef` fixture · `2fc3bba28` feat | pushed |
| Stirling-Office-Convert (fork) | `fix/ghfeat-font-variable-subset` | `386b68f8` | `4bee75ef` fixture · `77a19777` fix | pushed |

Worktrees: `~/IdeaProjects/wt-ghfeat7-jp`, `~/IdeaProjects/wt-ghfeat7-soc`.

### JP change (`2fc3bba28`)

- `fonts/FontFallbackChain.java` (new): `resolve(fonts, codepoints, policy)` →
  owners per codepoint, uncovered list, ownership `Segment` runs; `NOTDEF` keeps
  `-1`, `FAIL` throws listing every uncovered codepoint as `U+XXXX`.
- `exception/MissingGlyphException.java` (new).
- `fonts/FontNormalizer.java`: `subset(..., UncoveredPolicy)` overload; 3-arg
  legacy semantics unchanged.
- Test `FontFallbackChainTest` (5 tests): Liberation (no Arabic) + bundled
  NotoSansArabic chain, owners `[0,1,0,-1]`, FAIL listing, subset FAIL vs legacy
  silent control, covered-subset positive control, invalid inputs.

### SOC change (`77a19777`)

- `optimize/Sfnt.java`: `VARIABLE = {fvar,gvar,HVAR,MVAR,avar,cvar}`; `subset()`
  returns null if any present (caller keeps original program). `tidy()` untouched
  (directory-only rewrite, keeps variation tables).
- Test `SfntTest.aSubsetRefusesVariableFontsButTidyKeepsTheirVariationTables`:
  spliced fvar/gvar/HVAR into Liberation → subset null, tidy keeps tables,
  static control still subsets.

## Human fixtures

- JP `synth/font-fallback-chain/`: `input.pdf` (Latin + Arabic embedded runs),
  `output/resolution.txt` (owners `[0,1,1,0,-1]`, FAIL message), `README.md`.
- SOC `synth/variable-font-subset/`: `input.pdf` (spliced-VF program),
  `output/output.pdf` + `output/optimization.txt` (program tables/bytes identical,
  variation tables kept), `README.md`.

## Verification (headless)

JP natives: fresh worktree had only the 186K placeholder natives jar; staged the
12.5MB jar's dylibs (extracted `libjpdfium.dylib`+`libpdfium.dylib`, no rebuild)
and loaded via `-Djava.library.path` with the natives jar task excluded. Copying
the whole natives `build/` instead made the jar task double-xz (`*.dylib.xz.xz`,
checksum mismatch): reverted that approach.

- JP `:jpdfium:test --tests "stirling.software.jpdfium.fonts.*"`: **18/18 pass,
  0 skipped** (5 new).
- JP broader `--tests "*Font*"`: 110 tests, **2 failures** in
  `RedactionSessionTest.normalizeFonts{,OnPage}DoesNotThrow`
  (`Resource not found - fontNormalizePage`). Pre-existing environment artefact:
  symbol exists in the staged dylib (`nm _jpdfium_font_normalize_page`); failure is
  generated-binding lookup under the `loadLibrary` fallback, in code this branch
  does not touch. Not caused by this change; needs classpath-jar natives to run.
- SOC `:optimize:test` (full module suite): **BUILD SUCCESSFUL**.
- SOC `:optimize:test --tests ...SfntTest` on branch: pass (in suite above).

## Discrimination (second temp worktrees, `--no-build-cache`, no stash)

- JP base `e4bac5f5e` + only `FontFallbackChainTest`: compile fails
  (`MissingGlyphException` / `FontFallbackChain` do not exist): API absent on base.
- SOC base `386b68f8` + only new `SfntTest`: test **fails**: base `Sfnt.subset`
  returns a non-null hollowed subset for the spliced VF (variation tables dropped);
  branch returns null.

Discrimination worktrees removed after runs.

## Remaining risks

- JP: `coversText` is called once per chain font over all codepoints (early-exit
  when all assigned); fine for rewrite-time sizes.
- SOC: intentionally conservative: real VFs now skip glyf hollowing entirely
  (program kept whole) until a variation-aware subsetter exists.
- JP broader-suite 2 failures above are environmental; re-run `*Font*` with a
  properly packaged natives jar in CI.
