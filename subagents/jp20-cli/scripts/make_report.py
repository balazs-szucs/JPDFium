#!/usr/bin/env python3
"""Generate subagents/jp20-cli/REPORT.md from torture results JSON.
Merges before2/after2 overrides over before/after. Reads code-commit hash
from git (run BEFORE committing the report itself)."""
import json, subprocess, os

WT = "/Users/brios/IdeaProjects/wt-jp20-cli"
R = f"{WT}/subagents/jp20-cli/results"

def load(name):
    return {x["id"]: x for x in json.load(open(f"{R}/{name}"))}

before = load("before.json"); before.update(load("before2.json"))
after = load("after.json"); after.update(load("after2.json"))
ids = sorted(set(before) | set(after))
code_commit = subprocess.check_output(
    ["git", "-C", WT, "rev-parse", "HEAD"], text=True).strip()
base_commit = subprocess.check_output(
    ["git", "-C", WT, "rev-parse", "HEAD~1"], text=True).strip()

def npass(d): return sum(1 for x in d.values() if x["verdict"] == "PASS")
def short(argv):
    s = "jpdfium " + " ".join(argv)
    s = s.replace("/private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.XXXXXX/", "$DIR/")
    return s[:110]

rows = []
for i in ids:
    b, a = before.get(i, {}), after.get(i, {})
    exp = ""
    rows.append(f"| {i} | `{short(a.get('argv', b.get('argv', [])))}` | {b.get('rc','-')} ({b.get('verdict','-')}) | {a.get('rc','-')} ({a.get('verdict','-')}) |")

INV = """| op | usage (from `help`) | positionals | own flags beyond common |
|---|---|---|---|
| info | `info <input.pdf>` | 1 | - |
| text | `text <input.pdf> <output.txt>` | 2 | - |
| render | `render <input.pdf> <output-dir> [--dpi N]` | 2 | --dpi |
| merge | `merge <output.pdf> <input1.pdf> <input2.pdf> ...` | >=3 | - (no --password: qpdf API has none) |
| split | `split <input.pdf> <output-dir> [--pages-per N]` | 2 | --pages-per |
| redact-region | `redact-region <in.pdf> <out.pdf> --rect x,y,w,h [--color AARRGGBB] [--remove] [--page N]` | 2 | --rect --color --remove --page |
| redact-words | `redact-words <in.pdf> <out.pdf> --words a,b,c [--color AARRGGBB] [--remove] [--page N]` | 2 | --words --color --padding --remove --page |
| redact-pattern | `redact-pattern <in.pdf> <out.pdf> --pattern REGEX [--color AARRGGBB] [--remove] [--page N]` | 2 | --pattern --color --remove --page |
| flatten | `flatten <in.pdf> <out.pdf>` | 2 | --page (via forEachPage) |
| compress | `compress <in.pdf> <out.pdf> [--preset WEB\\|SCREEN\\|PRINT\\|LOSSLESS\\|MAXIMUM]` | 2 | --preset |
| auto-crop | `auto-crop <in.pdf> <out.pdf> [--margin F]` | 2 | --margin |
| watermark | `watermark <in.pdf> <out.pdf> --text TEXT [--opacity F] [--color AARRGGBB] [--size F] [--rotation F]` | 2 | --text --opacity --color --size --rotation |
| header-footer | `header-footer <in.pdf> <out.pdf> [--header TEXT] [--footer TEXT] [--size F]` | 2 | --header --footer --size |
| bates | `bates <in.pdf> <out.pdf> [--prefix P] [--start N] [--digits N]` | 2 | --prefix --start --digits |
| repair | `repair <in.pdf> <out.pdf>` | 2 | - (no --password: PdfRepair builder has none) |
| rotate | `rotate <in.pdf> <out.pdf> [--degrees 90\\|180\\|270]` | 2 | --degrees |
| mirror-h / mirror-v | `mirror-h <in.pdf> <out.pdf>` | 2 | - |
| grayscale | `grayscale <in.pdf> <out.pdf>` | 2 | - |
| background | `background <in.pdf> <out.pdf> --color RRGGBB` | 2 | --color |
| deskew | `deskew <in.pdf> <out.pdf> [--max-angle F] [--accuracy F]` | 2 | --max-angle --accuracy --min-confidence |
| scale | `scale <in.pdf> <out.pdf> [--paper A4\\|A3\\|LETTER] [--fit WIDTH\\|HEIGHT\\|PAGE]` | 2 | --paper --fit |
| pages | `pages <in.pdf> <out.pdf> --range 1-3,5,7-9` | 2 | --range |
| reverse | `reverse <in.pdf> <out.pdf>` | 2 | - |
| nup | `nup <in.pdf> <out.pdf> [--cols N] [--rows N]` | 2 | --cols --rows |
| sanitize | `sanitize <in.pdf> <out.pdf>` | 2 | - |
| toc | `toc <in.pdf> <out.pdf>` | 2 | - |
| version | `version` | 0 | - (--verbose/--quiet/--perf/--time accepted, no effect) |
| bench | `bench <input.pdf> [--dpi N] [--iterations N]` | 1 | --dpi --iterations |

Aliases: `help`/`--help`/`-h` (no args), `version`/`--version`/`-v`.
Common flags: `--force --quiet --verbose --perf --time --password` (password everywhere except merge/repair).
No stdin/stdout (`-`) support is claimed in help; see Residuals."""

