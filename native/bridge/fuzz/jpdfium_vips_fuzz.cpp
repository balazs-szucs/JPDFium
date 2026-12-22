// jpdfium_vips_fuzz - libFuzzer harness for libvips decode, transform, metadata,
// thumbnail, and round-trip encode paths.
//
// Accepts either raw image bytes or an optional 8-byte control prefix:
//   [0..3] = "JPVF"
//   [4]    = loader mode (0=auto, 1=png, 2=jpeg, 3=webp, 4=tiff, 5=heif, 6=jxl, 7=jp2k, 8=gif)
//   [5]    = fail-on mode (0..3)
//   [6]    = flags (bit0=random access, bit1=multi-frame, bit2=thumbnail, bit3=transforms,
//                   bit4=roundtrip save, bit5=multi-page tiff save)
//   [7]    = saver selector + quality/lossless/strip bits
//
// A custom mutator repairs PNG chunk CRCs and RIFF/WebP container sizes most of
// the time so mutations stay structurally valid enough to explore deep decoders,
// while still letting corrupt checksums/lengths through on the remaining runs.

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <string>

#if defined(__clang__)
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wcast-qual"
#pragma clang diagnostic ignored "-Wold-style-cast"
#pragma clang diagnostic ignored "-Wsign-conversion"
#pragma clang diagnostic ignored "-Wconversion"
#pragma clang diagnostic ignored "-Wundef"
#pragma clang diagnostic ignored "-Wshadow"
#pragma clang diagnostic ignored "-Wpedantic"
#pragma clang diagnostic ignored "-Wdeprecated-declarations"
#endif
#include <vips/vips.h>
#if defined(__clang__)
#pragma clang diagnostic pop
#endif

#include "jpdfium_fuzz_common.h"

extern "C" size_t LLVMFuzzerMutate(uint8_t* Data, size_t Size, size_t MaxSize);

