# JP20 CLI torture (before) - 118/161 PASS

| case | verdict | rc | fails | stdout_head | stderr_head |
|---|---|---|---|---|---|
| A01-noargs | FAIL | 2 | stdout has forbidden 'jpdfium - PDF'; stderr lacks 'Operations:' | jpdfium - PDF processing CLI (GraalVM native)\n\nUsage: jpdfium <operation> <args...>\n\nOperations:\n\n  head |  |
| A02-help | PASS | 0 |  | jpdfium - PDF processing CLI (GraalVM native)\n\nUsage: jpdfium <operation> <args...>\n\nOperations:\n\n  bate |  |
| A03-dashhelp | PASS | 0 |  | jpdfium - PDF processing CLI (GraalVM native)\n\nUsage: jpdfium <operation> <args...>\n\nOperations:\n\n  bate |  |
| A04-h | PASS | 0 |  | jpdfium - PDF processing CLI (GraalVM native)\n\nUsage: jpdfium <operation> <args...>\n\nOperations:\n\n  toc  |  |
| A05-help-extra | FAIL | 0 | rc=0 want [2] | jpdfium - PDF processing CLI (GraalVM native)\n\nUsage: jpdfium <operation> <args...>\n\nOperations:\n\n  auto |  |
| A06-unknown-op | FAIL | 2 | stdout has forbidden 'jpdfium - PDF' | jpdfium - PDF processing CLI (GraalVM native)\n\nUsage: jpdfium <operation> <args...>\n\nOperations:\n\n  bate | jpdfium: unknown operation 'does-not-exist' |
| A07-info-help-flag | PASS | 2 |  |  | jpdfium: info: unrecognized flag --help\nRun 'jpdfium help' for usage. |
| A08-version | FAIL | 0 | stdout lacks '1.3.4' | JPDFium CLI\nRuntime:       JVM (OpenJDK 64-Bit Server VM 25.0.4.1)\nPlatform:      darwin-arm64\nBinary Path: |  |
| A09-version-long | FAIL | 0 | stdout lacks '1.3.4' | JPDFium CLI\nRuntime:       JVM (OpenJDK 64-Bit Server VM 25.0.4.1)\nPlatform:      darwin-arm64\nBinary Path: |  |
| A10-version-short | FAIL | 0 | stdout lacks '1.3.4' | JPDFium CLI\nRuntime:       JVM (OpenJDK 64-Bit Server VM 25.0.4.1)\nPlatform:      darwin-arm64\nBinary Path: |  |
| A11-version-extra | FAIL | 0 | rc=0 want [2] | JPDFium CLI\nRuntime:       JVM (OpenJDK 64-Bit Server VM 25.0.4.1)\nPlatform:      darwin-arm64\nBinary Path: |  |
| A12-version-bogus-flag | FAIL | 0 | rc=0 want [2] | JPDFium CLI\nRuntime:       JVM (OpenJDK 64-Bit Server VM 25.0.4.1)\nPlatform:      darwin-arm64\nBinary Path: |  |
| A13-version-verbose | PASS | 0 |  | JPDFium CLI\nRuntime:       JVM (OpenJDK 64-Bit Server VM 25.0.4.1)\nPlatform:      darwin-arm64\nBinary Path: |  |
| B01-extra-positional-flatten | FAIL | 0 | rc=0 want [2]; absent out.pdf present | flattened /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.uoyxkc1b/basic.pdf -> /pr |  |
| B02-extra-positional-info | FAIL | 0 | rc=0 want [2] | File: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.ka4t9ovg/basic.pdf\nSize: 72. |  |
| B03-extra-positional-text | FAIL | 0 | rc=0 want [2]; absent out.txt present | extracted text from /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.ebtay3lp/basic. |  |
| B04-unknown-flag | PASS | 2 |  |  | jpdfium: flatten: unrecognized flag --bogus\nRun 'jpdfium help' for usage. |
| B05-foreign-flag-dpi-on-flatten | FAIL | 0 | rc=0 want [2]; absent out.pdf present | flattened /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.qmjaab60/basic.pdf -> /pr |  |
| B06-foreign-flag-preset-on-info | FAIL | 0 | rc=0 want [2] | File: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.3w_o5rqk/basic.pdf\nSize: 72. |  |
| B07-bool-force-eq-false | FAIL | 0 | rc=0 want [2]; absent out.pdf present | flattened /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.61ij1owe/basic.pdf -> /pr |  |
| B08-bool-quiet-eq-true | FAIL | 0 | rc=0 want [2]; absent out.pdf present |  |  |
| B09-missing-flag-value | PASS | 2 |  |  | jpdfium: flatten: missing value for --dpi\nRun 'jpdfium help' for usage. |
| B10-value-looks-like-flag | FAIL | 1 | rc=1 want [2] |  | jpdfium: visual-only redaction (removeContent=false) was removed: content removal is mandatory - every redacti |
| B11-missing-positionals | PASS | 2 |  |  | jpdfium: flatten: missing required argument (expected 1 positional arguments)\nRun 'jpdfium help' for usage. |
| B12-missing-one-positional | PASS | 2 |  |  | jpdfium: flatten: missing required argument (expected 2 positional arguments)\nRun 'jpdfium help' for usage. |
| B13-info-missing | PASS | 2 |  |  | jpdfium: info: missing required argument (expected 1 positional arguments)\nRun 'jpdfium help' for usage. |
| B14-merge-one-input | PASS | 2 |  |  | jpdfium: merge requires: merge <output.pdf> <input1.pdf> <input2.pdf> ...\nRun 'jpdfium help' for usage. |
| B15-merge-noargs | PASS | 2 |  |  | jpdfium: merge requires: merge <output.pdf> <input1.pdf> <input2.pdf> ...\nRun 'jpdfium help' for usage. |
| B16-text-one-positional | PASS | 2 |  |  | jpdfium: text: missing required argument (expected 2 positional arguments)\nRun 'jpdfium help' for usage. |
| B17-bench-bad-int | PASS | 2 |  |  | jpdfium: bench: invalid value for --dpi: 'abc'\nRun 'jpdfium help' for usage. |
| B18-render-dpi0 | PASS | 2 |  |  | jpdfium: --dpi must be >= 1\nRun 'jpdfium help' for usage. |
| B19-render-dpi-neg | PASS | 2 |  |  | jpdfium: --dpi must be >= 1\nRun 'jpdfium help' for usage. |
| B20-render-dpi-frac | PASS | 2 |  |  | jpdfium: render: invalid value for --dpi: '1.5'\nRun 'jpdfium help' for usage. |
| B21-split-per0 | PASS | 2 |  |  | jpdfium: --pages-per must be >= 1\nRun 'jpdfium help' for usage. |
| B22-split-per-neg | PASS | 2 |  |  | jpdfium: --pages-per must be >= 1\nRun 'jpdfium help' for usage. |
| B23-rotate45 | PASS | 2 |  |  | jpdfium: --degrees must be a multiple of 90 (got 45)\nRun 'jpdfium help' for usage. |
| B24-rotate0 | PASS | 0 |  | rotated /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.esgl1h24/basic.pdf -> /priv |  |
| B25-rotate-neg90 | PASS | 0 |  | rotated /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.3wb6ortn/basic.pdf -> /priv |  |
| B26-rotate360 | PASS | 0 |  | rotated /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.75obrqpm/basic.pdf -> /priv |  |
| B27-pages-range-0 | PASS | 2 |  |  | jpdfium: pages: page numbers must be >= 1 (got '0')\nRun 'jpdfium help' for usage. |
| B28-pages-range-inverted | PASS | 2 |  |  | jpdfium: pages: inverted range '2-1'\nRun 'jpdfium help' for usage. |
| B29-pages-range-1-0 | PASS | 2 |  |  | jpdfium: pages: page numbers must be >= 1 (got '1-0')\nRun 'jpdfium help' for usage. |
| B30-pages-range-neg | PASS | 2 |  |  | jpdfium: pages: page numbers must be >= 1 (got '-1')\nRun 'jpdfium help' for usage. |
| B31-pages-range-trailing-dash | PASS | 2 |  |  | jpdfium: pages: invalid page token '1-'\nRun 'jpdfium help' for usage. |
| B32-pages-range-alpha | PASS | 2 |  |  | jpdfium: pages: invalid page token 'a'\nRun 'jpdfium help' for usage. |
| B33-pages-range-commas-only | PASS | 2 |  |  | jpdfium: pages: no pages in range ','\nRun 'jpdfium help' for usage. |
| B34-pages-range-empty | PASS | 2 |  |  | jpdfium: pages: no pages in range ''\nRun 'jpdfium help' for usage. |
| B35-pages-range-double-dash | PASS | 2 |  |  | jpdfium: pages: invalid page token '1-2-3'\nRun 'jpdfium help' for usage. |
| B36-pages-range-spaces-valid | PASS | 0 |  | extracted 2 pages /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.c34c7k17/three.pd |  |
| B37-pages-range-oob | PASS | 2 |  |  | jpdfium: pages: --range references page 999 but the document has only 3 pages\nRun 'jpdfium help' for usage. |
| B38-pages-range-huge-dos | FAIL | TIMEOUT | rc=TIMEOUT want [2] |  |  |
| B39-pages-range-order-31 | PASS | 0 |  | extracted 2 pages /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.lkh2p2io/three.pd |  |
| B40-rect-short | PASS | 2 |  |  | jpdfium: rect must be x,y,w,h (got '1,2,3')\nRun 'jpdfium help' for usage. |
| B41-rect-alpha | PASS | 2 |  |  | jpdfium: invalid rect: 'a,b,c,d' (expected x,y,w,h)\nRun 'jpdfium help' for usage. |
| B42-rect-negative-wh | FAIL | 1 | rc=1 want [2] |  | jpdfium: visual-only redaction (removeContent=false) was removed: content removal is mandatory - every redacti |
| B43-rect-nan | FAIL | 1 | rc=1 want [2] |  | jpdfium: visual-only redaction (removeContent=false) was removed: content removal is mandatory - every redacti |
| B44-color-bad | PASS | 2 |  |  | jpdfium: color must be RRGGBB or AARRGGBB (got 'xyz')\nRun 'jpdfium help' for usage. |
| B45-color-5hex | PASS | 2 |  |  | jpdfium: color must be RRGGBB or AARRGGBB (got '12345')\nRun 'jpdfium help' for usage. |
| B46-preset-typo | PASS | 2 |  |  | jpdfium: compress: invalid value for --preset: 'TYPO'\nRun 'jpdfium help' for usage. |
| B47-preset-lowercase | PASS | 0 |  | compressed /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.fqbv6zj6/basic.pdf -> /p |  |
| B48-paper-a5 | PASS | 2 |  |  | jpdfium: invalid value for --paper: 'A5' (expected A4, A3, LETTER)\nRun 'jpdfium help' for usage. |
| B49-fit-bogus | PASS | 2 |  |  | jpdfium: scale: invalid value for --fit: 'bogus'\nRun 'jpdfium help' for usage. |
| B50-watermark-nan-opacity | FAIL | 0 | rc=0 want [2]; absent out.pdf present | watermarked /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.t7rp65ac/basic.pdf -> / |  |
| B51-watermark-neg-size | FAIL | 0 | rc=0 want [2]; absent out.pdf present | watermarked /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.mzfjsyd7/basic.pdf -> / |  |
| B52-autocrop-nan-margin | FAIL | 0 | rc=0 want [2]; absent out.pdf present | auto-cropped /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.8dl3uasu/basic.pdf ->  |  |
| B53-autocrop-neg-margin | FAIL | 0 | rc=0 want [2]; absent out.pdf present | auto-cropped /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.72vq6thi/basic.pdf ->  |  |
| B54-bates-digits0 | FAIL | 1 | rc=1 want [2] |  | jpdfium: Flags = '0' |
| B55-bates-digits-neg | FAIL | 1 | rc=1 want [2] |  | jpdfium: Flags = '-0' |
| B56-bates-start-neg | FAIL | 0 | rc=0 want [2]; absent out.pdf present | bates-numbered /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.e55k4hn7/basic.pdf - |  |
| B57-bates-start0 | PASS | 0 |  | bates-numbered /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.eahca_6z/basic.pdf - |  |
| B58-deskew-nan | FAIL | 0 | rc=0 want [2]; absent out.pdf present | deskewed /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.imor_ulo/basic.pdf -> /pri |  |
| B59-headerfooter-none | PASS | 2 |  |  | jpdfium: header-footer requires --header and/or --footer\nRun 'jpdfium help' for usage. |
| B60-nup-cols0 | PASS | 2 |  |  | jpdfium: --cols and --rows must be >= 1\nRun 'jpdfium help' for usage. |
| B61-nup-cols-neg | PASS | 2 |  |  | jpdfium: --cols and --rows must be >= 1\nRun 'jpdfium help' for usage. |
| B62-bench-iter0 | PASS | 2 |  |  | jpdfium: --iterations must be >= 1\nRun 'jpdfium help' for usage. |
| B63-redact-page-oob | PASS | 2 |  |  | jpdfium: redact-region: page 99 is out of range (document has 3 pages)\nRun 'jpdfium help' for usage. |
| B64-redact-page0 | PASS | 2 |  |  | jpdfium: redact-region: page 0 is out of range (document has 3 pages)\nRun 'jpdfium help' for usage. |
| B65-flatten-page-oob-1p | PASS | 2 |  |  | jpdfium: flatten: page 2 is out of range (document has 1 pages)\nRun 'jpdfium help' for usage. |
| B66-rotate-foreign-page | FAIL | 0 | rc=0 want [2]; absent out.pdf present | rotated /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.ah2ajp0n/basic.pdf -> /priv |  |
| B67-opacity-over1 | PASS | 0 |  | watermarked /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.wi29fjl1/basic.pdf -> / |  |
| B68-int-overflow | PASS | 2 |  |  | jpdfium: render: invalid value for --dpi: '9999999999'\nRun 'jpdfium help' for usage. |
| C01-info | PASS | 0 |  | File: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.r39in_4e/basic.pdf\nSize: 72. |  |
| C02-text | PASS | 0 |  | extracted text from /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case._jmgm878/basic. |  |
| C03-render | PASS | 0 |  | rendered 1 pages -> /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.6j6g8etn/r\n |  |
| C04-flatten | PASS | 0 |  | flattened /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.0tu05w1p/basic.pdf -> /pr |  |
| C05-compress | PASS | 0 |  | compressed /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.ip5_dn1d/basic.pdf -> /p |  |
| C06-autocrop | PASS | 0 |  | auto-cropped /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.ec9h1j_d/basic.pdf ->  |  |
| C07-watermark | PASS | 0 |  | watermarked /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.yu81deqw/basic.pdf -> / |  |
| C08-headerfooter | PASS | 0 |  | added header/footer to /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.ytdwce9h/bas |  |
| C09-bates | PASS | 0 |  | bates-numbered /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case._mxvfh7_/basic.pdf - |  |
| C10-repair | PASS | 0 |  | repaired /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.1_oca9fs/basic.pdf -> /pri |  |
| C11-rotate | PASS | 0 |  | rotated /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.s_hfpfha/basic.pdf -> /priv |  |
| C12-mirror-h | PASS | 0 |  | mirrored /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.u5tocgkm/basic.pdf -> /pri |  |
| C13-mirror-v | PASS | 0 |  | mirrored /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.jw4dfa5t/basic.pdf -> /pri |  |
| C14-grayscale | PASS | 0 |  | grayscaled /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.sfxhwiga/basic.pdf -> /p |  |
| C15-background | PASS | 0 |  | added background to /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.v521hbhv/basic. |  |
| C16-deskew | PASS | 0 |  | deskewed /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.89g8_u4a/basic.pdf -> /pri |  |
| C17-scale | PASS | 0 |  | scaled /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.0by4_zn8/basic.pdf -> /priva |  |
| C18-reverse | PASS | 0 |  | reversed /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.crjgnbgr/basic.pdf -> /pri |  |
| C19-nup | PASS | 0 |  | laid out 2x2 N-up /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.9as_6c73/basic.pd |  |
| C20-sanitize | PASS | 0 |  | sanitized /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.m_ftug4g/basic.pdf -> /pr |  |
| C21-toc | PASS | 0 |  | added TOC to /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.pbv2zvqw/basic.pdf ->  |  |
| C22-bench | PASS | 0 |  | ================================================================================\nJPDFium Performance Benchmar |  |
| C23-redact-region | PASS | 0 |  | redacted /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case._668200t/basic.pdf -> /pri |  |
| C24-redact-words | PASS | 0 |  | redacted words in /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.8cb4rl16/basic.pd |  |
| C25-redact-pattern | PASS | 0 |  | redacted pattern in /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.gnasos65/basic. |  |
| C26-merge | HARNESS-ERROR | None | TypeError("'str' object does not support item assignment") |  |  |
| C27-split | PASS | 0 |  | split /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.64hswtuy/three.pdf into 2 par |  |
| C28-pages | PASS | 0 |  | extracted 2 pages /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.s41k8i3c/three.pd |  |
| C29-flatten-quiet | PASS | 0 |  |  |  |
| C30-info-quiet-payload | PASS | 0 |  | File: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.obswzivz/basic.pdf\nSize: 72. |  |
| D01-info-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D02-info-truncated | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D03-info-empty | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D04-info-missing | PASS | 1 |  |  | jpdfium: IO error - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.rn95fa |
| D05-text-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D06-text-truncated | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D07-flatten-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D08-flatten-empty | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D09-render-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D10-render-missing | PASS | 1 |  |  | jpdfium: IO error - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.uo5g27 |
| D11-split-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D12-split-missing | PASS | 1 |  |  | jpdfium: IO error - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.142pux |
| D13-compress-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D14-repair-garbage | PASS | 1 |  |  | jpdfium: repair failed: FAILED |
| D15-repair-empty | PASS | 1 |  |  | jpdfium: Input PDF bytes must be provided via .input() |
| D16-pages-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D17-nup-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D18-bench-garbage | FAIL | 1 | stdout has forbidden 'Performance Benchmark' | ================================================================================\nJPDFium Performance Benchmar | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D19-bench-missing | PASS | 1 |  |  | jpdfium: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.qguwkfbm/nope.pdf |
| D20-watermark-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D21-merge-corrupt-2nd | PASS | 1 |  |  | WARNING: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.ylkzljeo/garbage.pdf: can' |
| E01-flatten-existing-noforce | PASS | 2 |  |  | jpdfium: output already exists: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.xpe |
| E02-flatten-existing-force | PASS | 0 |  | flattened /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.4e932u9s/basic-text.pdf - |  |
| E03-split-existing-part-noforce | FAIL | 0 | rc=0 want [2]; unchanged s/part-001.pdf changed | split /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.r4_qy9yn/in.pdf into 3 parts  |  |
| E04-split-existing-part-force | PASS | 0 |  | split /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.kko0820u/in.pdf into 3 parts  |  |
| E05-render-existing-png-noforce | FAIL | 0 | rc=0 want [2]; unchanged r/page-001.png changed | rendered 1 pages -> /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.ggkgwel7/r\n |  |
| E06-merge-out-eq-input1-force | FAIL | 1 | rc=1 want [2] |  | jpdfium: qpdf merge files failed |
| E07-merge-out-eq-input1-noforce | PASS | 2 |  |  | jpdfium: output already exists: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.x0m |
| E08-flatten-dotdot-samefile | PASS | 2 |  |  | jpdfium: input and output must be different files: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/op |
| E09-flatten-symlink-alias-samefile | FAIL | 0 | rc=0 want [2]; unchanged real.pdf changed | flattened /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.7mlz_dab/link.pdf -> /pri |  |
| E10-flatten-samefile-plain-force | PASS | 2 |  |  | jpdfium: input and output must be different files: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/op |
| E11-merge-corrupt-force-preserves-out | PASS | 1 |  |  | WARNING: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.my_g1dwv/garbage.pdf: can' |
| F01-info-encrypted-nopw | PASS | 1 |  |  | jpdfium: Password required/incorrect - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/openc |
| F02-info-encrypted-correctpw | FAIL | 2 | rc=2 want [0]; stdout lacks 'Pages:' |  | jpdfium: info: unrecognized flag --password\nRun 'jpdfium help' for usage. |
| F03-text-encrypted-correctpw | FAIL | 2 | rc=2 want [0]; out out.txt exists=False want True |  | jpdfium: text: unrecognized flag --password\nRun 'jpdfium help' for usage. |
| F04-text-encrypted-wrongpw | FAIL | 2 | rc=2 want [1] |  | jpdfium: text: unrecognized flag --password\nRun 'jpdfium help' for usage. |
| F05-flatten-encrypted-correctpw | FAIL | 2 | rc=2 want [0]; out out.pdf exists=False want True |  | jpdfium: flatten: unrecognized flag --password\nRun 'jpdfium help' for usage. |
| F06-info-encrypted-eqpw | FAIL | 2 | rc=2 want [0]; stdout lacks 'Pages:' |  | jpdfium: info: unrecognized flag --password\nRun 'jpdfium help' for usage. |
| F07-merge-encrypted-nopw | PASS | 1 |  |  | jpdfium qpdf merge files: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.0o8x4rkb/ |
| F08-render-encrypted-correctpw | FAIL | 2 | rc=2 want [0]; out r/page-001.png exists=False want True |  | jpdfium: render: unrecognized flag --password\nRun 'jpdfium help' for usage. |
| G01-valid-content-txt-ext | PASS | 0 |  | File: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.9fmwvb7l/valid.pdf.txt\nSize: |  |
| G02-text-content-pdf-ext | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| G03-flatten-out-txt-ext | PASS | 0 |  | flattened /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.4axiiib0/basic.pdf -> /pr |  |
| G04-text-out-pdf-ext | PASS | 0 |  | extracted text from /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.33fxl29k/basic. |  |
| G05-render-outdir-is-file | PASS | 1 |  |  | jpdfium: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.67mu2x2k/afile |
| G06-flatten-missing-parent | FAIL | 0 | rc=0 want [1] | flattened /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.tq3rwwcf/basic.pdf -> /pr |  |
| G07-stdin-dash-not-claimed | PASS | 1 |  |  | jpdfium: IO error - docOpen: /Users/brios/IdeaProjects/wt-jp20-cli/- |
| G08-stdout-dash-not-claimed | PASS | 0 |  | extracted text from /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.j42q2wcd/basic. |  |
| G09-info-locale-de | FAIL | 0 | stdout lacks '595.0' | File: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.y5xyxcsv/basic.pdf\nSize: 72. |  |
| G10-flatten-locale-de | FAIL | 0 | stdout lacks '(0.' | flattened /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.2dqqk6jt/basic.pdf -> /pr |  |
