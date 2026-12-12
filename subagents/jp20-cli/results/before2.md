# JP20 CLI torture (before2) - 2/7 PASS

| case | verdict | rc | fails | stdout_head | stderr_head |
|---|---|---|---|---|---|
| B67-opacity-over1 | FAIL | 0 | rc=0 want [2]; absent out.pdf present | watermarked /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.cwcemiuq/basic.pdf -> / |  |
| C26-merge | PASS | 0 |  | merged 2 files -> /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.xpj_l7mn/out.pdf\ |  |
| D09-render-garbage | FAIL | 1 | absent r present |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D10-render-missing | FAIL | 1 | absent r present |  | jpdfium: IO error - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.e9bcjp |
| D11-split-garbage | FAIL | 1 | absent s present |  | jpdfium: Invalid/corrupt PDF - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20 |
| D12-split-missing | FAIL | 1 | absent s present |  | jpdfium: IO error - docOpen: /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case.fw64xf |
| G06-flatten-missing-parent | PASS | 0 |  | flattened /private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20case._cjuto4z/basic.pdf -> /pr |  |
