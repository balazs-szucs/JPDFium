# PdfCompressEngine fixtures (JPDFium)

`input.pdf` is the phase-1 synthetic mixed-report file (text + photo + vector,
415,243 bytes). The `*.pdf` outputs were produced by this branch's
`PdfCompressEngine` wrapper over `PdfCompressor` on 2026-12-12.

| Preset   | Output bytes | % smaller |
|----------|-------------:|----------:|
| low      |      414,725 |       0.1 |
| medium   |       55,494 |      86.6 |
| high     |        4,042 |      99.0 |
| lossless |      414,725 |       0.1 |

JP low/lossless are structural-only on JPEG inputs in this build
(PreservationMode verify-rollback; see PdfCompressEngine class documentation).
Corpus medians (25-file phase-1 corpus, all-25 / image-12):
low 0.40 / 0.10, medium 32.91 / 86.64, high 33.57 / 98.84,
lossless 0.20 / 0.07. See the phase report for gate-by-gate PASS/FAIL.
