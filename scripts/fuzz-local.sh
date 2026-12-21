#!/usr/bin/env bash
# Local fuzz helper:
#   build
#   run <target> [secs]
#   replay <target> <files...>
#   minimize <target> <crashfile>
#   merge <target>
#   cov <target>
#
# Environment knobs:
#   FUZZ_JOBS=N        Parallel libFuzzer jobs/workers (default: 4)
#   FUZZ_INCLUDE_LARGE Set to 1 to include PDF fixtures >= 512 KiB in seeds
#   PDFIUM_DIR         Override prebuilt PDFium location
set -euo pipefail
CALLER_DIR="$PWD"
cd "$(dirname "$0")/.."

resolve_target() {
  case "${1:-}" in
    parse)        TARGET_BIN=jpdfium_parse_fuzz;              CORPUS_NAME=parse-corpus;              DICT="native/bridge/fuzz/pdf.dict" ;;
    font)         TARGET_BIN=jpdfium_font_fuzz;               CORPUS_NAME=font-corpus;               DICT="" ;;
    lifecycle)    TARGET_BIN=jpdfium_lifecycle_fuzz;          CORPUS_NAME=lifecycle-corpus;          DICT="native/bridge/fuzz/pdf.dict" ;;
    main)         TARGET_BIN=jpdfium_fuzz;                    CORPUS_NAME=corpus;                    DICT="native/bridge/fuzz/pdf.dict" ;;
    codec)        TARGET_BIN=jpdfium_codec_fuzz;              CORPUS_NAME=codec-corpus;              DICT="" ;;
    stream)       TARGET_BIN=jpdfium_stream_fuzz;             CORPUS_NAME=stream-corpus;             DICT="" ;;
    filter)       TARGET_BIN=jpdfium_filter_fuzz;             CORPUS_NAME=filter-corpus;             DICT="" ;;
    document_ops) TARGET_BIN=jpdfium_document_ops_fuzz;       CORPUS_NAME=document-ops-corpus;       DICT="native/bridge/fuzz/pdf.dict" ;;
    redact)       TARGET_BIN=jpdfium_redact_fuzz;             CORPUS_NAME=redact-corpus;             DICT="native/bridge/fuzz/pdf.dict" ;;
    qpdf)         TARGET_BIN=jpdfium_qpdf_fuzz;               CORPUS_NAME=qpdf-corpus;               DICT="native/bridge/fuzz/pdf.dict" ;;
    text_pattern) TARGET_BIN=jpdfium_text_pattern_fuzz;       CORPUS_NAME=text-pattern-corpus;       DICT="native/bridge/fuzz/text_pattern.dict" ;;
    signature)    TARGET_BIN=jpdfium_signature_metadata_fuzz; CORPUS_NAME=signature-metadata-corpus; DICT="native/bridge/fuzz/pdf.dict" ;;
    media)        TARGET_BIN=jpdfium_media_rust_fuzz;         CORPUS_NAME=media-corpus;              DICT="native/bridge/fuzz/svg_png.dict" ;;
    vips)         TARGET_BIN=jpdfium_vips_fuzz;               CORPUS_NAME=vips-corpus;               DICT="native/bridge/fuzz/image_vips.dict" ;;
    *)            TARGET_BIN=""; CORPUS_NAME=""; DICT="" ;;
  esac
}

ALL_TARGETS=(
  jpdfium_fuzz
  jpdfium_parse_fuzz
  jpdfium_lifecycle_fuzz
  jpdfium_codec_fuzz
  jpdfium_font_fuzz
  jpdfium_stream_fuzz
  jpdfium_filter_fuzz
  jpdfium_document_ops_fuzz
  jpdfium_redact_fuzz
  jpdfium_qpdf_fuzz
  jpdfium_text_pattern_fuzz
  jpdfium_signature_metadata_fuzz
  jpdfium_media_rust_fuzz
)

build() {
  local cxx=""
  if [[ "$(uname)" == "Darwin" ]]; then
    cxx="$(brew --prefix llvm)/bin/clang++"
    icu_prefix="$(brew --prefix icu4c 2>/dev/null || true)"
    if [[ -n "$icu_prefix" && -d "$icu_prefix/lib/pkgconfig" ]]; then
      export PKG_CONFIG_PATH="$icu_prefix/lib/pkgconfig:${PKG_CONFIG_PATH:-}"
    else
      for pc in /opt/homebrew/opt/icu4c*/lib/pkgconfig /usr/local/opt/icu4c*/lib/pkgconfig; do
        if [[ -d "$pc" ]]; then
          export PKG_CONFIG_PATH="$pc:${PKG_CONFIG_PATH:-}"
          break
        fi
      done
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
  cmake --build native/build-fuzz --parallel --target "${ALL_TARGETS[@]}"
}

