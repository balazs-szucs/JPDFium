# JP20 CLI torture (after) - 160/161 PASS

| case | verdict | rc | fails | stdout_head | stderr_head |
|---|---|---|---|---|---|
| A01-noargs | PASS | 2 |  |  | jpdfium - PDF processing CLI (GraalVM native)\n\nUsage: jpdfium <operation> <args...>\n\nOperations:\n\n  info |
| A02-help | PASS | 0 |  | jpdfium - PDF processing CLI (GraalVM native)\n\nUsage: jpdfium <operation> <args...>\n\nOperations:\n\n  info |  |
| A03-dashhelp | PASS | 0 |  | jpdfium - PDF processing CLI (GraalVM native)\n\nUsage: jpdfium <operation> <args...>\n\nOperations:\n\n  info |  |
| A04-h | PASS | 0 |  | jpdfium - PDF processing CLI (GraalVM native)\n\nUsage: jpdfium <operation> <args...>\n\nOperations:\n\n  info |  |
| A05-help-extra | PASS | 2 |  |  | jpdfium: help takes no arguments\nRun 'jpdfium help' for usage. |
| A06-unknown-op | PASS | 2 |  |  | jpdfium: unknown operation 'does-not-exist'\njpdfium - PDF processing CLI (GraalVM native)\n\nUsage: jpdfium < |
| A07-info-help-flag | PASS | 2 |  |  | jpdfium: info: unrecognized flag --help\nRun 'jpdfium help' for usage. |
| A08-version | PASS | 0 |  | JPDFium CLI\nVersion:       1.3.4-SNAPSHOT\nRuntime:       JVM (OpenJDK 64-Bit Server VM 25.0.4.1)\nPlatform:  |  |
| A09-version-long | PASS | 0 |  | JPDFium CLI\nVersion:       1.3.4-SNAPSHOT\nRuntime:       JVM (OpenJDK 64-Bit Server VM 25.0.4.1)\nPlatform:  |  |
| A10-version-short | PASS | 0 |  | JPDFium CLI\nVersion:       1.3.4-SNAPSHOT\nRuntime:       JVM (OpenJDK 64-Bit Server VM 25.0.4.1)\nPlatform:  |  |
| A11-version-extra | PASS | 2 |  |  | jpdfium: version: expected 0 positional argument(s), got 1\nRun 'jpdfium help' for usage. |
| A12-version-bogus-flag | PASS | 2 |  |  | jpdfium: version: unrecognized flag --bogus\nRun 'jpdfium help' for usage. |
| A13-version-verbose | PASS | 0 |  | JPDFium CLI\nVersion:       1.3.4-SNAPSHOT\nRuntime:       JVM (OpenJDK 64-Bit Server VM 25.0.4.1)\nPlatform:  |  |
| B01-extra-positional-flatten | PASS | 2 |  |  | jpdfium: flatten: expected 2 positional argument(s), got 3\nRun 'jpdfium help' for usage. |
| B02-extra-positional-info | PASS | 2 |  |  | jpdfium: info: expected 1 positional argument(s), got 2\nRun 'jpdfium help' for usage. |
| B03-extra-positional-text | PASS | 2 |  |  | jpdfium: text: expected 2 positional argument(s), got 3\nRun 'jpdfium help' for usage. |
| B04-unknown-flag | PASS | 2 |  |  | jpdfium: flatten: unrecognized flag --bogus\nRun 'jpdfium help' for usage. |
| B05-foreign-flag-dpi-on-flatten | PASS | 2 |  |  | jpdfium: flatten: unrecognized flag --dpi\nRun 'jpdfium help' for usage. |
| B06-foreign-flag-preset-on-info | PASS | 2 |  |  | jpdfium: info: unrecognized flag --preset\nRun 'jpdfium help' for usage. |
| B07-bool-force-eq-false | PASS | 2 |  |  | jpdfium: flatten: --force does not take a value\nRun 'jpdfium help' for usage. |
| B08-bool-quiet-eq-true | PASS | 2 |  |  | jpdfium: flatten: --quiet does not take a value\nRun 'jpdfium help' for usage. |
| B09-missing-flag-value | PASS | 2 |  |  | jpdfium: flatten: missing value for --dpi\nRun 'jpdfium help' for usage. |
| B10-value-looks-like-flag | PASS | 2 |  |  | jpdfium: redact-words: missing value for --words\nRun 'jpdfium help' for usage. |
| B11-missing-positionals | PASS | 2 |  |  | jpdfium: flatten: expected 2 positional argument(s), got 0\nRun 'jpdfium help' for usage. |
| B12-missing-one-positional | PASS | 2 |  |  | jpdfium: flatten: expected 2 positional argument(s), got 1\nRun 'jpdfium help' for usage. |
| B13-info-missing | PASS | 2 |  |  | jpdfium: info: expected 1 positional argument(s), got 0\nRun 'jpdfium help' for usage. |
| B14-merge-one-input | PASS | 2 |  |  | jpdfium: merge: expected at least 3 positional argument(s), got 2\nRun 'jpdfium help' for usage. |
| B15-merge-noargs | PASS | 2 |  |  | jpdfium: merge: expected at least 3 positional argument(s), got 0\nRun 'jpdfium help' for usage. |
| B16-text-one-positional | PASS | 2 |  |  | jpdfium: text: expected 2 positional argument(s), got 1\nRun 'jpdfium help' for usage. |
| B17-bench-bad-int | PASS | 2 |  |  | jpdfium: bench: invalid value for --dpi: 'abc'\nRun 'jpdfium help' for usage. |
| B18-render-dpi0 | PASS | 2 |  |  | jpdfium: --dpi must be >= 1\nRun 'jpdfium help' for usage. |
| B19-render-dpi-neg | PASS | 2 |  |  | jpdfium: --dpi must be >= 1\nRun 'jpdfium help' for usage. |
| B20-render-dpi-frac | PASS | 2 |  |  | jpdfium: render: invalid value for --dpi: '1.5'\nRun 'jpdfium help' for usage. |
| B21-split-per0 | PASS | 2 |  |  | jpdfium: --pages-per must be >= 1\nRun 'jpdfium help' for usage. |
| B22-split-per-neg | PASS | 2 |  |  | jpdfium: --pages-per must be >= 1\nRun 'jpdfium help' for usage. |
| B23-rotate45 | PASS | 2 |  |  | jpdfium: --degrees must be a multiple of 90 (got 45)\nRun 'jpdfium help' for usage. |
| B24-rotate0 | PASS | 0 |  | rotated /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.pl4g08dl/basic.pdf -> /priv |  |
| B25-rotate-neg90 | PASS | 0 |  | rotated /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.lp1yfm_n/basic.pdf -> /priv |  |
| B26-rotate360 | PASS | 0 |  | rotated /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.hj_1pzzg/basic.pdf -> /priv |  |
| B27-pages-range-0 | PASS | 2 |  |  | jpdfium: pages: page numbers must be >= 1 (got '0')\nRun 'jpdfium help' for usage. |
| B28-pages-range-inverted | PASS | 2 |  |  | jpdfium: pages: inverted range '2-1'\nRun 'jpdfium help' for usage. |
| B29-pages-range-1-0 | PASS | 2 |  |  | jpdfium: pages: page numbers must be >= 1 (got '1-0')\nRun 'jpdfium help' for usage. |
| B30-pages-range-neg | PASS | 2 |  |  | jpdfium: pages: page numbers must be >= 1 (got '-1')\nRun 'jpdfium help' for usage. |
| B31-pages-range-trailing-dash | PASS | 2 |  |  | jpdfium: pages: invalid page token '1-'\nRun 'jpdfium help' for usage. |
| B32-pages-range-alpha | PASS | 2 |  |  | jpdfium: pages: invalid page token 'a'\nRun 'jpdfium help' for usage. |
| B33-pages-range-commas-only | PASS | 2 |  |  | jpdfium: pages: no pages in range ','\nRun 'jpdfium help' for usage. |
| B34-pages-range-empty | PASS | 2 |  |  | jpdfium: pages: no pages in range ''\nRun 'jpdfium help' for usage. |
| B35-pages-range-double-dash | PASS | 2 |  |  | jpdfium: pages: invalid page token '1-2-3'\nRun 'jpdfium help' for usage. |
| B36-pages-range-spaces-valid | PASS | 0 |  | extracted 2 pages /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.k9ampijb/three.pd |  |
| B37-pages-range-oob | PASS | 2 |  |  | jpdfium: pages: --range references page 999 but the document has only 3 pages\nRun 'jpdfium help' for usage. |
| B38-pages-range-huge-dos | PASS | 2 |  |  | jpdfium: pages: --range references page 2147483647 but the document has only 3 pages\nRun 'jpdfium help' for u |
| B39-pages-range-order-31 | PASS | 0 |  | extracted 2 pages /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.oems5d0p/three.pd |  |
| B40-rect-short | PASS | 2 |  |  | jpdfium: rect must be x,y,w,h (got '1,2,3')\nRun 'jpdfium help' for usage. |
| B41-rect-alpha | PASS | 2 |  |  | jpdfium: invalid rect: 'a,b,c,d' (expected x,y,w,h)\nRun 'jpdfium help' for usage. |
| B42-rect-negative-wh | PASS | 2 |  |  | jpdfium: invalid rect: '0,0,-5,10' (width and height must be > 0)\nRun 'jpdfium help' for usage. |
| B43-rect-nan | PASS | 2 |  |  | jpdfium: invalid rect: 'NaN,0,10,10' (expected finite x,y,w,h)\nRun 'jpdfium help' for usage. |
| B44-color-bad | PASS | 2 |  |  | jpdfium: color must be RRGGBB or AARRGGBB (got 'xyz')\nRun 'jpdfium help' for usage. |
| B45-color-5hex | PASS | 2 |  |  | jpdfium: color must be RRGGBB or AARRGGBB (got '12345')\nRun 'jpdfium help' for usage. |
| B46-preset-typo | PASS | 2 |  |  | jpdfium: compress: invalid value for --preset: 'TYPO'\nRun 'jpdfium help' for usage. |
| B47-preset-lowercase | PASS | 0 |  | compressed /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.jr08pl0e/basic.pdf -> /p |  |
| B48-paper-a5 | PASS | 2 |  |  | jpdfium: invalid value for --paper: 'A5' (expected A4, A3, LETTER)\nRun 'jpdfium help' for usage. |
| B49-fit-bogus | PASS | 2 |  |  | jpdfium: scale: invalid value for --fit: 'bogus'\nRun 'jpdfium help' for usage. |
| B50-watermark-nan-opacity | PASS | 2 |  |  | jpdfium: watermark: invalid value for --opacity: 'NaN'\nRun 'jpdfium help' for usage. |
| B51-watermark-neg-size | PASS | 2 |  |  | jpdfium: --size must be > 0 (got -1.0)\nRun 'jpdfium help' for usage. |
| B52-autocrop-nan-margin | PASS | 2 |  |  | jpdfium: auto-crop: invalid value for --margin: 'NaN'\nRun 'jpdfium help' for usage. |
| B53-autocrop-neg-margin | PASS | 2 |  |  | jpdfium: --margin must be >= 0 (got -5.0)\nRun 'jpdfium help' for usage. |
| B54-bates-digits0 | PASS | 2 |  |  | jpdfium: --digits must be >= 1 (got 0)\nRun 'jpdfium help' for usage. |
| B55-bates-digits-neg | PASS | 2 |  |  | jpdfium: --digits must be >= 1 (got -1)\nRun 'jpdfium help' for usage. |
| B56-bates-start-neg | PASS | 2 |  |  | jpdfium: --start must be >= 0 (got -5)\nRun 'jpdfium help' for usage. |
| B57-bates-start0 | PASS | 0 |  | bates-numbered /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.1o2jx3xy/basic.pdf - |  |
| B58-deskew-nan | PASS | 2 |  |  | jpdfium: deskew: invalid value for --max-angle: 'NaN'\nRun 'jpdfium help' for usage. |
| B59-headerfooter-none | PASS | 2 |  |  | jpdfium: header-footer requires --header and/or --footer\nRun 'jpdfium help' for usage. |
| B60-nup-cols0 | PASS | 2 |  |  | jpdfium: --cols and --rows must be >= 1\nRun 'jpdfium help' for usage. |
| B61-nup-cols-neg | PASS | 2 |  |  | jpdfium: --cols and --rows must be >= 1\nRun 'jpdfium help' for usage. |
| B62-bench-iter0 | PASS | 2 |  |  | jpdfium: --iterations must be >= 1\nRun 'jpdfium help' for usage. |
| B63-redact-page-oob | PASS | 2 |  |  | jpdfium: redact-region: page 99 is out of range (document has 3 pages)\nRun 'jpdfium help' for usage. |
| B64-redact-page0 | PASS | 2 |  |  | jpdfium: redact-region: page 0 is out of range (document has 3 pages)\nRun 'jpdfium help' for usage. |
| B65-flatten-page-oob-1p | PASS | 2 |  |  | jpdfium: flatten: page 2 is out of range (document has 1 pages)\nRun 'jpdfium help' for usage. |
| B66-rotate-foreign-page | PASS | 2 |  |  | jpdfium: rotate: unrecognized flag --page\nRun 'jpdfium help' for usage. |
| B67-opacity-over1 | PASS | 2 |  |  | jpdfium: --opacity must be between 0 and 1 (got 10.0)\nRun 'jpdfium help' for usage. |
| B68-int-overflow | PASS | 2 |  |  | jpdfium: render: invalid value for --dpi: '9999999999'\nRun 'jpdfium help' for usage. |
| C01-info | PASS | 0 |  | File: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.6d35ntc1/basic.pdf\nSize: 72. |  |
| C02-text | PASS | 0 |  | extracted text from /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.y4uwyqv4/basic. |  |
| C03-render | PASS | 0 |  | rendered 1 pages -> /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.fi5jlh3j/r\n |  |
| C04-flatten | PASS | 0 |  | flattened /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.e4fwttxr/basic.pdf -> /pr |  |
| C05-compress | PASS | 0 |  | compressed /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.s270xe7g/basic.pdf -> /p |  |
| C06-autocrop | PASS | 0 |  | auto-cropped /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.lv_zp4pq/basic.pdf ->  |  |
| C07-watermark | PASS | 0 |  | watermarked /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.knq65bep/basic.pdf -> / |  |
| C08-headerfooter | PASS | 0 |  | added header/footer to /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.nwv2eo1z/bas |  |
| C09-bates | PASS | 0 |  | bates-numbered /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.5wswzgv7/basic.pdf - |  |
| C10-repair | PASS | 0 |  | repaired /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.c_slgrkm/basic.pdf -> /pri |  |
| C11-rotate | PASS | 0 |  | rotated /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.kvmdn87o/basic.pdf -> /priv |  |
| C12-mirror-h | PASS | 0 |  | mirrored /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.9sikgx18/basic.pdf -> /pri |  |
| C13-mirror-v | PASS | 0 |  | mirrored /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.z19x30op/basic.pdf -> /pri |  |
| C14-grayscale | PASS | 0 |  | grayscaled /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.ycja_jjb/basic.pdf -> /p |  |
| C15-background | PASS | 0 |  | added background to /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.wzfs1yzw/basic. |  |
| C16-deskew | PASS | 0 |  | deskewed /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.uhhqewts/basic.pdf -> /pri |  |
| C17-scale | PASS | 0 |  | scaled /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.189qtyr4/basic.pdf -> /priva |  |
| C18-reverse | PASS | 0 |  | reversed /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.4jsntuok/basic.pdf -> /pri |  |
| C19-nup | PASS | 0 |  | laid out 2x2 N-up /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.3lfw3s_y/basic.pd |  |
| C20-sanitize | PASS | 0 |  | sanitized /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.sryw5n9f/basic.pdf -> /pr |  |
| C21-toc | PASS | 0 |  | added TOC to /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.1yc46q_s/basic.pdf ->  |  |
| C22-bench | PASS | 0 |  | ================================================================================\nJPDFium Performance Benchmar |  |
| C23-redact-region | PASS | 0 |  | redacted /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.j1p4_gis/basic.pdf -> /pri |  |
| C24-redact-words | PASS | 0 |  | redacted words in /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.dpbl4y2b/basic.pd |  |
| C25-redact-pattern | PASS | 0 |  | redacted pattern in /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.3q530sgl/basic. |  |
| C26-merge | PASS | 0 |  | merged 2 files -> /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.z5qqmgr0/out.pdf\ |  |
| C27-split | PASS | 0 |  | split /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.4dv7unme/three.pdf into 2 par |  |
| C28-pages | PASS | 0 |  | extracted 2 pages /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.x1jbg263/three.pd |  |
| C29-flatten-quiet | PASS | 0 |  |  |  |
| C30-info-quiet-payload | PASS | 0 |  | File: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.5nxmbpbn/basic.pdf\nSize: 72. |  |
| D01-info-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D02-info-truncated | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D03-info-empty | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D04-info-missing | PASS | 1 |  |  | jpdfium: IO error - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.zvo6ec |
| D05-text-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D06-text-truncated | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D07-flatten-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D08-flatten-empty | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D09-render-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D10-render-missing | PASS | 1 |  |  | jpdfium: IO error - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.9liamw |
| D11-split-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D12-split-missing | PASS | 1 |  |  | jpdfium: IO error - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.i_utg4 |
| D13-compress-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D14-repair-garbage | PASS | 1 |  |  | jpdfium: repair failed: FAILED |
| D15-repair-empty | PASS | 1 |  |  | jpdfium: Input PDF bytes must be provided via .input() |
| D16-pages-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D17-nup-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D18-bench-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D19-bench-missing | PASS | 1 |  |  | jpdfium: IO error - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.yqr0q4 |
| D20-watermark-garbage | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D21-merge-corrupt-2nd | PASS | 1 |  |  | WARNING: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.4dnapf1b/garbage.pdf: can' |
| E01-flatten-existing-noforce | PASS | 2 |  |  | jpdfium: output already exists: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.xl4 |
| E02-flatten-existing-force | PASS | 0 |  | flattened /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.jk3vcyyi/basic-text.pdf - |  |
| E03-split-existing-part-noforce | PASS | 2 |  |  | jpdfium: output already exists: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.i6x |
| E04-split-existing-part-force | PASS | 0 |  | split /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.f74ia_l3/in.pdf into 3 parts  |  |
| E05-render-existing-png-noforce | PASS | 2 |  |  | jpdfium: output already exists: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.jux |
| E06-merge-out-eq-input1-force | PASS | 2 |  |  | jpdfium: input and output must be different files: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/op |
| E07-merge-out-eq-input1-noforce | PASS | 2 |  |  | jpdfium: input and output must be different files: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/op |
| E08-flatten-dotdot-samefile | PASS | 2 |  |  | jpdfium: input and output must be different files: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/op |
| E09-flatten-symlink-alias-samefile | PASS | 2 |  |  | jpdfium: input and output must be different files: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/op |
| E10-flatten-samefile-plain-force | PASS | 2 |  |  | jpdfium: input and output must be different files: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/op |
| E11-merge-corrupt-force-preserves-out | PASS | 1 |  |  | WARNING: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.08fxa48o/garbage.pdf: can' |
| F01-info-encrypted-nopw | PASS | 1 |  |  | jpdfium: Password required/incorrect - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/openc |
| F02-info-encrypted-correctpw | PASS | 0 |  | File: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.a5jhx0jj/enc.pdf\nSize: 76.75 |  |
| F03-text-encrypted-correctpw | PASS | 0 |  | extracted text from /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.d1v1mmxa/enc.pd |  |
| F04-text-encrypted-wrongpw | PASS | 1 |  |  | jpdfium: Password required/incorrect - docOpenProtected: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000g |
| F05-flatten-encrypted-correctpw | FAIL | 1 | rc=1 want [0]; out out.pdf exists=False want True |  | jpdfium: Native error -99 - pageFlatten |
| F06-info-encrypted-eqpw | PASS | 0 |  | File: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.5vb0wzjc/enc.pdf\nSize: 76.75 |  |
| F07-merge-encrypted-nopw | PASS | 1 |  |  | jpdfium qpdf merge files: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.u446wg7z/ |
| F08-render-encrypted-correctpw | PASS | 0 |  | rendered 1 pages -> /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.eg6s7xnp/r\n |  |
| G01-valid-content-txt-ext | PASS | 0 |  | File: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.lyconvnd/valid.pdf.txt\nSize: |  |
| G02-text-content-pdf-ext | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| G03-flatten-out-txt-ext | PASS | 0 |  | flattened /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.ww_8uzsy/basic.pdf -> /pr |  |
| G04-text-out-pdf-ext | PASS | 0 |  | extracted text from /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.1xi23td4/basic. |  |
| G05-render-outdir-is-file | PASS | 1 |  |  | jpdfium: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.qocbuaxx/afile |
| G06-flatten-missing-parent | PASS | 0 |  | flattened /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.vcfcivn1/basic.pdf -> /pr |  |
| G07-stdin-dash-not-claimed | PASS | 1 |  |  | jpdfium: Invalid/corrupt PDF - docOpen: /Users/brios/IdeaProjects/wt-jp20-cli/- |
| G08-stdout-dash-not-claimed | PASS | 2 |  |  | jpdfium: output already exists: - (pass --force to overwrite)\nRun 'jpdfium help' for usage. |
| G09-info-locale-de | PASS | 0 |  | File: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.ihrricbn/basic.pdf\nSize: 72. |  |
| G10-flatten-locale-de | PASS | 0 |  | flattened /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.f6958zjm/basic.pdf -> /pr |  |
