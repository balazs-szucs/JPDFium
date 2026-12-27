#!/usr/bin/env python3
"""Advisory ABI parity checker for the JPDFium C/Rust/Java bridge.

Compares the public headers, the Rust C-ABI exports, the Windows .def file,
the C++ stub bridge, and the generated/checked-in Java FFM bindings, and
reports concrete parity gaps.  It is report-only by default so it can run as
an advisory job before the underlying parity PRs land; pass --strict to turn
any discrepancy into a non-zero exit status.

Python 3.9+, standard library only.
"""

import argparse
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

HEADER_FILES = (
    "native/bridge/include/jpdfium.h",
    "native/bridge/include/jpdfium_rust.h",
)
RUST_IMPL = "native/rust/jpdfium-impl/src/lib.rs"
DEF_FILE = "native/bridge/jpdfium.def"
STUB_FILE = "native/bridge/src/jpdfium_stub.cpp"
JAVA_PANAMA_DIR = "jpdfium/src/main/java/stirling/software/jpdfium/panama"
BRIDGE_SRC_PATTERNS = (
    "native/bridge/src/*.cpp",
    "native/bridge/src/*.cc",
    "native/bridge/src/*.cxx",
    "native/bridge/src/*.c",
)


def read_text(rel: str) -> str:
    path = ROOT / rel
    if not path.is_file():
        raise FileNotFoundError(str(path))
    return path.read_text(encoding="utf-8", errors="replace")


def strip_c_comments(text: str, strings: bool = False) -> str:
    """Remove C/C++ comments (and optionally string/char literals), preserving lines."""
    out = []
    i = 0
    n = len(text)
    while i < n:
        ch = text[i]
        if ch == "/" and i + 1 < n and text[i + 1] == "/":
            while i < n and text[i] != "\n":
                out.append(" ")
                i += 1
            continue
        if ch == "/" and i + 1 < n and text[i + 1] == "*":
            out.append("  ")
            i += 2
            while i + 1 < n and not (text[i] == "*" and text[i + 1] == "/"):
                out.append("\n" if text[i] == "\n" else " ")
                i += 1
            if i + 1 < n:
                out.append("  ")
                i += 2
            continue
        if ch in ('"', "'"):
            quote = ch
            out.append(ch if not strings else " ")
            i += 1
            while i < n:
                c = text[i]
                if c == "\\":
                    if strings:
                        out.append(" ")
                    else:
                        out.append(c)
                    i += 1
                    if i < n:
                        out.append("\n" if text[i] == "\n" else (" " if strings else text[i]))
                        i += 1
                    continue
                if c == quote:
                    out.append(c if not strings else " ")
                    i += 1
                    break
                if c == "\n":
                    out.append("\n")
                else:
                    out.append(c if not strings else " ")
                i += 1
            continue
        out.append(ch)
        i += 1
    return "".join(out)


def split_top_level(text: str, sep: str = ",") -> list:
    """Split on sep while respecting (), [] and <> nesting."""
    parts = []
    current = []
    depth = 0
    for ch in text:
        if ch in "([<":
            depth += 1
        elif ch in ")]>":
            if depth > 0:
                depth -= 1
        if ch == sep and depth == 0:
            part = "".join(current).strip()
            if part:
                parts.append(part)
            current = []
        else:
            current.append(ch)
    tail = "".join(current).strip()
    if tail:
        parts.append(tail)
    return parts


def normalize_c_type(type_text: str) -> str:
    type_text = " ".join(type_text.split())
    type_text = re.sub(r"\s*\*\s*", "*", type_text)
    return type_text.strip()


def c_param_type(param: str) -> str:
    param = param.strip()
    if not param or param == "void":
        return "void"
    # Drop a trailing parameter name when present, keeping the type.
    if not param.endswith("*"):
        match = re.search(r"([A-Za-z_][A-Za-z0-9_]*)\s*$", param)
        if match and match.start() > 0:
            param = param[: match.start()].rstrip()
    return normalize_c_type(param)


def c_function_params(raw_params: str) -> list:
    raw_params = raw_params.strip()
    if not raw_params or raw_params == "void":
        return []
    return [c_param_type(p) for p in split_top_level(raw_params)]


def parse_headers() -> dict:
    funcs = {}
    for rel in HEADER_FILES:
        code = strip_c_comments(read_text(rel))
        # Drop preprocessor lines so #define JPDFIUM_EXPORT ... is not parsed.
        code = "\n".join(
            line for line in code.splitlines() if not line.lstrip().startswith("#")
        )
        for match in re.finditer(r"\bJPDFIUM_EXPORT\b([^;{}]+);", code, re.S):
            decl = " ".join(match.group(1).split())
            fn = re.match(
                r"^(.*?)\b(jpdfium_[A-Za-z0-9_]+)\s*\((.*)\)"
                r"\s*(?:JPDFIUM_NOEXCEPT|noexcept)?\s*$",
                decl,
            )
            if not fn:
                continue
            name = fn.group(2)
            funcs[name] = {
                "return_type": normalize_c_type(fn.group(1)),
                "params": c_function_params(fn.group(3)),
                "source": rel,
            }
    return funcs