build_vips() {
  local cxx="clang++"
  if [[ "$(uname)" == "Darwin" ]]; then
    cxx="$(brew --prefix llvm)/bin/clang++"
  fi
  if [[ -n "${VIPS_PREFIX:-}" ]]; then
    export PKG_CONFIG_PATH="$VIPS_PREFIX/lib/pkgconfig:${PKG_CONFIG_PATH:-}"
    export DYLD_LIBRARY_PATH="$VIPS_PREFIX/lib:${DYLD_LIBRARY_PATH:-}"
    export LD_LIBRARY_PATH="$VIPS_PREFIX/lib:${LD_LIBRARY_PATH:-}"
  fi
  cmake -S native -B native/build-vips-fuzz -G Ninja \
    -DCMAKE_CXX_COMPILER="$cxx" \
    -DJPDFIUM_USE_PDFIUM=OFF -DJPDFIUM_BUILD_TESTS=OFF \
    -DJPDFIUM_BUILD_FUZZERS=OFF -DJPDFIUM_BUILD_VIPS_FUZZER=ON \
    -DJPDFIUM_SANITIZE=address,undefined \
    -DCMAKE_BUILD_TYPE=RelWithDebInfo
  cmake --build native/build-vips-fuzz --parallel --target jpdfium_vips_fuzz
}

seed_corpus() {
  local seed_args=("$PWD/native/build-fuzz")
  [[ "${FUZZ_INCLUDE_LARGE:-0}" == "1" ]] && seed_args+=(--include-large)
  python3 native/bridge/fuzz/generate_seeds.py "${seed_args[@]}"
}

TARGET_NAMES="parse|font|lifecycle|main|codec|stream|filter|document_ops|redact|qpdf|text_pattern|signature|media|vips"
JOBS="${FUZZ_JOBS:-4}"
export UBSAN_OPTIONS="halt_on_error=1:print_stacktrace=1"
export ASAN_OPTIONS="abort_on_error=1:detect_stack_use_after_return=1:strict_string_checks=1:alloc_dealloc_mismatch=1${ASAN_OPTIONS:+:$ASAN_OPTIONS}"
if [[ "$(uname)" == "Darwin" ]]; then
  export DYLD_LIBRARY_PATH="$PWD/native/pdfium/lib:$PWD/native/build-fuzz${DYLD_LIBRARY_PATH:+:$DYLD_LIBRARY_PATH}"
else
  export LSAN_OPTIONS="suppressions=$PWD/native/bridge/fuzz/lsan-suppressions.txt:print_suppressions=0${LSAN_OPTIONS:+:$LSAN_OPTIONS}"
fi

