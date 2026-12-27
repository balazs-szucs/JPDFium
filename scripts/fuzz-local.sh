#!/usr/bin/env bash
# Local fuzz helper: build | run <target> <secs> | replay <target> <files> | minimize main <file>
set -euo pipefail
CALLER_DIR="$PWD"
cd "$(dirname "$0")/.."

TARGET_BIN=""
TARGETS="parse|font|lifecycle|main|codec|stream|filter|document_ops|redact"

sha256_file() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  else
    shasum -a 256 "$1" | awk '{print $1}'
  fi
}

resolve_target() {
  case "$1" in
    parse)        echo jpdfium_parse_fuzz ;;
    font)         echo jpdfium_font_fuzz ;;
    lifecycle)    echo jpdfium_lifecycle_fuzz ;;
    main)         echo jpdfium_fuzz ;;
    codec)        echo jpdfium_codec_fuzz ;;
    stream)       echo jpdfium_stream_fuzz ;;
    filter)       echo jpdfium_filter_fuzz ;;
    document_ops) echo jpdfium_document_ops_fuzz ;;
    redact)       echo jpdfium_redact_fuzz ;;
    *)            return 1 ;;
  esac
}

usage() {
  echo "usage: $0 build | run <$TARGETS> [secs] | replay <$TARGETS> <files...> | minimize main <file>" >&2
  exit 2
}

if [ -n "${2:-}" ]; then
  TARGET_BIN="$(resolve_target "${2}")" || TARGET_BIN=""
fi

build() {
  local cxx=""
  if [[ "$(uname)" == "Darwin" ]]; then
    cxx="$(brew --prefix llvm)/bin/clang++"
    local icu_pc_dir=""
    if [[ -d /opt/homebrew/opt/icu4c/lib/pkgconfig ]]; then
      icu_pc_dir="/opt/homebrew/opt/icu4c/lib/pkgconfig"
    else
      local d
      for d in /opt/homebrew/opt/icu4c@*/lib/pkgconfig; do
        if [[ -d "$d" ]]; then
          icu_pc_dir="$d"
          break
        fi
      done
    fi
    if [[ -n "$icu_pc_dir" ]]; then
      export PKG_CONFIG_PATH="${icu_pc_dir}${PKG_CONFIG_PATH:+:${PKG_CONFIG_PATH}}"
    fi
  else
    cxx="clang++"
  fi
  local pdfium_dir="${PDFIUM_DIR:-$PWD/native/pdfium}"
  if [[ ! -d "$pdfium_dir/lib" ]]; then
    echo "PDFium prebuilt not found at $pdfium_dir - fetch it first:" >&2
    echo "  bash native/fetch-prebuilt-pdfium.sh darwin-arm64   # macOS" >&2
    echo "  bash native/fetch-prebuilt-pdfium.sh linux-x64     # Linux" >&2
    echo "or point PDFIUM_DIR at an existing pdfium tree." >&2
    exit 1
  fi
  cmake -S native -B native/build-fuzz -G Ninja \
    -DCMAKE_CXX_COMPILER="$cxx" \
    -DJPDFIUM_USE_PDFIUM=ON -DPDFIUM_DIR="$pdfium_dir" \
    -DJPDFIUM_BUILD_FUZZERS=ON -DJPDFIUM_BUILD_TESTS=OFF \
    -DJPDFIUM_SANITIZE=address,undefined \
    -DCMAKE_BUILD_TYPE=RelWithDebInfo
  cmake --build native/build-fuzz --parallel \
    --target jpdfium_fuzz jpdfium_parse_fuzz jpdfium_lifecycle_fuzz jpdfium_codec_fuzz \
    jpdfium_font_fuzz jpdfium_stream_fuzz jpdfium_filter_fuzz \
    jpdfium_document_ops_fuzz jpdfium_redact_fuzz
}

