#!/bin/bash
set -euo pipefail
# Build every JPDFium libFuzzer target, dictionary, .options, and seed corpus
# for ClusterFuzzLite.
#
# The root workflow builds the same targets directly; this script exists so
# ClusterFuzzLite can discover, sanitize, and seed them in its own image.

PROJECT_DIR="$SRC/jpdfium"
# ClusterFuzzLite checks the repository out at $SRC/jpdfium. Local smoke tests
# may run this script from the repository itself; use it when the conventional
# path is not the project root.
if [ ! -d "$PROJECT_DIR/native" ]; then
  PROJECT_DIR="$(pwd)"
fi
cd "$PROJECT_DIR"

# ClusterFuzzLite exports nightly-only -Zsanitizer flags. The project pins a
# stable Rust toolchain for its static library; the C/C++ bridge and fuzz
# harness still carry ASan/UBSan.
unset RUSTFLAGS RUSTDOCFLAGS

# Build fuzzers with libc++. Make that explicit for every C++ dependency built
# below so qpdf and pugixml expose std::__1 symbols rather than mixing in the
# image's libstdc++ ABI.
case " ${CXXFLAGS:-} " in
  *" -stdlib=libc++ "*) ;;
  *) export CXXFLAGS="${CXXFLAGS:-} -stdlib=libc++" ;;
esac
export PKG_CONFIG_PATH="/usr/local/lib/pkgconfig:${PKG_CONFIG_PATH:-}"

# Build qpdf 12 with the same libc++ ABI as the bridge in this compile stage.
# Building it in the Dockerfile would use the image's default libstdc++ and
# leave every QPDF symbol unresolved at the fuzzer link.
bash native/build-qpdf-native-crypto.sh

# System pugixml is libstdc++; build the pinned release from source with the
# same libc++ flags before CMake resolves pkg-config.
PUGIXML_TAG=v1.16
PUGIXML_WORK="$(mktemp -d)"
SEED_DIR=""
cleanup() {
  rm -rf "$PUGIXML_WORK"
  if [ -n "$SEED_DIR" ]; then
    rm -rf "$SEED_DIR"
  fi
}
trap cleanup EXIT
git clone --depth 1 -b "$PUGIXML_TAG" https://github.com/zeux/pugixml.git "$PUGIXML_WORK/src"
cmake -S "$PUGIXML_WORK/src" -B "$PUGIXML_WORK/build" \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_INSTALL_PREFIX=/usr/local \
  -DBUILD_SHARED_LIBS=OFF \
  -DBUILD_TESTS=OFF \
  -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
  -DCMAKE_CXX_FLAGS="${CXXFLAGS} -fPIC"
cmake --build "$PUGIXML_WORK/build" --parallel
cmake --install "$PUGIXML_WORK/build"
export PKG_CONFIG_PATH="/usr/local/lib/pkgconfig:${PKG_CONFIG_PATH}"

# The prebuilt PDFium fork is checksum-pinned in native/pdfium-checksums.txt.
bash native/fetch-prebuilt-pdfium.sh linux-x64

cmake -S native -B build-fuzz \
  -DCMAKE_C_COMPILER=clang \
  -DCMAKE_CXX_COMPILER=clang++ \
  -DCMAKE_BUILD_TYPE=RelWithDebInfo \
  -DJPDFIUM_USE_PDFIUM=ON \
  -DPDFIUM_DIR="$PROJECT_DIR/native/pdfium" \
  -DJPDFIUM_BUILD_FUZZERS=ON \
  -DJPDFIUM_BUILD_TESTS=OFF \
  -DJPDFIUM_SANITIZE="${SANITIZER:-address}"

