#!/usr/bin/env python3
"""qpdf/pikepdf truth table for the fixtures. Usage: truth.py <fixtures-dir>

For each fixture and each candidate password (none/empty/user/owner/wrong):
  - qpdf --json --json-key=encrypt  -> encrypted, user/owner_password_matched,
    encryption V/R bits, exit code/stderr
  - pikepdf open attempt -> ok or PasswordError/other
Writes truth.json next to the fixtures (deleted before commit; only the
REPORT.md table is kept).
"""
import json
import subprocess
import sys
from pathlib import Path

import pikepdf

CANDIDATES = {
    "none": None,
    "empty": "",
    "user": "synth-user-pw",
    "owner": "synth-owner-pw",
    "wrong": "wrong-synth-pw",
}


def qpdf_truth(path: Path, pw):
    cmd = ["qpdf", "--json"]
    if pw:
        cmd.append(f"--password={pw}")
    cmd.append(str(path))
    r = subprocess.run(cmd, capture_output=True, text=True)
    info = {"rc": r.returncode}
    try:
        data = json.loads(r.stdout)
        enc = data.get("encrypt") or {}
        info["encrypted"] = enc.get("encrypted")
        info["user_password_matched"] = enc.get("userpasswordmatched")
        info["owner_password_matched"] = enc.get("ownerpasswordmatched")
        params = enc.get("parameters") or {}
        info["P"] = params.get("P")
        info["R"] = params.get("R")
        info["V"] = params.get("V")
        info["bits"] = params.get("bits")
        info["method"] = params.get("method")
        info["capabilities"] = enc.get("capabilities")
    except Exception:
        info["stderr"] = (r.stderr or "")[:300]
    if r.stderr and info.get("encrypted") is None:
        info["stderr"] = r.stderr[:300]
    return info


def pikepdf_truth(path: Path, pw):
    try:
        kw = {} if pw is None else {"password": pw}
        q = pikepdf.open(str(path), **kw)
        e = q.trailer.get("/Encrypt")
        return {
            "open": True,
            "pages": len(q.pages),
            "P": e.get("/P") if e else None,
            "R": e.get("/R") if e else None,
        }
    except pikepdf.PasswordError:
        return {"open": False, "error": "PasswordError"}
    except Exception as ex:  # noqa: BLE001 - record class name for truth table
        return {"open": False, "error": f"{type(ex).__name__}: {ex}"[:200]}


def main() -> None:
    fx = Path(sys.argv[1] if len(sys.argv) > 1 else "fixtures")
    out = {}
    for path in sorted(fx.glob("*.pdf")):
        out[path.name] = {
            label: {"qpdf": qpdf_truth(path, pw), "pikepdf": pikepdf_truth(path, pw)}
            for label, pw in CANDIDATES.items()
        }
        print(path.name, "done")
    (fx.parent / "truth.json").write_text(json.dumps(out, indent=1, default=str))
    print("wrote", fx.parent / "truth.json")


if __name__ == "__main__":
    main()