def strip_rust_comments(text: str) -> str:
    # Rust line/block comments; strings in the function signatures are rare,
    # but keep them intact by only removing comments.
    return strip_c_comments(text)


def camel_to_snake(name: str) -> str:
    return re.sub(r"(?<!^)(?=[A-Z])", "_", name).lower()


def map_rust_type(rust_type: str) -> str:
    rust_type = " ".join(rust_type.split())
    if rust_type in ("", "()"):
        return "void"
    if rust_type.startswith("*const "):
        return "const " + map_rust_type(rust_type[len("*const ") :]) + "*"
    if rust_type.startswith("*mut "):
        return map_rust_type(rust_type[len("*mut ") :]) + "*"
    primitives = {
        "i8": "int8_t",
        "i16": "int16_t",
        "i32": "int32_t",
        "i64": "int64_t",
        "u8": "uint8_t",
        "u16": "uint16_t",
        "u32": "uint32_t",
        "u64": "uint64_t",
        "isize": "intptr_t",
        "usize": "size_t",
        "f32": "float",
        "f64": "double",
        "c_char": "char",
        "c_void": "void",
        "c_int": "int",
        "c_uint": "unsigned int",
    }
    if rust_type in primitives:
        return primitives[rust_type]
    if re.match(r"^[A-Z][A-Za-z0-9_]*$", rust_type):
        return camel_to_snake(rust_type)
    return rust_type


def find_matching_paren(code: str, open_idx: int) -> int:
    depth = 0
    for i in range(open_idx, len(code)):
        if code[i] == "(":
            depth += 1
        elif code[i] == ")":
            depth -= 1
            if depth == 0:
                return i
    return -1


def parse_rust_exports() -> dict:
    code = strip_rust_comments(read_text(RUST_IMPL))
    funcs = {}
    attr_re = re.compile(
        r"#\[no_mangle\]\s*(?:#\[[^\]]*\]\s*)*"
        r"pub\s+(?:unsafe\s+)?extern\s+\"C\"\s+fn\s+"
        r"([A-Za-z_][A-Za-z0-9_]*)\s*\("
    )
    for match in attr_re.finditer(code):
        name = match.group(1)
        open_idx = match.end() - 1
        close_idx = find_matching_paren(code, open_idx)
        if close_idx < 0:
            continue
        raw_params = code[open_idx + 1 : close_idx]
        params = []
        for param in split_top_level(raw_params):
            if ":" not in param:
                continue
            pname, ptype = param.split(":", 1)
            pname = pname.strip()
            rust_type = " ".join(ptype.split())
            params.append(
                {
                    "name": pname,
                    "rust_type": rust_type,
                    "mapped_type": map_rust_type(rust_type),
                }
            )
        after = code[close_idx + 1 :]
        ret_match = re.match(r"\s*->\s*([^{]+?)\s*\{", after, re.S)
        return_rust = " "
        if ret_match:
            return_rust = " ".join(ret_match.group(1).split())
        funcs[name] = {
            "return_rust": return_rust if ret_match else "void",
            "return_mapped": map_rust_type(return_rust) if ret_match else "void",
            "params": params,
        }
    return funcs


def parse_def_exports() -> list:
    exports = []
    in_exports = False
    for line in read_text(DEF_FILE).splitlines():
        line = line.split(";", 1)[0].strip()
        if not line:
            continue
        if line.upper() == "EXPORTS":
            in_exports = True
            continue
        if in_exports:
            exports.append(line.split()[0])
    return exports


def find_c_function_definitions(code: str, prefix: str) -> dict:
    """Find C/C++ function definitions by name (name -> first offset)."""
    code = strip_c_comments(code, strings=True)
    results = {}
    pattern = re.compile(r"\b(" + re.escape(prefix) + r"[A-Za-z0-9_]*)\s*\(")
    for match in pattern.finditer(code):
        name = match.group(1)
        open_idx = match.end() - 1
        close_idx = find_matching_paren(code, open_idx)
        if close_idx < 0:
            continue
        j = close_idx + 1
        while True:
            while j < len(code) and code[j].isspace():
                j += 1
            qualifier = re.match(
                r"(?:JPDFIUM_NOEXCEPT|noexcept|const|override|final)\b", code[j:]
            )
            if qualifier:
                j += qualifier.end()
                continue
            break
        if j >= len(code) or code[j] != "{":
            continue
        before = code[max(0, match.start() - 4) : match.start()].rstrip()
        if before.endswith((".", "->")):
            continue
        results.setdefault(name, match.start())
    return results