case "${1:-}" in
  build)
    build ;;
  build-vips)
    build_vips ;;
  run)
    resolve_target "${2:-}"
    [[ -n "$TARGET_BIN" ]] || { echo "usage: $0 run <$TARGET_NAMES> [secs]"; exit 2; }
    BUILD_DIR="$PWD/native/build-fuzz"
    [[ "$TARGET_BIN" == "jpdfium_vips_fuzz" ]] && BUILD_DIR="$PWD/native/build-vips-fuzz"
    if [[ "$TARGET_BIN" == "jpdfium_vips_fuzz" ]]; then
      python3 native/bridge/fuzz/generate_seeds.py "$BUILD_DIR"
      export ASAN_OPTIONS="detect_leaks=0:${ASAN_OPTIONS}"
    else
      seed_corpus
    fi
    secs="${3:-300}"
    rss=4096  # PDFium caches retained until library destroy grow worker RSS.
    max_len=4194304
    timeout=90
    case "$TARGET_BIN" in
      jpdfium_text_pattern_fuzz) max_len=65536; rss=2048; timeout=30 ;;
      jpdfium_media_rust_fuzz)   max_len=524288; rss=2048; timeout=30 ;;
      jpdfium_vips_fuzz)         max_len=524288; rss=2048; timeout=30 ;;
      jpdfium_filter_fuzz)       max_len=1048576; timeout=60 ;;
      jpdfium_parse_fuzz)        timeout=60 ;;
      jpdfium_fuzz)              timeout=120 ;;
      jpdfium_font_fuzz|jpdfium_stream_fuzz) max_len=8388608; timeout=90 ;;
    esac
    art_dir="$BUILD_DIR/artifacts/$TARGET_BIN"
    mkdir -p "$art_dir"
    args=(
      "$BUILD_DIR/$TARGET_BIN"
      -max_len="$max_len" -timeout="$timeout" -rss_limit_mb="$rss"
      -report_slow_units=5 -entropic_scale_per_exec_time=1
      -close_fd_mask=1 -use_value_profile=1 -reduce_inputs=1
      -max_total_time="$secs" -print_final_stats=1
      -artifact_prefix="${art_dir}/"
      -fork="$JOBS"
    )
    [[ -n "$DICT" ]] && args+=("-dict=$DICT")
    args+=("$BUILD_DIR/$CORPUS_NAME")
    exec "${args[@]}" ;;
  replay)
    # Usage: fuzz-local.sh replay <target> <file...>
    shift
    [[ $# -ge 2 ]] || { echo "usage: $0 replay <$TARGET_NAMES> <files...>"; exit 2; }
    t="$1"; shift
    resolve_target "$t"
    [[ -n "$TARGET_BIN" ]] || { echo "usage: $0 replay <$TARGET_NAMES> <files...>"; exit 2; }
    for f in "$@"; do
      case "$f" in
        /*) ;;
        *) f="$CALLER_DIR/$f" ;;
      esac
      echo "== $f"
      "native/build-fuzz/$TARGET_BIN" -runs=1 -timeout=60 "$f"
    done ;;
  minimize)
    resolve_target "${2:-}"
    [[ -n "$TARGET_BIN" ]] || { echo "usage: $0 minimize <$TARGET_NAMES> <crashfile>"; exit 2; }
    f="${3:-}"
    [[ -n "$f" ]] || { echo "usage: $0 minimize <$TARGET_NAMES> <crashfile>"; exit 2; }
    case "$f" in
      /*) ;;
      *) f="$CALLER_DIR/$f" ;;
    esac
    art_dir="$PWD/native/build-fuzz/artifacts/$TARGET_BIN"
    mkdir -p "$art_dir"
    exec "native/build-fuzz/$TARGET_BIN" -minimize_crash=1 -timeout=60 -runs=100000 \
      -artifact_prefix="${art_dir}/" "$f" ;;
  merge)
    resolve_target "${2:-}"
    [[ -n "$TARGET_BIN" ]] || { echo "usage: $0 merge <$TARGET_NAMES>"; exit 2; }
    cdir="$PWD/native/build-fuzz/$CORPUS_NAME"
    min_dir="${cdir}.min"
    max_len=4194304
    case "$TARGET_BIN" in
      jpdfium_text_pattern_fuzz) max_len=65536 ;;
      jpdfium_media_rust_fuzz)   max_len=524288 ;;
      jpdfium_filter_fuzz)       max_len=1048576 ;;
      jpdfium_font_fuzz|jpdfium_stream_fuzz) max_len=8388608 ;;
    esac
    rm -rf "$min_dir"
    mkdir -p "$min_dir"
    "native/build-fuzz/$TARGET_BIN" -merge=1 -close_fd_mask=1 -timeout=60 -ignore_timeouts=1 \
      -max_len="$max_len" -rss_limit_mb=4096 "$min_dir" "$cdir"
    rm -rf "$cdir"
    mv "$min_dir" "$cdir"
    echo "minimized $CORPUS_NAME -> $(find "$cdir" -maxdepth 1 -type f | wc -l | tr -d ' ') files" ;;
  cov)
    resolve_target "${2:-}"
    [[ -n "$TARGET_BIN" ]] || { echo "usage: $0 cov <$TARGET_NAMES>"; exit 2; }
    cdir="$PWD/native/build-fuzz/$CORPUS_NAME"
    echo "note: prints edge coverage counters; for line/branch HTML use a separate -fprofile-instr-generate -fcoverage-mapping build" >&2
    exec "native/build-fuzz/$TARGET_BIN" -runs=0 -close_fd_mask=1 -print_coverage=1 "$cdir" ;;
  *)
    echo "usage: $0 build | run <$TARGET_NAMES> [secs] | replay <target> <files...> | minimize <target> <file> | merge <target> | cov <target>"
    exit 2 ;;
esac
