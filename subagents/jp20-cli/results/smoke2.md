# JP20 CLI torture (smoke2) - 25/25 PASS

| case | verdict | rc | fails | stdout_head | stderr_head |
|---|---|---|---|---|---|
| A01-noargs | PASS | 2 |  |  | jpdfium - PDF processing CLI (GraalVM native)\n\nUsage: jpdfium <operation> <args...>\n\nOperations:\n\n  info |
| A06-unknown-op | PASS | 2 |  |  | jpdfium: unknown operation 'does-not-exist'\njpdfium - PDF processing CLI (GraalVM native)\n\nUsage: jpdfium < |
| A08-version | PASS | 0 |  | JPDFium CLI\nVersion:       1.3.4-SNAPSHOT\nRuntime:       JVM (OpenJDK 64-Bit Server VM 25.0.4.1)\nPlatform:  |  |
| A11-version-extra | PASS | 2 |  |  | jpdfium: version: expected 0 positional argument(s), got 1\nRun 'jpdfium help' for usage. |
| B01-extra-positional-flatten | PASS | 2 |  |  | jpdfium: flatten: expected 2 positional argument(s), got 3\nRun 'jpdfium help' for usage. |
| B05-foreign-flag-dpi-on-flatten | PASS | 2 |  |  | jpdfium: flatten: unrecognized flag --dpi\nRun 'jpdfium help' for usage. |
| B07-bool-force-eq-false | PASS | 2 |  |  | jpdfium: flatten: --force does not take a value\nRun 'jpdfium help' for usage. |
| B10-value-looks-like-flag | PASS | 2 |  |  | jpdfium: redact-words: missing value for --words\nRun 'jpdfium help' for usage. |
| B38-pages-range-huge-dos | PASS | 2 |  |  | jpdfium: pages: --range references page 2147483647 but the document has only 3 pages\nRun 'jpdfium help' for u |
| B42-rect-negative-wh | PASS | 2 |  |  | jpdfium: invalid rect: '0,0,-5,10' (width and height must be > 0)\nRun 'jpdfium help' for usage. |
| B50-watermark-nan-opacity | PASS | 2 |  |  | jpdfium: watermark: invalid value for --opacity: 'NaN'\nRun 'jpdfium help' for usage. |
| B54-bates-digits0 | PASS | 2 |  |  | jpdfium: --digits must be >= 1 (got 0)\nRun 'jpdfium help' for usage. |
| C04-flatten | PASS | 0 |  | flattened /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.5ql7qnr6/basic.pdf -> /pr |  |
| C26-merge | PASS | 0 |  | merged 2 files -> /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.y0k8sq1h/out.pdf\ |  |
| D09-render-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D11-split-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D18-bench-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| E03-split-existing-part-noforce | PASS | 2 |  |  | jpdfium: output already exists: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.6yh |
| E05-render-existing-png-noforce | PASS | 2 |  |  | jpdfium: output already exists: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.w5y |
| E06-merge-out-eq-input1-force | PASS | 2 |  |  | jpdfium: input and output must be different files: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/op |
| E09-flatten-symlink-alias-samefile | PASS | 2 |  |  | jpdfium: input and output must be different files: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/op |
| F02-info-encrypted-correctpw | PASS | 0 |  | File: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.ujhc1__n/enc.pdf\nSize: 76.77 |  |
| F03-text-encrypted-correctpw | PASS | 0 |  | extracted text from /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.hqg40pl1/enc.pd |  |
| F04-text-encrypted-wrongpw | PASS | 1 |  |  | jpdfium: Password required/incorrect - docOpenProtected: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000g |
| G09-info-locale-de | PASS | 0 |  | File: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.rxqytnq9/basic.pdf\nSize: 72. |  |
