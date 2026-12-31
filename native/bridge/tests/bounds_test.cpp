// bounds_test - exhaustive/table tests for the pure native bounds helpers.

#include <cmath>
#include <cstdint>
#include <cstdio>
#include <limits>
#include <string>
#include <vector>

#include "jpdfium_bounds.h"
#include "jpdfium_json.h"

namespace {

int g_failures = 0;
long long g_checks = 0;

#define CHECK(cond, what)                                                                    \
    do {                                                                                     \
        ++g_checks;                                                                          \
        if (!(cond)) {                                                                       \
            if (g_failures < 40) {                                                           \
                std::fprintf(stderr, "bounds_test: FAIL %s (line %d): %s\n", what, __LINE__, \
                             #cond);                                                         \
            }                                                                                \
            ++g_failures;                                                                    \
        }                                                                                    \
    } while (0)

void testReadLe32() {
    for (unsigned b0 = 0; b0 < 256; b0 += 3) {
        for (unsigned b3 = 0; b3 < 256; b3 += 5) {
            std::uint8_t bytes[4] = {
                static_cast<std::uint8_t>(b0), static_cast<std::uint8_t>((b0 + b3) & 0xFF),
                static_cast<std::uint8_t>((b0 * 3 + b3) & 0xFF), static_cast<std::uint8_t>(b3)};
            const std::uint32_t expected =
                (std::uint32_t(bytes[0])) | (std::uint32_t(bytes[1]) << 8) |
                (std::uint32_t(bytes[2]) << 16) | (std::uint32_t(bytes[3]) << 24);
            CHECK(jpdfium_bounds::readLe32(bytes) == expected, "little-endian decode");
        }
    }
    const std::uint8_t high[4] = {0xFF, 0x00, 0x00, 0x80};
    CHECK(jpdfium_bounds::readLe32(high) == 0x800000FFu, "high bit set decode");
    CHECK(static_cast<std::int32_t>(jpdfium_bounds::readLe32(high)) ==
              std::numeric_limits<std::int32_t>::min() + 255,
          "signed reinterpretation");
}

void testPageGeometry() {
    const float values[] = {-INFINITY, -1.0f, 0.0f, 1.0f, 612.0f, 3.4e38f, INFINITY, NAN};
    for (float w : values) {
        for (float h : values) {
            const bool valid = std::isfinite(w) && std::isfinite(h) && w > 0 && h > 0;
            CHECK(jpdfium_bounds::pageGeometryValid(w, h, 0.0f) == valid,
                  "page geometry width/height validation");
        }
    }
    const float margins[] = {-INFINITY, -1.0f, 0.0f, 36.0f, 306.0f, 1000.0f, INFINITY, NAN};
    for (float margin : margins) {
        const bool valid = std::isfinite(margin) && margin >= 0.0f &&
                           static_cast<double>(612.0f) - 2.0 * static_cast<double>(margin) > 0.0 &&
                           static_cast<double>(792.0f) - 2.0 * static_cast<double>(margin) > 0.0;
        CHECK(jpdfium_bounds::pageGeometryValid(612.0f, 792.0f, margin) == valid,
              "page geometry margin validation");
    }
}

void testRectFinite() {
    const float maxValue = std::numeric_limits<float>::max();
    CHECK(jpdfium_bounds::rectFinite(0, 0, 10, 10, true), "ordinary positive rect valid");
    CHECK(!jpdfium_bounds::rectFinite(0, 0, 0, 10, true), "zero width rejected when positive");
    CHECK(jpdfium_bounds::rectFinite(0, 0, 0, 10, false), "zero width allowed when optional");
    CHECK(!jpdfium_bounds::rectFinite(0, 0, -1, 10, true), "negative size rejected");
    CHECK(!jpdfium_bounds::rectFinite(NAN, 0, 10, 10, false), "NaN x rejected");
    CHECK(!jpdfium_bounds::rectFinite(0, INFINITY, 10, 10, false), "infinite y rejected");
    CHECK(!jpdfium_bounds::rectFinite(maxValue, 0, maxValue, 10, false), "sum overflow rejected");
    CHECK(!jpdfium_bounds::rectFinite(0, -maxValue, 10, -maxValue, false),
          "negative sum overflow rejected");
    CHECK(jpdfium_bounds::finiteFloat(1.5), "ordinary double in float range");
    CHECK(!jpdfium_bounds::finiteFloat(1e300), "huge double outside float range");
}

void testRawImageGeometry() {
    const int widths[] = {-1,  0,     1,         2,         3,
                          100, 46340, 536870911, 536870912, std::numeric_limits<int>::max()};
    const int heights[] = {-1, 0, 1, 2, 65535, 46341, 1000000, std::numeric_limits<int>::max()};
    const int channels_list[] = {-1, 0, 1, 3, 4, 5, std::numeric_limits<int>::max()};
    for (int w : widths) {
        for (int h : heights) {
            for (int channels : channels_list) {
                jpdfium_bounds::RawImageGeometry out{};
                const bool expected =
                    w > 0 && h > 0 && channels > 0 &&
                    w <= std::numeric_limits<int>::max() / channels &&
                    static_cast<std::int64_t>(w) * h <= std::numeric_limits<int>::max();
                const bool actual = jpdfium_bounds::rawImageGeometry(w, h, channels, &out);
                CHECK(actual == expected, "raw image geometry acceptance");
                if (expected) {
                    const auto pixels =
                        static_cast<std::uint64_t>(w) * static_cast<std::uint64_t>(h);
                    CHECK(out.pixelBytes == pixels * static_cast<std::uint64_t>(channels),
                          "pixel bytes exact");
                    CHECK(out.rowBytes == w * channels, "row bytes exact");
                }
            }
        }
    }
}

void testFramePayloadFits() {
    const std::uint64_t available[] = {
        0u,  1u,  7u,    8u,          9u,
        12u, 16u, 1000u, 0xFFFFFFFFu, std::numeric_limits<std::uint64_t>::max()};
    const std::uint64_t payloads[] = {0u,
                                      1u,
                                      4u,
                                      8u,
                                      9u,
                                      992u,
                                      std::numeric_limits<std::uint64_t>::max() - 7u,
                                      std::numeric_limits<std::uint64_t>::max()};
    for (std::uint64_t availableBytes : available) {
        for (std::uint64_t payload : payloads) {
            const bool expected = availableBytes >= 8u && payload <= availableBytes - 8u;
            CHECK(jpdfium_bounds::framePayloadFits(availableBytes, payload) == expected,
                  "frame payload fits");
        }
    }
}

void testBrotliCapacity() {
    const std::int64_t lengths[] = {
        std::numeric_limits<std::int64_t>::min(), -1, 0, 1, 2, 1023, 1024, 1025, 4096, 4194304,
        std::numeric_limits<std::int64_t>::max()};
    for (std::int64_t length : lengths) {
        std::size_t out = 0;
        const bool actual = jpdfium_bounds::brotliDecodeCapacity(length, &out);
        const auto unsignedLen = static_cast<std::uint64_t>(length);
        const auto maxSize = static_cast<std::uint64_t>(std::numeric_limits<std::size_t>::max());
        const bool expected = length > 0 && unsignedLen <= maxSize && unsignedLen <= maxSize / 4u;
        CHECK(actual == expected, "brotli capacity acceptance");
        if (expected) {
            std::size_t wanted = static_cast<std::size_t>(unsignedLen) * 4u;
            if (wanted < 4096u) wanted = 4096u;
            CHECK(out == wanted, "brotli capacity value");
        }
    }
}

void testSampledDimensions() {
    const std::int64_t samplesList[] = {std::numeric_limits<std::int64_t>::min(),
                                        -1,
                                        0,
                                        1,
                                        2,
                                        1024,
                                        4096,
                                        4194303,
                                        4194304,
                                        4194305,
                                        std::numeric_limits<std::int64_t>::max()};
    const std::int64_t dimList[] = {std::numeric_limits<std::int64_t>::min(),
                                    -1,
                                    0,
                                    1,
                                    2,
                                    1024,
                                    4096,
                                    4194304,
                                    4194305,
                                    1000000000,
                                    std::numeric_limits<std::int64_t>::max()};
    constexpr std::int64_t kMax = jpdfium_bounds::kPdfxMaxSamples;
    for (std::int64_t samples : samplesList) {
        for (std::int64_t dim : dimList) {
            std::int64_t out = -999;
            const bool expected = samples >= 1 && dim >= 1 && dim <= kMax && samples <= kMax / dim;
            const bool actual = jpdfium_bounds::multiplySampledDimension(samples, dim, kMax, &out);
            CHECK(actual == expected, "sampled dimension acceptance");
            if (expected) CHECK(out == samples * dim, "sampled dimension product");
        }
    }
}

void testInlineImagePixels() {
    const std::int64_t widths[] = {
        -1, 0, 1, 100, 10000, 10001, 65535, 65536, std::numeric_limits<std::int64_t>::max()};
    const std::int64_t heights[] = {
        -1, 0, 1, 100, 10000, 10001, 65535, 65536, std::numeric_limits<std::int64_t>::max()};
    const std::size_t decodedSizes[] = {
        0u, 1u, 2u, 3u, 29999u, 30000u, 300000000u, std::numeric_limits<std::size_t>::max()};
    for (std::int64_t w : widths) {
        for (std::int64_t h : heights) {
            for (std::size_t decoded : decodedSizes) {
                std::uint64_t out = 0;
                const bool actual = jpdfium_bounds::inlineImagePixels(w, h, decoded, &out);
                bool expected = w > 0 && h > 0 && w <= 65535 && h <= 65535;
                if (expected) {
                    const std::int64_t pixels = w * h;
                    expected = pixels > 0 && pixels <= 100'000'000 &&
                               static_cast<std::uint64_t>(decoded) >=
                                   static_cast<std::uint64_t>(pixels) * 3u;
                    if (expected)
                        CHECK(out == static_cast<std::uint64_t>(pixels),
                              "inline image pixel count");
                }
                if (!expected) CHECK(out == 0, "rejected inline image leaves output unchanged");
                CHECK(actual == expected, "inline image acceptance");
            }
        }
    }
    std::uint64_t out = 0;
    CHECK(jpdfium_bounds::inlineImagePixels(10000, 10000, 300000000u, &out) && out == 100000000u,
          "max inline image accepted");
    CHECK(!jpdfium_bounds::inlineImagePixels(10001, 10000, 300030000u, &out),
          "inline image over pixel cap rejected");
}

void testPixelCountFitsSize() {
    const std::uint64_t values[] = {0u,
                                    1u,
                                    2u,
                                    1000u,
                                    65535u,
                                    std::numeric_limits<std::uint64_t>::max() - 1u,
                                    std::numeric_limits<std::uint64_t>::max()};
    const auto maxSize = static_cast<std::uint64_t>(std::numeric_limits<std::size_t>::max());
    for (std::uint64_t w : values) {
        for (std::uint64_t h : values) {
            std::size_t out = 0;
            const bool expected = w != 0 && h != 0 && w <= maxSize / h;
            const bool actual = jpdfium_bounds::pixelCountFitsSize(w, h, &out);
            CHECK(actual == expected, "pixel count acceptance");
            if (expected) CHECK(out == static_cast<std::size_t>(w * h), "pixel count value");
        }
    }
}

void testExtentToInt() {
    const double values[] = {-INFINITY, -100.0,       -1.0,         -0.0,     0.0,
                             0.5,       0.999,        1.0,          1.9,      7.9,
                             100.0,     2147483647.0, 2147483648.0, INFINITY, NAN};
    const double maxValues[] = {-1.0, 0.0, 1.0, 10.0, 2147483647.0, 2147483648.0, INFINITY, NAN};
    for (double value : values) {
        for (double maxValue : maxValues) {
            int out = -777;
            const bool expected = std::isfinite(value) && value > 0 && std::isfinite(maxValue) &&
                                  maxValue > 0 && value <= maxValue && maxValue <= 2147483647.0 &&
                                  static_cast<int>(value) > 0;
            const bool actual = jpdfium_bounds::extentToInt(value, maxValue, &out);
            CHECK(actual == expected, "extentToInt acceptance");
            if (expected)
                CHECK(out == static_cast<int>(value), "extentToInt truncation");
            else
                CHECK(out == -777, "extentToInt failure leaves output unchanged");
        }
    }
}

void testExtentReserve() {
    const std::size_t values[] = {
        0u, 1u, 2u, 10u, 100u, 1000000u, std::numeric_limits<std::size_t>::max()};
    for (std::size_t used : values) {
        for (std::size_t add : values) {
            for (std::size_t limit : values) {
                std::size_t out = 0;
                const bool expected = add <= limit && used <= limit - add;
                const bool actual = jpdfium_bounds::extentReserve(used, add, limit, &out);
                CHECK(actual == expected, "extentReserve acceptance");
                if (expected) CHECK(out == used + add, "extentReserve value");
            }
        }
    }
}

void testJsonHelpers() {
    std::string raw = "a\"\\\b\f\n\r\t";
    raw.push_back('\x01');
    CHECK(jpdfium_json::escape(raw) == "a\\\"\\\\\\b\\f\\n\\r\\t\\u0001",
          "JSON escape covers quotes, escapes and control bytes");
    std::string number;
    jpdfium_json::appendNumber(number, NAN);
    jpdfium_json::appendNumber(number, INFINITY);
    CHECK(number == "00", "JSON non-finite numbers become zero");
    number.clear();
    jpdfium_json::appendNumber(number, -1.5);
    CHECK(number == "-1.5", "JSON finite number formatting");
}

}  // namespace

int main() {
    testReadLe32();
    testPageGeometry();
    testRectFinite();
    testRawImageGeometry();
    testFramePayloadFits();
    testBrotliCapacity();
    testSampledDimensions();
    testInlineImagePixels();
    testPixelCountFitsSize();
    testExtentToInt();
    testExtentReserve();
    testJsonHelpers();
    if (g_failures != 0) {
        std::fprintf(stderr, "bounds_test: %d failure(s) in %lld checks\n", g_failures, g_checks);
        return 1;
    }
    std::printf("bounds_test: PASS (%lld checks)\n", g_checks);
    return 0;
}