def collect_bridge_src_exports() -> dict:
    exports = {}
    for pattern in BRIDGE_SRC_PATTERNS:
        for path in sorted(ROOT.glob(pattern)):
            code = strip_c_comments(path.read_text(encoding="utf-8", errors="replace"))
            for match in re.finditer(
                r"\bJPDFIUM_EXPORT\b[^;{}]*?\b(jpdfium_[A-Za-z0-9_]+)\s*\(", code
            ):
                exports.setdefault(match.group(1), set()).add(
                    str(path.relative_to(ROOT))
                )
    return exports


def strip_java_comments(text: str) -> str:
    """Replace Java comments with spaces, keeping strings and line numbers intact."""
    out = []
    i = 0
    n = len(text)
    while i < n:
        ch = text[i]
        if ch == "/" and i + 1 < n and text[i + 1] == "/":
            while i < n and text[i] != "\n":
                out.append(" ")
                i += 1
            continue
        if ch == "/" and i + 1 < n and text[i + 1] == "*":
            out.append("  ")
            i += 2
            while i + 1 < n and not (text[i] == "*" and text[i + 1] == "/"):
                out.append("\n" if text[i] == "\n" else " ")
                i += 1
            if i + 1 < n:
                out.append("  ")
                i += 2
            continue
        if ch == '"':
            if text.startswith('"""', i):
                start_line = text.count("\n", 0, i) + 1
                start = i
                i += 3
                while i < n and not text.startswith('"""', i):
                    i += 1
                i = min(n, i + 3)
                out.append(text[start:i])
                continue
            start = i
            i += 1
            while i < n:
                c = text[i]
                if c == "\\":
                    i += 2
                    continue
                if c == '"':
                    i += 1
                    break
                i += 1
            out.append(text[start:i])
            continue
        out.append(ch)
        i += 1
    return "".join(out)


def java_string_literals(text: str) -> list:
    """Return (literal, line_no) for Java string literals in comment-free text."""
    results = []
    i = 0
    n = len(text)
    while i < n:
        if text[i] == '"':
            start_line = text.count("\n", 0, i) + 1
            if text.startswith('"""', i):
                i += 3
                while i < n and not text.startswith('"""', i):
                    i += 1
                i = min(n, i + 3)
                continue
            i += 1
            buf = []
            while i < n:
                c = text[i]
                if c == "\\":
                    if i + 1 < n:
                        buf.append(text[i + 1])
                        i += 2
                    else:
                        i += 1
                    continue
                if c == '"':
                    i += 1
                    break
                buf.append(c)
                i += 1
            results.append(("".join(buf), start_line))
            continue
        i += 1
    return results


def parse_java_bindings() -> tuple:
    """Return (all jpdfium_ string literals, findOrThrow qpdf bindings)."""
    literals = []
    optional_find_or_throw = []
    java_dir = ROOT / JAVA_PANAMA_DIR
    if not java_dir.is_dir():
        raise FileNotFoundError(str(java_dir))
    for path in sorted(java_dir.rglob("*.java")):
        rel = str(path.relative_to(ROOT))
        clean = strip_java_comments(path.read_text(encoding="utf-8", errors="replace"))
        for literal, line in java_string_literals(clean):
            if re.fullmatch(r"jpdfium_[A-Za-z0-9_]+", literal):
                literals.append({"symbol": literal, "file": rel, "line": line})
        for match in re.finditer(
            r'findOrThrow\s*\(\s*"(jpdfium_qpdf_[A-Za-z0-9_]+)"', clean
        ):
            line = clean.count("\n", 0, match.start()) + 1
            optional_find_or_throw.append(
                {"symbol": match.group(1), "file": rel, "line": line}
            )
    return literals, optional_find_or_throw