targets=(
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
cmake --build build-fuzz --parallel --target "${targets[@]}"

for target in "${targets[@]}"; do
  test -x "build-fuzz/$target"
  cp "build-fuzz/$target" "$OUT/"
  if [ -f "native/bridge/fuzz/${target}.options" ]; then
    cp "native/bridge/fuzz/${target}.options" "$OUT/${target}.options"
  fi
done

# ClusterFuzzLite runs the binaries from $OUT in a runner image that does not
# have qpdf/ICU/pcre2/PDFium. Bundle the shared libraries and point every binary
# at its siblings; system C/C++ runtime libraries stay on the runner.
for target in "${targets[@]}"; do
  ldd "build-fuzz/$target" | while read -r line; do
    case "$line" in
      *"=> /"*)
        dep="${line##*=> }"
        dep="${dep%% (*}"
        case "$(basename "$dep")" in
          libc.so*|libm.so*|libpthread.so*|librt.so*|libdl.so*|libstdc++.so*|libgcc_s.so*|ld-linux*)
            ;;
          *) cp -L "$dep" "$OUT/" 2>/dev/null || true ;;
        esac
        ;;
    esac
  done
done
# Keep absolute $OUT on the rpath for the bad-build check, which copies a
# binary to a temp directory before executing it; $ORIGIN covers the runner.
for binary in "$OUT"/jpdfium_fuzz "$OUT"/jpdfium_*_fuzz; do
  [ -x "$binary" ] || continue
  patchelf --set-rpath "\$ORIGIN:$OUT" "$binary"
done
for library in "$OUT"/*.so*; do
  [ -e "$library" ] && patchelf --set-rpath "\$ORIGIN:$OUT" "$library"
done

# Copy shared dictionaries referenced by .options files and per-target lookups.
cp native/bridge/fuzz/pdf.dict "$OUT/pdf.dict"
cp native/bridge/fuzz/text_pattern.dict "$OUT/text_pattern.dict"
cp native/bridge/fuzz/svg_png.dict "$OUT/svg_png.dict"
for target in jpdfium_fuzz jpdfium_parse_fuzz jpdfium_lifecycle_fuzz jpdfium_document_ops_fuzz jpdfium_redact_fuzz jpdfium_qpdf_fuzz jpdfium_signature_metadata_fuzz; do
  cp native/bridge/fuzz/pdf.dict "$OUT/${target}.dict"
done
cp native/bridge/fuzz/text_pattern.dict "$OUT/jpdfium_text_pattern_fuzz.dict"
cp native/bridge/fuzz/svg_png.dict "$OUT/jpdfium_media_rust_fuzz.dict"
cp native/bridge/fuzz/lsan-suppressions.txt "$OUT/lsan-suppressions.txt"

# Seed every target through the shared deterministic generator so local runs,
# GitHub CI, and ClusterFuzzLite start from the exact same corpora.
SEED_DIR="$(mktemp -d)"
python3 native/bridge/fuzz/generate_seeds.py "$SEED_DIR"

zip_corpus() {
  local target="$1"
  local subdir="$2"
  if [ -d "$SEED_DIR/$subdir" ] && [ -n "$(ls -A "$SEED_DIR/$subdir" 2>/dev/null)" ]; then
    (cd "$SEED_DIR/$subdir" && zip -q -j "$OUT/${target}_seed_corpus.zip" ./*)
  fi
}

zip_corpus jpdfium_fuzz corpus
zip_corpus jpdfium_parse_fuzz parse-corpus
zip_corpus jpdfium_lifecycle_fuzz lifecycle-corpus
zip_corpus jpdfium_codec_fuzz codec-corpus
zip_corpus jpdfium_font_fuzz font-corpus
zip_corpus jpdfium_stream_fuzz stream-corpus
zip_corpus jpdfium_filter_fuzz filter-corpus
zip_corpus jpdfium_document_ops_fuzz document-ops-corpus
zip_corpus jpdfium_redact_fuzz redact-corpus
zip_corpus jpdfium_qpdf_fuzz qpdf-corpus
zip_corpus jpdfium_text_pattern_fuzz text-pattern-corpus
zip_corpus jpdfium_signature_metadata_fuzz signature-metadata-corpus
zip_corpus jpdfium_media_rust_fuzz media-corpus