namespace {

constexpr size_t kMaxInputSize = 512 * 1024;
constexpr size_t kHeaderSize = 8;
constexpr int kMaxDim = 512;
constexpr int64_t kMaxPixels = 262144;     // 512 * 512
constexpr int64_t kMaxAggPixels = 524288;  // 2 * 512 * 512
constexpr int kMaxFrames = 8;
constexpr int kTransformMaxDim = 128;

using jpdfium_fuzz::deriveHashPair;

struct VipsImgGuard {
    VipsImage* ptr = nullptr;
    VipsImgGuard() = default;
    explicit VipsImgGuard(VipsImage* p) : ptr(p) {}
    ~VipsImgGuard() {
        reset();
    }
    VipsImgGuard(const VipsImgGuard&) = delete;
    VipsImgGuard& operator=(const VipsImgGuard&) = delete;
    VipsImgGuard(VipsImgGuard&& other) noexcept : ptr(other.ptr) {
        other.ptr = nullptr;
    }
    VipsImgGuard& operator=(VipsImgGuard&& other) noexcept {
        if (this != &other) {
            reset();
            ptr = other.ptr;
            other.ptr = nullptr;
        }
        return *this;
    }
    void reset(VipsImage* p = nullptr) {
        if (ptr) g_object_unref(ptr);
        ptr = p;
    }
    explicit operator bool() const {
        return ptr != nullptr;
    }
};

void silenceLog(const gchar*, GLogLevelFlags, const gchar*, gpointer) {}

uint32_t readBe32(const uint8_t* p) {
    return (static_cast<uint32_t>(p[0]) << 24) | (static_cast<uint32_t>(p[1]) << 16) |
           (static_cast<uint32_t>(p[2]) << 8) | static_cast<uint32_t>(p[3]);
}

void writeBe32(uint8_t* p, uint32_t v) {
    p[0] = static_cast<uint8_t>((v >> 24) & 0xFFU);
    p[1] = static_cast<uint8_t>((v >> 16) & 0xFFU);
    p[2] = static_cast<uint8_t>((v >> 8) & 0xFFU);
    p[3] = static_cast<uint8_t>(v & 0xFFU);
}

void writeLe32(uint8_t* p, uint32_t v) {
    p[0] = static_cast<uint8_t>(v & 0xFFU);
    p[1] = static_cast<uint8_t>((v >> 8) & 0xFFU);
    p[2] = static_cast<uint8_t>((v >> 16) & 0xFFU);
    p[3] = static_cast<uint8_t>((v >> 24) & 0xFFU);
}

uint32_t crc32Ieee(const uint8_t* data, size_t len) {
    static const auto table = [] {
        std::array<uint32_t, 256> t{};
        for (uint32_t i = 0; i < 256; ++i) {
            uint32_t c = i;
            for (int b = 0; b < 8; ++b) {
                c = (c & 1U) ? (0xEDB88320U ^ (c >> 1U)) : (c >> 1U);
            }
            t[i] = c;
        }
        return t;
    }();
    uint32_t c = 0xFFFFFFFFU;
    for (size_t i = 0; i < len; ++i) {
        c = table[(c ^ data[i]) & 0xFFU] ^ (c >> 8U);
    }
    return c ^ 0xFFFFFFFFU;
}

void repairPngCrcs(uint8_t* buf, size_t size) {
    static constexpr uint8_t kPngSig[8] = {0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    if (size < 20 || std::memcmp(buf, kPngSig, sizeof(kPngSig)) != 0) return;
    size_t pos = 8;
    while (pos + 12 <= size) {
        const uint32_t chunkLen = readBe32(buf + pos);
        if (chunkLen > size - pos - 12) break;
        const uint32_t crc = crc32Ieee(buf + pos + 4, static_cast<size_t>(chunkLen) + 4);
        writeBe32(buf + pos + 8 + chunkLen, crc);
        pos += static_cast<size_t>(chunkLen) + 12;
    }
}

void repairRiffWebpSize(uint8_t* buf, size_t size) {
    if (size < 12) return;
    if (std::memcmp(buf, "RIFF", 4) != 0 || std::memcmp(buf + 8, "WEBP", 4) != 0) return;
    if (size - 8 > UINT32_MAX) return;
    writeLe32(buf + 4, static_cast<uint32_t>(size - 8));
}

bool validDims(VipsImage* img, int maxDim, int64_t maxPixels) {
    if (!img) return false;
    const int w = vips_image_get_width(img);
    const int h = vips_image_get_height(img);
    if (w <= 0 || h <= 0 || w > maxDim || h > maxDim) return false;
    return static_cast<int64_t>(w) * static_cast<int64_t>(h) <= maxPixels;
}

VipsFailOn selectFailOn(uint8_t b) {
    switch (b & 0x03U) {
        case 0:
            return VIPS_FAIL_ON_NONE;
        case 1:
            return VIPS_FAIL_ON_TRUNCATED;
        case 2:
            return VIPS_FAIL_ON_ERROR;
        default:
            return VIPS_FAIL_ON_WARNING;
    }
}

void inspectMetadata(VipsImage* img) {
    gchar** fields = vips_image_get_fields(img);
    if (!fields) return;
    for (gchar** f = fields; *f != nullptr; ++f) {
        const GType t = vips_image_get_typeof(img, *f);
        if (t == G_TYPE_INT) {
            int v = 0;
            (void)vips_image_get_int(img, *f, &v);
        } else if (t == G_TYPE_DOUBLE) {
            double d = 0.0;
            (void)vips_image_get_double(img, *f, &d);
            volatile double sink = d;
            (void)sink;
        } else if (t == VIPS_TYPE_REF_STRING) {
            const char* s = nullptr;
            if (vips_image_get_string(img, *f, &s) == 0 && s != nullptr) {
                (void)std::strlen(s);
            }
        } else if (t == VIPS_TYPE_BLOB) {
            const void* blob = nullptr;
            size_t blobLen = 0;
            if (vips_image_get_blob(img, *f, &blob, &blobLen) == 0 && blob != nullptr &&
                blobLen > 0) {
                volatile uint8_t first = static_cast<const uint8_t*>(blob)[0];
                (void)first;
            }
        }
    }
    g_strfreev(fields);
}

VipsImage* loadBufferByMode(const uint8_t* data, size_t size, uint8_t mode, VipsAccess access,
                            VipsFailOn failOn, int page, int nPages) {
    VipsImage* out = nullptr;
    int rc = -1;
    void* buf = const_cast<void*>(static_cast<const void*>(data));
    switch (mode % 9) {
        case 0:
            out = vips_image_new_from_buffer(data, size, "", "access", access, "fail-on", failOn,
                                             nullptr);
            return out;
        case 1:
            rc = vips_pngload_buffer(buf, size, &out, "access", access, "fail-on", failOn, nullptr);
            break;
        case 2:
            rc =
                vips_jpegload_buffer(buf, size, &out, "access", access, "fail-on", failOn, nullptr);
            break;
        case 3:
            rc = vips_webpload_buffer(buf, size, &out, "access", access, "fail-on", failOn, "page",
                                      page, "n", nPages, nullptr);
            break;
        case 4:
            rc = vips_tiffload_buffer(buf, size, &out, "access", access, "fail-on", failOn, "page",
                                      page, "n", nPages, nullptr);
            break;
        case 5:
            rc = vips_heifload_buffer(buf, size, &out, "access", access, "fail-on", failOn, "page",
                                      page, "n", nPages, nullptr);
            break;
        case 6:
            rc = vips_jxlload_buffer(buf, size, &out, "access", access, "fail-on", failOn, nullptr);
            break;
        case 7:
            rc = vips_jp2kload_buffer(buf, size, &out, "access", access, "fail-on", failOn, "page",
                                      page, nullptr);
            break;
        default:
            rc = vips_gifload_buffer(buf, size, &out, "access", access, "fail-on", failOn, "page",
                                     page, "n", nPages, nullptr);
            break;
    }
    if (rc != 0) {
        if (out) g_object_unref(out);
        vips_error_clear();
        return nullptr;
    }
    return out;
}

VipsImgGuard normalizeToRgba(VipsImage* src) {
    if (!validDims(src, kMaxDim, kMaxPixels)) return {};
    VipsImage* rawSrgb = nullptr;
    if (vips_colourspace(src, &rawSrgb, VIPS_INTERPRETATION_sRGB, nullptr) != 0) {
        vips_error_clear();
        return {};
    }
    VipsImgGuard cur(rawSrgb);

    if (vips_image_get_format(cur.ptr) != VIPS_FORMAT_UCHAR) {
        VipsImage* castOut = nullptr;
        if (vips_cast_uchar(cur.ptr, &castOut, nullptr) != 0) {
            vips_error_clear();
            return {};
        }
        cur.reset(castOut);
    }

    const int hasAlpha = vips_image_hasalpha(cur.ptr);
    const int bands = vips_image_get_bands(cur.ptr);
    if (bands <= 0) return {};

    if (bands > 4) {
        VipsImage* ext = nullptr;
        const int keep = hasAlpha ? 4 : 3;
        if (vips_extract_band(cur.ptr, &ext, 0, "n", keep, nullptr) != 0) {
            vips_error_clear();
            return {};
        }
        cur.reset(ext);
    } else if (bands == 1 || bands == 2) {
        VipsImage* ext = nullptr;
        if (vips_extract_band(cur.ptr, &ext, 0, nullptr) != 0) {
            vips_error_clear();
            return {};
        }
        VipsImgGuard g0(ext);
        VipsImage* arr[3] = {g0.ptr, g0.ptr, g0.ptr};
        VipsImage* rgb = nullptr;
        if (vips_bandjoin(arr, &rgb, 3, nullptr) != 0) {
            vips_error_clear();
            return {};
        }
        VipsImgGuard rgbGuard(rgb);
        if (bands == 2) {
            VipsImage* a = nullptr;
            if (vips_extract_band(cur.ptr, &a, 1, nullptr) != 0) {
                vips_error_clear();
                return {};
            }
            VipsImgGuard aGuard(a);
            VipsImage* joined = nullptr;
            if (vips_bandjoin2(rgbGuard.ptr, aGuard.ptr, &joined, nullptr) != 0) {
                vips_error_clear();
                return {};
            }
            cur.reset(joined);
        } else {
            cur = std::move(rgbGuard);
        }
    }

    if (vips_image_get_bands(cur.ptr) == 3) {
        VipsImage* joined = nullptr;
        if (vips_bandjoin_const1(cur.ptr, &joined, 255.0, nullptr) != 0) {
            vips_error_clear();
            return {};
        }
        cur.reset(joined);
    }

    if (vips_image_get_bands(cur.ptr) != 4 || vips_image_get_format(cur.ptr) != VIPS_FORMAT_UCHAR) {
        abort();
    }

    size_t memLen = 0;
    void* mem = vips_image_write_to_memory(cur.ptr, &memLen);
    if (!mem) {
        vips_error_clear();
        return {};
    }
    const size_t expected = static_cast<size_t>(vips_image_get_width(cur.ptr)) *
                            static_cast<size_t>(vips_image_get_height(cur.ptr)) * 4U;
    if (memLen != expected) {
        g_free(mem);
        abort();
    }
    g_free(mem);
    return cur;
}

bool hasExpectedMagic(int saver, const uint8_t* buf, size_t len) {
    if (!buf || len < 12) return false;
    switch (saver) {
        case 0:
            return buf[0] == 0x89 && buf[1] == 'P' && buf[2] == 'N' && buf[3] == 'G';
        case 1:
            return buf[0] == 0xFF && buf[1] == 0xD8 && buf[len - 2] == 0xFF && buf[len - 1] == 0xD9;
        case 2:
            return std::memcmp(buf, "RIFF", 4) == 0 && std::memcmp(buf + 8, "WEBP", 4) == 0;
        case 3:
            return (buf[0] == 'I' && buf[1] == 'I' && buf[2] == 42 && buf[3] == 0) ||
                   (buf[0] == 'M' && buf[1] == 'M' && buf[2] == 0 && buf[3] == 42);
        case 4:
        case 5:
            return std::memcmp(buf + 4, "ftyp", 4) == 0;
        case 6:
            return (buf[0] == 0xFF && buf[1] == 0x0A) || std::memcmp(buf + 4, "JXL ", 4) == 0;
        case 7:
            return (std::memcmp(buf, "\x00\x00\x00\x0cjP  ", 8) == 0) ||
                   (buf[0] == 0xFF && buf[1] == 0x4F && buf[2] == 0xFF && buf[3] == 0x51);
        default:
            return true;
    }
}

void exerciseTransforms(VipsImage* rgba, uint8_t selector) {
    const int w = vips_image_get_width(rgba);
    const int h = vips_image_get_height(rgba);
    if (w <= 0 || h <= 0 || w > kTransformMaxDim || h > kTransformMaxDim) return;

    VipsImage* tmp = nullptr;
    if (vips_autorot(rgba, &tmp, nullptr) == 0) {
        VipsImgGuard g(tmp);
        if (!validDims(g.ptr, kMaxDim, kMaxPixels)) abort();
    } else {
        vips_error_clear();
    }

    tmp = nullptr;
    const double bg[3] = {255.0, 255.0, 255.0};
    VipsArrayDouble* arr = vips_array_double_new(bg, 3);
    if (vips_flatten(rgba, &tmp, "background", arr, nullptr) == 0) {
        g_object_unref(tmp);
    } else {
        vips_error_clear();
    }
    vips_area_unref(VIPS_AREA(arr));

    if (w >= 4 && h >= 4) {
        tmp = nullptr;
        const int cw = std::max(1, w / 2);
        const int ch = std::max(1, h / 2);
        const auto interesting = static_cast<VipsInteresting>(selector % 6);
        if (vips_smartcrop(rgba, &tmp, cw, ch, "interesting", interesting, nullptr) == 0) {
            VipsImgGuard g(tmp);
            if (vips_image_get_width(g.ptr) != cw || vips_image_get_height(g.ptr) != ch) abort();
        } else {
            vips_error_clear();
        }
    }

    tmp = nullptr;
    if (vips_premultiply(rgba, &tmp, nullptr) == 0) {
        VipsImgGuard prem(tmp);
        VipsImage* unp = nullptr;
        if (vips_unpremultiply(prem.ptr, &unp, nullptr) == 0) {
            g_object_unref(unp);
        } else {
            vips_error_clear();
        }
    } else {
        vips_error_clear();
    }

    if (vips_image_get_typeof(rgba, "icc-profile-data") != 0) {
        tmp = nullptr;
        if (vips_icc_transform(rgba, &tmp, "srgb", nullptr) == 0) {
            g_object_unref(tmp);
        } else {
            vips_error_clear();
        }
    }

    tmp = nullptr;
    if (vips_rot90(rgba, &tmp, nullptr) == 0) {
        g_object_unref(tmp);
    } else {
        vips_error_clear();
    }

    const double scale = (selector & 1U) ? 0.5 : 1.25;
    if (w * scale <= kMaxDim && h * scale <= kMaxDim) {
        tmp = nullptr;
        if (vips_resize(rgba, &tmp, scale, nullptr) == 0) {
            g_object_unref(tmp);
        } else {
            vips_error_clear();
        }
    }
}

void exerciseRoundtripSave(VipsImage* rgba, uint8_t saverByte, bool multiPageTiff) {
    const int w = vips_image_get_width(rgba);
    const int h = vips_image_get_height(rgba);
    if (w <= 0 || h <= 0 || w > kTransformMaxDim || h > kTransformMaxDim) return;

    const int saver = saverByte & 0x07;
    const int quality = 10 + ((saverByte >> 3) & 0x07) * 12;
    const int lossless = (saverByte & 0x40) ? 1 : 0;
    const int strip = (saverByte & 0x80) ? 1 : 0;

    void* out = nullptr;
    size_t outLen = 0;
    int rc = -1;
    switch (saver) {
        case 0:
            rc =
                vips_pngsave_buffer(rgba, &out, &outLen, "compression", 1, "strip", strip, nullptr);
            break;
        case 1:
            rc = vips_jpegsave_buffer(rgba, &out, &outLen, "Q", quality, "strip", strip, nullptr);
            break;
        case 2:
            rc = vips_webpsave_buffer(rgba, &out, &outLen, "Q", quality, "lossless", lossless,
                                      "effort", 0, "strip", strip, nullptr);
            break;
        case 3:
            if (multiPageTiff && h >= 2 && (h % 2) == 0) {
                rc = vips_tiffsave_buffer(rgba, &out, &outLen, "compression",
                                          VIPS_FOREIGN_TIFF_COMPRESSION_DEFLATE, "predictor",
                                          VIPS_FOREIGN_TIFF_PREDICTOR_HORIZONTAL, "page-height",
                                          h / 2, "strip", strip, nullptr);
            } else {
                rc = vips_tiffsave_buffer(rgba, &out, &outLen, "compression",
                                          (lossless ? VIPS_FOREIGN_TIFF_COMPRESSION_LZW
                                                    : VIPS_FOREIGN_TIFF_COMPRESSION_DEFLATE),
                                          "strip", strip, nullptr);
            }
            break;
        case 4:
            if (vips_type_find("VipsOperation", "heifsave_buffer") != 0) {
                rc = vips_heifsave_buffer(rgba, &out, &outLen, "Q", quality, "lossless", lossless,
                                          "effort", 0, "compression",
                                          VIPS_FOREIGN_HEIF_COMPRESSION_HEVC, nullptr);
            }
            break;
        case 5:
            if (vips_type_find("VipsOperation", "heifsave_buffer") != 0) {
                rc = vips_heifsave_buffer(rgba, &out, &outLen, "Q", quality, "lossless", lossless,
                                          "effort", 0, "compression",
                                          VIPS_FOREIGN_HEIF_COMPRESSION_AV1, nullptr);
            }
            break;
        case 6:
            if (vips_type_find("VipsOperation", "jxlsave_buffer") != 0) {
                rc = vips_jxlsave_buffer(rgba, &out, &outLen, "Q", quality, "lossless", lossless,
                                         "effort", 1, nullptr);
            }
            break;
        default:
            if (vips_type_find("VipsOperation", "jp2ksave_buffer") != 0) {
                rc = vips_jp2ksave_buffer(rgba, &out, &outLen, "Q", quality, nullptr);
            }
            break;
    }

    if (rc != 0 || !out) {
        if (out) g_free(out);
        vips_error_clear();
        return;
    }

    const auto* bytes = static_cast<const uint8_t*>(out);
    if (!hasExpectedMagic(saver, bytes, outLen)) {
        g_free(out);
        abort();
    }

    VipsImgGuard reopened(vips_image_new_from_buffer(out, outLen, "", nullptr));
    if (reopened) {
        const int rw = vips_image_get_width(reopened.ptr);
        const int rh = vips_image_get_height(reopened.ptr);
        if (rw <= 0 || rh <= 0) {
            g_free(out);
            abort();
        }
        if (saver == 0 || saver == 3) {
            const int expectedH =
                (saver == 3 && multiPageTiff && h >= 2 && (h % 2) == 0) ? h / 2 : h;
            if (rw != w || rh != expectedH) {
                g_free(out);
                abort();
            }
        }
    } else {
        vips_error_clear();
    }
    g_free(out);
}

void blockNonImageLoaders() {
    static constexpr const char* kBlocked[] = {
        "VipsForeignLoadCsv",     "VipsForeignLoadMatrix",    "VipsForeignLoadVips",
        "VipsForeignLoadAnalyze", "VipsForeignLoadRaw",       "VipsForeignLoadPpm",
        "VipsForeignLoadRad",     "VipsForeignLoadSvg",       "VipsForeignLoadPdf",
        "VipsForeignLoadMagick",  "VipsForeignLoadOpenslide",
    };
    for (const char* name : kBlocked) {
        vips_operation_block_set(name, TRUE);
    }
}

}  // namespace

extern "C" int LLVMFuzzerInitialize(int* argc, char*** argv) {
    const char* prog =
        (argc && *argc > 0 && argv && *argv && (*argv)[0]) ? (*argv)[0] : "vips-fuzz";
    if (VIPS_INIT(prog) != 0) {
        return 1;
    }
    vips_concurrency_set(1);
    vips_cache_set_max(0);
    vips_cache_set_max_mem(0);
    vips_cache_set_max_files(0);
    g_log_set_handler("VIPS", G_LOG_LEVEL_WARNING, silenceLog, nullptr);
    blockNonImageLoaders();
    return 0;
}

extern "C" int LLVMFuzzerTestOneInput(const uint8_t* data, size_t size) {
    if (size == 0 || size > kMaxInputSize) return 0;

    uint8_t loaderMode = 0;
    uint8_t failOnByte = 0;
    uint8_t flags = 0;
    uint8_t saverByte = 0;
    const uint8_t* payload = data;
    size_t payloadSize = size;

    if (size >= kHeaderSize && std::memcmp(data, "JPVF", 4) == 0) {
        loaderMode = data[4];
        failOnByte = data[5];
        flags = data[6];
        saverByte = data[7];
        payload = data + kHeaderSize;
        payloadSize = size - kHeaderSize;
        if (payloadSize == 0) return 0;
    } else {
        const auto hp = deriveHashPair(data, size);
        loaderMode = 0;
        failOnByte = static_cast<uint8_t>(hp.a & 0xFFU);
        flags = static_cast<uint8_t>((hp.a >> 8) & 0xFFU);
        saverByte = static_cast<uint8_t>(hp.b & 0xFFU);
    }

    const VipsAccess access = (flags & 0x01U) ? VIPS_ACCESS_RANDOM : VIPS_ACCESS_SEQUENTIAL;
    const VipsFailOn failOn = selectFailOn(failOnByte);
    const bool multiFrame = (flags & 0x02U) != 0;
    const bool doThumb = (flags & 0x04U) != 0;
    const bool doTransforms = (flags & 0x08U) != 0;
    const bool doSave = (flags & 0x10U) != 0;
    const bool doMultiTiff = (flags & 0x20U) != 0;

    VipsImgGuard img(loadBufferByMode(payload, payloadSize, loaderMode, access, failOn, 0, 1));
    if (img) {
        inspectMetadata(img.ptr);
        int interlaced = 0;
        if (vips_image_get_typeof(img.ptr, "interlaced") == G_TYPE_INT &&
            vips_image_get_int(img.ptr, "interlaced", &interlaced) == 0 && interlaced != 0) {
            if (validDims(img.ptr, kMaxDim, kMaxPixels)) {
                VipsImage* mem = vips_image_copy_memory(img.ptr);
                if (mem) {
                    img.reset(mem);
                } else {
                    vips_error_clear();
                }
            }
        }

        VipsImgGuard rgba = normalizeToRgba(img.ptr);
        if (rgba) {
            if (doTransforms) exerciseTransforms(rgba.ptr, failOnByte);
            if (doSave) exerciseRoundtripSave(rgba.ptr, saverByte, doMultiTiff);
        }

        if (multiFrame) {
            int nPages = 1;
            if (vips_image_get_typeof(img.ptr, "n-pages") == G_TYPE_INT) {
                (void)vips_image_get_int(img.ptr, "n-pages", &nPages);
            }
            if (nPages > 1) {
                const int limit = std::min(nPages, kMaxFrames);
                int64_t agg = 0;
                for (int i = 0; i < limit; ++i) {
                    VipsImgGuard pageImg(
                        loadBufferByMode(payload, payloadSize, loaderMode, access, failOn, i, 1));
                    if (!pageImg) break;
                    if (!validDims(pageImg.ptr, kMaxDim, kMaxPixels)) break;
                    const int64_t px = static_cast<int64_t>(vips_image_get_width(pageImg.ptr)) *
                                       static_cast<int64_t>(vips_image_get_height(pageImg.ptr));
                    if (px > kMaxAggPixels - agg) break;
                    agg += px;
                    (void)normalizeToRgba(pageImg.ptr);
                }
            }
        }
    }

    if (doThumb) {
        // Bound header dimensions before calling vips_thumbnail_buffer: formats
        // without shrink-on-load (for example GIF) otherwise allocate the full
        // declared canvas inside thumbnailing.
        VipsImgGuard thumbProbe(
            (loaderMode == 0 && img)
                ? static_cast<VipsImage*>(g_object_ref(img.ptr))
                : loadBufferByMode(payload, payloadSize, 0, VIPS_ACCESS_SEQUENTIAL, failOn, 0, 1));
        if (thumbProbe && validDims(thumbProbe.ptr, kMaxDim, kMaxPixels)) {
            const int reqW = 8 + (saverByte % 121);
            const int reqH = 8 + (failOnByte % 121);
            const auto crop = static_cast<VipsInteresting>(flags % 6);
            const auto szMode = static_cast<VipsSize>((flags >> 2) & 0x03U);
            VipsImage* thumb = nullptr;
            if (vips_thumbnail_buffer(const_cast<void*>(static_cast<const void*>(payload)),
                                      payloadSize, &thumb, reqW, "height", reqH, "crop", crop,
                                      "size", szMode, "fail-on", failOn, nullptr) == 0 &&
                thumb != nullptr) {
                VipsImgGuard tg(thumb);
                const int tw = vips_image_get_width(tg.ptr);
                const int th = vips_image_get_height(tg.ptr);
                if (tw <= 0 || th <= 0) abort();
                if (szMode == VIPS_SIZE_DOWN && crop == VIPS_INTERESTING_NONE &&
                    (tw > reqW || th > reqH)) {
                    abort();
                }
                if (validDims(tg.ptr, kMaxDim, kMaxPixels)) {
                    (void)normalizeToRgba(tg.ptr);
                }
            } else {
                vips_error_clear();
            }
        } else {
            vips_error_clear();
        }
    }

    vips_error_clear();
    return 0;
}

extern "C" size_t LLVMFuzzerCustomMutator(uint8_t* Data, size_t Size, size_t MaxSize,
                                          unsigned int Seed) {
    if (MaxSize < kHeaderSize + 1) return LLVMFuzzerMutate(Data, Size, MaxSize);

    const bool hasHeader = (Size >= kHeaderSize && std::memcmp(Data, "JPVF", 4) == 0);
    const unsigned int roll = Seed % 100U;
    size_t newSize = 0;

    if (hasHeader && roll < 90U) {
        if (roll < 20U) {
            Data[4] = static_cast<uint8_t>((Seed >> 8) % 9U);
            Data[5] = static_cast<uint8_t>(Seed >> 16);
            Data[6] = static_cast<uint8_t>((Seed >> 20) | 0x04U);
            Data[7] = static_cast<uint8_t>(Seed >> 24);
        }
        const size_t bodySize = Size - kHeaderSize;
        const size_t bodyMax = MaxSize - kHeaderSize;
        const size_t newBody = LLVMFuzzerMutate(Data + kHeaderSize, bodySize, bodyMax);
        newSize = kHeaderSize + newBody;
    } else if (!hasHeader && roll >= 90U && Size + kHeaderSize <= MaxSize) {
        std::memmove(Data + kHeaderSize, Data, Size);
        std::memcpy(Data, "JPVF", 4);
        Data[4] = static_cast<uint8_t>((Seed >> 8) % 9U);
        Data[5] = static_cast<uint8_t>(Seed >> 16);
        Data[6] = static_cast<uint8_t>((Seed >> 20) | 0x1EU);
        Data[7] = static_cast<uint8_t>(Seed >> 24);
        newSize = kHeaderSize + Size;
    } else if (hasHeader && roll >= 90U) {
        const size_t bodySize = Size - kHeaderSize;
        std::memmove(Data, Data + kHeaderSize, bodySize);
        newSize = LLVMFuzzerMutate(Data, bodySize, MaxSize);
    } else {
        newSize = LLVMFuzzerMutate(Data, Size, MaxSize);
    }

    const bool outHasHeader = (newSize >= kHeaderSize && std::memcmp(Data, "JPVF", 4) == 0);
    uint8_t* body = outHasHeader ? (Data + kHeaderSize) : Data;
    const size_t bodyLen = outHasHeader ? (newSize - kHeaderSize) : newSize;
    if ((Seed & 0xFFU) < 204U) {
        repairPngCrcs(body, bodyLen);
        repairRiffWebpSize(body, bodyLen);
    }
    return newSize;
}

extern "C" size_t LLVMFuzzerCustomCrossOver(const uint8_t* Data1, size_t Size1,
                                            const uint8_t* Data2, size_t Size2, uint8_t* Out,
                                            size_t MaxOutSize, unsigned int Seed) {
    if (MaxOutSize == 0) return 0;
    const bool h1 = (Size1 >= kHeaderSize && std::memcmp(Data1, "JPVF", 4) == 0);
    const bool h2 = (Size2 >= kHeaderSize && std::memcmp(Data2, "JPVF", 4) == 0);
    const uint8_t* b1 = h1 ? (Data1 + kHeaderSize) : Data1;
    const size_t l1 = h1 ? (Size1 - kHeaderSize) : Size1;
    const uint8_t* b2 = h2 ? (Data2 + kHeaderSize) : Data2;
    const size_t l2 = h2 ? (Size2 - kHeaderSize) : Size2;
    if (l1 == 0 && l2 == 0) return 0;

    size_t off = 0;
    if ((h1 || h2) && MaxOutSize > kHeaderSize) {
        std::memcpy(Out, h1 ? Data1 : Data2, kHeaderSize);
        off = kHeaderSize;
    }
    const size_t avail = MaxOutSize - off;
    if (l1 == 0) {
        const size_t n = std::min(l2, avail);
        std::memcpy(Out + off, b2, n);
        return off + n;
    }
    if (l2 == 0) {
        const size_t n = std::min(l1, avail);
        std::memcpy(Out + off, b1, n);
        return off + n;
    }
    const size_t cut1 = std::min(avail, 1 + (static_cast<size_t>(Seed) % l1));
    const size_t tailOff = (static_cast<size_t>(Seed >> 16) % l2);
    const size_t cut2 = std::min(avail - cut1, l2 - tailOff);
    std::memcpy(Out + off, b1, cut1);
    if (cut2 > 0) std::memcpy(Out + off + cut1, b2 + tailOff, cut2);
    const size_t total = off + cut1 + cut2;
    if ((Seed & 0xFFU) < 204U) {
        repairPngCrcs(Out + off, total - off);
        repairRiffWebpSize(Out + off, total - off);
    }
    return total;
}