def main() -> int:
    parser = argparse.ArgumentParser(
        description=(
            "Report JPDFium C/Rust/Java ABI parity gaps. Advisory by default; "
            "use --strict to exit 1 when discrepancies exist."
        )
    )
    parser.add_argument(
        "--json", action="store_true", help="Emit the report as JSON."
    )
    parser.add_argument(
        "--strict",
        action="store_true",
        help="Exit 1 when any discrepancy is reported.",
    )
    args = parser.parse_args()

    try:
        header_funcs = parse_headers()
        rust_funcs = parse_rust_exports()
        def_exports = parse_def_exports()
        stub_funcs = find_c_function_definitions(read_text(STUB_FILE), "jpdfium_")
        bridge_src_exports = collect_bridge_src_exports()
        java_literals, optional_find_or_throw = parse_java_bindings()
    except FileNotFoundError as exc:
        print(f"ERROR: required input not found: {exc}", file=sys.stderr)
        return 2

    header_names = set(header_funcs)
    rust_names = set(rust_funcs)
    def_set = set(def_exports)
    stub_names = set(stub_funcs)

    def_missing = sorted(rust_names - def_set)
    def_stale = sorted(def_set - rust_names)

    stub_missing = sorted(header_names - stub_names)
    stub_stale = sorted(stub_names - header_names)

    headerless = [
        {
            "symbol": symbol,
            "defined_in": sorted(bridge_src_exports[symbol]),
        }
        for symbol in sorted(bridge_src_exports)
        if symbol not in header_names
    ]

    rust_mismatches = []
    for name in sorted(rust_funcs):
        if name not in header_funcs:
            continue
        hf = header_funcs[name]
        rf = rust_funcs[name]
        hparams = hf["params"]
        rparams = rf["params"]
        if len(hparams) != len(rparams):
            rust_mismatches.append(
                {
                    "symbol": name,
                    "kind": "parameter_count",
                    "header_count": len(hparams),
                    "rust_count": len(rparams),
                }
            )
            continue
        for index, (header_type, rust_param) in enumerate(
            zip(hparams, rparams), 1
        ):
            if header_type != rust_param["mapped_type"]:
                rust_mismatches.append(
                    {
                        "symbol": name,
                        "kind": "parameter",
                        "position": index,
                        "parameter": rust_param["name"],
                        "header_type": header_type,
                        "rust_type": rust_param["rust_type"],
                    }
                )
        if hf["return_type"] != rf["return_mapped"]:
            rust_mismatches.append(
                {
                    "symbol": name,
                    "kind": "return",
                    "header_type": hf["return_type"],
                    "rust_type": rf["return_rust"],
                }
            )

    known_symbols = (
        header_names
        | rust_names
        | def_set
        | stub_names
        | set(bridge_src_exports)
    )
    dead_java_bindings = [
        item for item in java_literals if item["symbol"] not in known_symbols
    ]

    checks = {
        "def_exports": {"missing": def_missing, "stale": def_stale},
        "stub_defs": {"missing": stub_missing, "stale": stub_stale},
        "headerless_exports": headerless,
        "rust_abi_mismatches": rust_mismatches,
        "java_optional_qpdf_find_or_throw": optional_find_or_throw,
        "java_dead_literal_bindings": dead_java_bindings,
    }

    discrepancy_count = sum(
        (
            len(def_missing),
            len(def_stale),
            len(stub_missing),
            len(stub_stale),
            len(headerless),
            len(rust_mismatches),
            len(optional_find_or_throw),
            len(dead_java_bindings),
        )
    )
    report = {
        "ok": discrepancy_count == 0,
        "discrepancy_count": discrepancy_count,
        "checks": checks,
    }

    if args.json:
        print(json.dumps(report, indent=2, sort_keys=False))
    else:
        print("JPDFium ABI parity report (advisory)")
        print(
            f"  .def exports: missing={len(def_missing)} stale={len(def_stale)}"
        )
        if def_missing:
            print("    missing: " + ", ".join(def_missing))
        if def_stale:
            print("    stale: " + ", ".join(def_stale))
        print(
            f"  stub defs: missing={len(stub_missing)} stale={len(stub_stale)}"
        )
        if stub_missing:
            print("    missing: " + ", ".join(stub_missing))
        if stub_stale:
            print("    stale: " + ", ".join(stub_stale))
        print(f"  headerless exports: {len(headerless)}")
        for item in headerless:
            print(
                f"    {item['symbol']} (defined in {', '.join(item['defined_in'])})"
            )
        print(f"  rust ABI mismatches: {len(rust_mismatches)}")
        for item in rust_mismatches:
            if item["kind"] == "parameter":
                print(
                    "    {symbol} param {position} ({parameter}): "
                    "header {header_type} vs rust {rust_type}".format(**item)
                )
            elif item["kind"] == "return":
                print(
                    "    {symbol} return: header {header_type} vs rust {rust_type}".format(
                        **item
                    )
                )
            else:
                print(
                    "    {symbol}: header has {header_count} params, "
                    "rust has {rust_count}".format(**item)
                )
        print(
            "  Java findOrThrow on optional qpdf symbols: "
            f"{len(optional_find_or_throw)}"
        )
        for item in optional_find_or_throw:
            print(f"    {item['symbol']} at {item['file']}:{item['line']}")
        print(
            "  Java dead literal bindings: "
            f"{len(dead_java_bindings)}"
        )
        for item in dead_java_bindings:
            print(f"    {item['symbol']} at {item['file']}:{item['line']}")
        print(f"Discrepancies: {discrepancy_count}")

    if args.strict and discrepancy_count:
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