report = f"""# JP20 CLI Correctness - Report

- Expert: 20/20 CLI CORRECTNESS (subagent of JPDFium port audit)
- Worktree: `~/IdeaProjects/wt-jp20-cli`, branch `fix/jp20-cli-torture`
- Base: `{base_commit[:12]}` (clone `~/IdeaProjects/JPDFium-port-clone` HEAD)
- Code+tests commit: `{code_commit}` (this report/docs commit follows it; see `git log`)
- Fork pushed: `balazs-szucs/JPDFium` branch `fix/jp20-cli-torture` (no PR)
- Method: black-box subprocess torture of the real JVM CLI (`JpdfiumCli.main`) -
  `scripts/torture.py`, temp dirs per case under the opencode temp root, outputs
  deleted after asserting, 2 threads max, `JAVA_TOOL_OPTIONS=-Djava.awt.headless=true`
  on every JVM. 161 cases: dispatch/help/version, usage parsing, happy path for
  all 29 ops, corrupt/missing inputs across code paths, overwrite/same-file,
  encrypted inputs, extension/content, locale. Raw evidence with full
  stdout/stderr/side-effects: `results/before.json`, `results/after.json`
  (+ `before2`/`after2` corrective reruns, merged below).
- Fixtures: `basic-text.pdf` (1p), hand-built 3-page PDF, `mozilla_tracemonkey.pdf` (14p),
  garbage/truncated/empty files, AES-256 encrypted PDF generated via
  `PdfEncryption.setEncryption` (`scripts/EncryptFixture.java`, user pw `s3cretPW!`).

## Command matrix (inventory)

{INV}

## Exit-code contract

| rc | meaning (after fixes) |
|---|---|
| 0 | real success: output fully published (atomic/staged), or read-only op completed |
| 1 | processing failure (corrupt input, wrong password, native op failure); no partial output left |
| 2 | usage error (bad/missing/foreign flags, bad values, arity, overwrite refusal, same-file refusal) |
| 70 | fatal Throwable/VM error (`OutOfMemoryError`, `VirtualMachineError`) |

`JpdfiumCli.run()` seam: usage errors return 2 inside `run()`; other exceptions
propagate (converted to 1 by `main()`, to `ERR 70` by `JpdfiumWorker`). Unchanged.

## Results summary

- BEFORE (base `{base_commit[:12]}`): {npass(before)}/{len(before)} encoded expectations pass.
- AFTER (code `{code_commit[:12]}`): {npass(after)}/{len(after)} encoded expectations pass.
- JUnit: `./gradlew :jpdfium:cliTest` - 31 tests pass after (25 pre-existing + 6 new).
- Discrimination (stash-free): new tests copied onto a detached base worktree -
  5/5 test methods FAIL on base code (huge-range test excluded: it hangs >45s on
  base, proven by torture case B38 TIMEOUT; see `results/discrimination-base-failures.txt`).

Expectations live in `scripts/torture.py`. Two harness expectations were revised
after BEFORE observation (documented in-case): G06 (missing output parents are
auto-created - consistent success behaviour, rc 0) and F05 (native `pageFlatten`
rejects encrypted docs even with correct password - clean rc 1 residual).
B67 expectation set to rc 2 after BEFORE showed rc 0 acceptance of `--opacity 10`.

## Defects fixed (repro-first; case ids -> before -> after)

1. **Extra positionals silently ignored** (`flatten in out extra` -> rc 0, output written).
   Strict per-op arity. B01, B02, B03: 0 -> 2, no output.
2. **Foreign flags silently ignored** (`flatten --dpi 72`, `rotate --page 1`, `info --preset PRINT` -> rc 0).
   Per-op flag whitelist built from handler consumption. B05, B06, B66: 0 -> 2.
3. **Boolean `--flag=value` acted as true** (`--force=false` overwrote, `--quiet=true` suppressed).
   B07, B08: 0 -> 2. `=` form now only for value flags.
4. **Missing flag value swallowed next flag** (`--words --quiet` used `--quiet` as the word list).
   B10: 1 -> 2. Value may still start with `--` via `--flag=--x` form.
5. **`version`/`help` ignored all arguments** (`version --bogus`, `version junk`, `help junk` -> rc 0).
   A05, A11, A12: 0 -> 2. A13 (`version --verbose`) still 0.
6. **Usage help printed to stdout with rc 2** (no-args and unknown-op mixed streams).
   Help now goes to stderr on error paths, stdout only for explicit `help`. A01, A06: stdout-help -> stderr-help, rc 2 preserved.
7. **Help operation order random per JVM** (`Map.copyOf` salted iteration; 3 runs = 3 orders - manual evidence).
   `LinkedHashMap` preserved; 3 runs identical after.
8. **Usage errors required native library load** (`ensureLoaded()` ran before parsing,
   so a bad flag could surface as fatal/processing instead of rc 2 without natives).
   Parse+validate first. (Structural; covered by strict tests passing without native errors.)
9. **No `--password` in CLI** although `PdfDocument.open(Path, String)` exists:
   every encrypted-input op failed rc 2 `unrecognized flag --password`.
   Added `--password` (and `--password=`) plumbing via `openInput()` to all
   single-input opens (transform/compress/pages/nup/split/text/render/info/bench);
   rejected with rc 2 on merge/repair (no password API - honest, not silently ignored);
   asserted secret/wrong-secret never appears in stdout/stderr. F02, F03, F06, F08: 2 -> 0;
   F04 wrong password: 2 -> 1 (no output); F01 no password: 1 (unchanged, now a clear password error).
10. **`pages --range` expansion DoS**: `--range 1-2147483647` on a 3-page doc expanded
    unboundedly (TIMEOUT >45s before) and the max-check ran only after expansion.
    Now opens first and bounds every token by the real page count during parsing.
    B38: TIMEOUT -> 2 (fast). B37/B27-B36/B39 unchanged correct.
11. **Non-finite float flag values produced rc 0 outputs** (`--opacity NaN`, `--margin NaN`,
    `--max-angle NaN`, rect `NaN,...`): `Float.parseFloat` accepts NaN/Infinity.
    `floatFlag` and `parseRect` now require finite values. B43, B50, B52, B58: 0/1 -> 2.
12. **Out-of-domain values accepted or misclassified as processing failures**:
    watermark `--size -1` rc 0, `--opacity 10` rc 0; auto-crop `--margin -5` rc 0;
    bates `--start -5` rc 0, `--digits 0/-1` rc 1 (library error); rect negative w/h rc 1.
    CLI now validates: size > 0, opacity in [0,1], margin >= 0, digits >= 1, start >= 0,
    rect w/h > 0 - all rc 2 usage. B42, B51, B53, B54, B55, B56, B67 -> 2 (B57 `--start 0` still 0).
13. **split/render overwrote existing outputs without `--force`** and wrote files directly:
    re-running silently clobbered `part-001.pdf`/`page-001.png`.
    E03, E05: 0+clobbered -> 2+sentinel intact; `--force` still works (E04).
14. **split/render created the output directory before opening the input** (empty dir left on failure),
    and partial parts/PNGs remained on mid-operation failure.
    Both now pre-validate targets, stage into a sibling temp dir, publish only on full success.
    D09-D12: rc 1 + empty dir -> rc 1 + no dir. G05 (outdir is a file) still rc 1.
15. **merge output could equal an input** (no same-file check; qpdf then failed rc 1,
    and the direct-write path risked clobbering under --force) and merge wrote directly to output.
    Now: per-input same-file rejection (rc 2), merge staged via sibling `.tmp` + atomic move.
    E06: 1 -> 2; E07: 2 -> 2 (clearer reason); E11 corrupt+`--force` sentinel preserved (was already, now by construction); D21/C26 unchanged pass.
16. **Same-file check bypassed via symlink/hardlink alias**: `flatten link.pdf real.pdf --force` -> rc 0 and
    overwrote the input's content (normalized-path equality only).
    `Files.isSameFile` when both exist. E09: 0+input changed -> 2+input byte-identical. E08/E10 unchanged pass.
17. **`version` printed no version** despite blurb "Print JPDFium version...".
    Now prints `Version: <build-stamped jpdfium-version.properties>` (same resource NativeDownloader uses).
    A08, A09, A10: 0-but-versionless -> 0 with `1.3.4-SNAPSHOT`.
18. **Locale-sensitive numeric output**: under de-DE, `info` printed `595,0 x 841,9 pt` and
    transform elapsed `(<0,12> s)` - breaks machine parsing. All numeric `printf`s pinned to `Locale.US`.
    G09, G10: comma -> dot.
19. **`bench` printed its report header to stdout before opening the input** (corrupt input: header + rc 1).
    Pre-validates the open first. D18: rc 1 + header -> rc 1, stdout empty. D19 unchanged.

Already-correct behaviour verified (no change): all 29 happy paths (C01-C30),
corrupt/missing -> rc 1 with no output for transform ops (atomic save), render/split
target semantics above aside (D01-D08, D13-D17, D20), overwrite refusal for
single-file outputs (E01/E02), content-based (not extension-based) input opening
(G01 rc 0 for PDF content named `.txt`; G02 rc 1 for text named `.pdf`),
rotate 0/-90/360 accepted (multiples of 90), lowercase enum values accepted.

## Case table (161 cases; expectations encoded in scripts/torture.py)

Invocation paths shortened (`$DIR` = per-case temp dir; password flags appear literally - they are throwaway fixture passwords, and the harness asserts they never appear in CLI output).

| case | invocation | before rc (verdict) | after rc (verdict) |
|---|---|---|---|
{chr(10).join(rows)}

## Residuals / not fixed (documented, out of CLI-layer scope or by design)

- **flatten on encrypted input fails rc 1 even with correct user AND owner password**
  (`Native error -99 - pageFlatten`, no partial output; verified manually for both passwords).
  Native/library limitation in `pageFlatten`, outside the Java CLI layer. Other ops
  (info/text/render/flatten-transform family via `openInput`) honour `--password` (F02/F03/F08 rc 0).
  Case F05 encodes the clean-failure expectation.
- **merge/repair cannot take a password**: qpdf file-merge and `PdfRepair.Builder` expose
  no password parameter, so `--password` is rejected rc 2 there (honest) and encrypted
  merge inputs fail rc 1 with no partial output (F07). Fix needs library API work.
- **No stdin/stdout support, and none is claimed**: `info -` treats `-` as a literal
  relative filename (rc 1 here), `text in -` writes a literal file named `-`
  (G07/G08 FACT cases). Adding `-` plumbing (needs stream opens/secret-safe stdout
  binary handling across all ops) is a feature decision, not a correctness fix.
- **Output filename extensions are not validated** (G03 `flatten -> out.txt` rc 0,
  G04 `text -> out.pdf` rc 0): content is written as requested; input detection is
  content-based (G01/G02). Documented behaviour of file-based tools; left as-is.
- **`pages --range` is a set**: duplicates removed, output in ascending page order
  (`3,1` extracts pages 1,3 - B39). No order-preservation is claimed by help text.
- **`--quiet` does not suppress payload ops** (`info`, `bench`, `version` still print;
  C29 vs C30): help says "suppress success messages" - payloads are not success messages.
  The native-smoke script (`native/cli-native-smoke.sh`) relies on `info --quiet` printing `Pages:`.
- **Duplicate flags are last-wins** (e.g. `--dpi 72 --dpi 300`); conventional, unchanged.
- **No per-operation help**: `info --help` is rc 2 `unrecognized flag` (A07) - same as before.
- **`JAVA_TOOL_OPTIONS` pickup line** on stderr is emitted by the JVM launcher when the
  env var is set (harness/mandated env), not by the CLI; harness strips it for verdicts.
- qpdf merge prints its own diagnostic lines to stderr on failure (F07) - library noise, rc still 1.

## Verification commands

```bash
export JAVA_TOOL_OPTIONS=-Djava.awt.headless=true
./gradlew :jpdfium:cliTest --no-daemon                     # 31 tests pass (darwin-arm64, staged natives)
python3 subagents/jp20-cli/scripts/torture.py --label after # 161 cases, results/after.json
```

Discrimination (stash-free): detached worktree at base + only `JpdfiumCliTest.java`
copied in; the 5 new test methods (excluding huge-range, see above) all FAILED on
base code and pass after - `results/discrimination-base-failures.txt`.

## Changed files

- `jpdfium/src/main/java/stirling/software/jpdfium/JpdfiumCli.java` (only production file)
- `jpdfium/src/test/java/stirling/software/jpdfium/JpdfiumCliTest.java` (+6 tests, 169 lines)
- `subagents/jp20-cli/` - this report, `scripts/` (torture harness, fixture maker, generator), `results/`
"""

open(f"{WT}/subagents/jp20-cli/REPORT.md", "w").write(report)
print(f"wrote REPORT.md  before {npass(before)}/{len(before)}  after {npass(after)}/{len(after)}  code={code_commit[:12]} base={base_commit[:12]}")
