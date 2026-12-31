// jpdfium_bounds.h - Pure overflow/geometry guards shared by the bridge and tests.
#ifndef JPDFIUM_BOUNDS_H
#define JPDFIUM_BOUNDS_H

#include <cmath>
#include <cstddef>
#include <cstdint>
#include <limits>

namespace jpdfium_bounds {

// Unsigned little-endian 32-bit decode (no signed-shift UB).
inline std::uint32_t readLe32(const std::uint8_t* p) noexcept {
    return static_cast<std::uint32_t>(p[0]) | (static_cast<std::uint32_t>(p[1]) << 8) |
           (static_cast<std::uint32_t>(p[2]) << 16) | (static_cast<std::uint32_t>(p[3]) << 24);
}

inline bool finitePositive(double value) noexcept {
    return std::isfinite(value) && value > 0;
}

inline bool finiteNonNegative(double value) noexcept {
    return std::isfinite(value) && value >= 0;
}

inline bool pageGeometryValid(float width, float height, float margin) noexcept {
    if (!std::isfinite(width) || !std::isfinite(height) || !std::isfinite(margin) || width <= 0 ||
        height <= 0 || margin < 0) {
        return false;
    }
    // The drawable area must remain positive. Computing in double first avoids
    // overflowing float when a caller passes an enormous margin.
    const double availableWidth = static_cast<double>(width) - 2.0 * static_cast<double>(margin);
    const double availableHeight = static_cast<double>(height) - 2.0 * static_cast<double>(margin);
    return availableWidth > 0.0 && availableHeight > 0.0;
}

inline bool finiteFloat(double value) noexcept {
    const double maxFloat = static_cast<double>(std::numeric_limits<float>::max());
    return std::isfinite(value) && value >= -maxFloat && value <= maxFloat;
}

// Validates an axis-aligned rectangle and that x+w / y+h remain finite floats.
// When requirePositiveSize is true, w and h must also both be > 0.
inline bool rectFinite(float x, float y, float w, float h,
                       bool requirePositiveSize = false) noexcept {
    if (!std::isfinite(x) || !std::isfinite(y) || !std::isfinite(w) || !std::isfinite(h)) {
        return false;
    }
    if (requirePositiveSize && (w <= 0.0f || h <= 0.0f)) return false;
    return finiteFloat(static_cast<double>(x) + static_cast<double>(w)) &&
           finiteFloat(static_cast<double>(y) + static_cast<double>(h));
}

struct RawImageGeometry {
    std::uint64_t pixelBytes = 0;
    int rowBytes = 0;
};

// Validate decoded image dimensions before any FPDFBitmap_Create / byte math.
inline bool rawImageGeometry(int width, int height, int channels, RawImageGeometry* out) noexcept {
    if (width <= 0 || height <= 0 || channels <= 0) return false;
    constexpr int kMaxInt = std::numeric_limits<int>::max();
    if (width > kMaxInt / channels) return false;
    const std::int64_t pixels = static_cast<std::int64_t>(width) * height;
    if (pixels <= 0 || pixels > kMaxInt) return false;
    const std::uint64_t bytes =
        static_cast<std::uint64_t>(pixels) * static_cast<std::uint64_t>(channels);
    if (bytes > static_cast<std::uint64_t>(std::numeric_limits<std::size_t>::max())) return false;
    if (out) {
        out->pixelBytes = bytes;
        out->rowBytes = width * channels;
    }
    return true;
}

// |available| includes the 8-byte frame header; check via subtraction so an
// overflowing 8 + payload cannot wrap.
inline bool framePayloadFits(std::uint64_t available, std::uint64_t payload) noexcept {
    return available >= 8u && payload <= available - 8u;
}

// Admit Brotli decode capacity (`compressedLen * 4`, floor 4096) without wrap.
inline bool brotliDecodeCapacity(std::int64_t compressedLen, std::size_t* outCapacity) noexcept {
    if (compressedLen <= 0) return false;
    const auto len = static_cast<std::uint64_t>(compressedLen);
    const auto maxSize = static_cast<std::uint64_t>(std::numeric_limits<std::size_t>::max());
    if (len > maxSize || len > maxSize / 4u) return false;
    std::size_t capacity = static_cast<std::size_t>(len) * 4u;
    if (capacity < 4096u) capacity = 4096u;
    if (outCapacity) *outCapacity = capacity;
    return true;
}

constexpr std::int64_t kPdfxMaxSamples = std::int64_t{1} << 22;
constexpr std::int64_t kPdfxMaxImageDimension = 65535;
constexpr std::int64_t kPdfxMaxImagePixels = 100'000'000;

// Multiply sampled-function dimensions while keeping the product <= limit.
inline bool multiplySampledDimension(std::int64_t samples, std::int64_t dim,
                                     std::int64_t maxSamples, std::int64_t* outSamples) noexcept {
    if (samples < 1 || dim < 1 || maxSamples < 1 || dim > maxSamples ||
        samples > maxSamples / dim) {
        return false;
    }
    if (outSamples) *outSamples = samples * dim;
    return true;
}

// Validate an inline image's dimensions, pixel cap and decoded byte length.
inline bool inlineImagePixels(std::int64_t width, std::int64_t height, std::size_t decodedSize,
                              std::uint64_t* outPixels) noexcept {
    if (width <= 0 || height <= 0 || width > kPdfxMaxImageDimension ||
        height > kPdfxMaxImageDimension) {
        return false;
    }
    const std::int64_t pixels = width * height;
    if (pixels <= 0 || pixels > kPdfxMaxImagePixels) return false;
    const auto required = static_cast<std::uint64_t>(pixels) * 3u;
    if (required > static_cast<std::uint64_t>(std::numeric_limits<std::size_t>::max()) ||
        static_cast<std::uint64_t>(decodedSize) < required) {
        return false;
    }
    if (outPixels) *outPixels = static_cast<std::uint64_t>(pixels);
    return true;
}

// Product of non-zero image dimensions must fit size_t.
inline bool pixelCountFitsSize(std::uint64_t width, std::uint64_t height,
                               std::size_t* outPixels) noexcept {
    if (width == 0 || height == 0) return false;
    const auto maxSize = static_cast<std::uint64_t>(std::numeric_limits<std::size_t>::max());
    if (width > maxSize / height) return false;
    if (outPixels) *outPixels = static_cast<std::size_t>(width * height);
    return true;
}

// Narrow a positive finite extent to a positive int capped by maxValue.
inline bool extentToInt(double value, double maxValue, int* outValue) noexcept {
    if (!std::isfinite(value) || value <= 0 || !std::isfinite(maxValue) || maxValue <= 0 ||
        value > maxValue || maxValue > static_cast<double>(std::numeric_limits<int>::max())) {
        return false;
    }
    const int narrowed = static_cast<int>(value);
    if (narrowed <= 0) return false;
    if (outValue) *outValue = narrowed;
    return true;
}

// Inverse of a sampling extent: reset the work counter when a budget is hit.
inline bool extentReserve(std::size_t used, std::size_t add, std::size_t limit,
                          std::size_t* outTotal) noexcept {
    if (add > limit || used > limit - add) return false;
    if (outTotal) *outTotal = used + add;
    return true;
}

}  // namespace jpdfium_bounds

#endif  // JPDFIUM_BOUNDS_H