seed_corpus() {
  local dir="${1:-$PWD/native/build-fuzz/corpus}"
  mkdir -p "$dir" "$PWD/native/build-fuzz/artifacts"
  cp -n native/bridge/fuzz/regressions/*.pdf "$dir"/ 2>/dev/null || true
  find jpdfium/src/test/resources/pdfs -name '*.pdf' -size -512k -print0 |
    while IFS= read -r -d '' f; do
      cp -n "$f" "$dir/$(sha256_file "$f" | cut -c1-16)-$(basename "$f")" 2>/dev/null || true
    done
  # Lifecycle needs JPLF-framed seeds (magic + u32LE len + pdf + opcodes).
  # Generate into a sibling temp dir and publish only on success, so a
  # failed run (e.g. python3 not installed yet) cannot leave an empty
  # corpus dir that later runs mistake for completed seeding.
  if [[ ! -d "$dir-lifecycle" ]] || [[ -z "$(ls -A "$dir-lifecycle" 2>/dev/null)" ]]; then
    local lifecycle_tmp="$dir-lifecycle.tmp.$$"
    rm -rf "$lifecycle_tmp"
    mkdir -p "$lifecycle_tmp"
    python3 - "$lifecycle_tmp" <<'PY'
import glob, os, struct, sys
out = sys.argv[1]
pdfs = [p for p in sorted(glob.glob("jpdfium/src/test/resources/pdfs/**/*.pdf", recursive=True))
        if os.path.getsize(p) < 512 * 1024]
step = max(1, len(pdfs) // 40)
# (opcode, slot) pairs: open slot 0, render it, undersized render,
# progressive start/continue, text, redact mark+commit, save variants,
# page-to-image (invalidates), text on the stale slot, close; then open
# slot 1, strip metadata (invalidates), close. Each sequence opens a page
# before it renders, mutates, or extracts text from it.
tail = bytes([0, 0, 2, 0, 3, 0, 4, 0, 5, 0, 8, 0, 9, 0, 10, 0, 7, 0, 8, 0, 1, 0, 0, 1, 6, 0, 1, 1])
for i in range(0, len(pdfs), step):
    data = open(pdfs[i], "rb").read()
    open(f"{out}/{i//step:04d}.jplf", "wb").write(b"JPLF" + struct.pack("<I", len(data)) + data + tail)
PY
    rm -rf "$dir-lifecycle"
    mv "$lifecycle_tmp" "$dir-lifecycle"
  fi
}

export UBSAN_OPTIONS="halt_on_error=1:print_stacktrace=1"
export ASAN_OPTIONS="abort_on_error=1${ASAN_OPTIONS:+:$ASAN_OPTIONS}"

case "${1:-}" in
  build)
    build ;;
  run)
    [[ -n "$TARGET_BIN" ]] || usage
    seed_corpus
    secs="${3:-300}"
    rss=2048
    if [[ "$TARGET_BIN" == jpdfium_lifecycle_fuzz ]]; then
      corpus="$PWD/native/build-fuzz/corpus-lifecycle"
      rss=4096  # PDFium caches retained until library destroy grow worker RSS
    else
      corpus="$PWD/native/build-fuzz/corpus"
    fi
    exec "native/build-fuzz/$TARGET_BIN" \
      -dict=native/bridge/fuzz/pdf.dict -max_len=4194304 -timeout=25 -rss_limit_mb="$rss" \
      -max_total_time="$secs" -print_final_stats=1 \
      -artifact_prefix="$PWD/native/build-fuzz/artifacts/" \
      -jobs=4 -workers=4 "$corpus" ;;
  replay)
    shift
    [[ $# -ge 2 ]] || usage
    t="${1:-}"; shift
    TARGET_BIN="$(resolve_target "$t")" || usage
    for f in "$@"; do
      case "$f" in
        /*) ;;
        *) f="$CALLER_DIR/$f" ;;
      esac
      echo "== $f"
      "native/build-fuzz/$TARGET_BIN" -runs=1 -timeout=60 "$f"
    done ;;
  minimize)
    [[ "${2:-}" == "main" ]] || usage
    f="${3:-}"
    [[ -n "$f" ]] || usage
    case "$f" in
      /*) ;;
      *) f="$CALLER_DIR/$f" ;;
    esac
    exec native/build-fuzz/jpdfium_fuzz -minimize_crash=1 -runs=100000 "$f" ;;
  *)
    usage ;;
esac
