// jpdfium_openjpeg.cpp - JPEG2000 stream validation and partial recovery.
//
// Opt-in: requires JPDFIUM_HAS_OPENJPEG at build time.
// Validates /JPXDecode streams with non-strict mode for partial bitstream
// recovery, and can re-encode partially decoded images as raw pixels.

#include <cstdlib>
#include <cstring>
#include <limits>
#include <memory>
#include <sstream>
#include <string>

#include "jpdfium.h"

#ifdef JPDFIUM_HAS_OPENJPEG

#include <openjpeg.h>

struct OpjImageDeleter {
    void operator()(opj_image_t* p) const noexcept {
        if (p) opj_image_destroy(p);
    }
};
struct OpjStreamDeleter {
    void operator()(opj_stream_t* p) const noexcept {
        if (p) opj_stream_destroy(p);
    }
};
struct OpjCodecDeleter {
    void operator()(opj_codec_t* p) const noexcept {
        if (p) opj_destroy_codec(p);
    }
};
using UniqueOpjImage = std::unique_ptr<opj_image_t, OpjImageDeleter>;
using UniqueOpjStream = std::unique_ptr<opj_stream_t, OpjStreamDeleter>;
using UniqueOpjCodec = std::unique_ptr<opj_codec_t, OpjCodecDeleter>;

// Memory-backed stream for reading from byte buffer
struct MemStream {
    const uint8_t* data;
    size_t len;
    size_t pos;
};

static OPJ_SIZE_T mem_read(void* buf, OPJ_SIZE_T bytes, void* userData) {
    auto* ms = static_cast<MemStream*>(userData);
    if (ms->pos >= ms->len) return static_cast<OPJ_SIZE_T>(-1);
    const size_t remaining = ms->len - ms->pos;
    const size_t toRead = bytes < remaining ? bytes : remaining;
    memcpy(buf, ms->data + ms->pos, toRead);
    ms->pos += toRead;
    return static_cast<OPJ_SIZE_T>(toRead);
}

static OPJ_OFF_T mem_skip(OPJ_OFF_T bytes, void* userData) {
    auto* ms = static_cast<MemStream*>(userData);
    if (bytes < 0) {
        // Negating INT64_MIN is UB; compare via an unsigned magnitude.
        const uint64_t magnitude = static_cast<uint64_t>(-(bytes + 1)) + static_cast<uint64_t>(1);
        if (static_cast<uint64_t>(ms->pos) <= magnitude)
            ms->pos = 0;
        else
            ms->pos -= static_cast<size_t>(magnitude);
    } else {
        const uint64_t requested = static_cast<uint64_t>(bytes);
        const uint64_t available = static_cast<uint64_t>(ms->len - ms->pos);
        ms->pos +=
            requested > available ? static_cast<size_t>(available) : static_cast<size_t>(requested);
    }
    return bytes;
}

static OPJ_BOOL mem_seek(OPJ_OFF_T bytes, void* userData) {
    auto* ms = static_cast<MemStream*>(userData);
    if (bytes < 0 || static_cast<size_t>(bytes) > ms->len) return OPJ_FALSE;
    ms->pos = static_cast<size_t>(bytes);
    return OPJ_TRUE;
}

// Error capture
struct ErrorCtx {
    std::string msg;
    int count = 0;
};

static void opj_error_cb(const char* msg, void* data) {
    auto* ctx = static_cast<ErrorCtx*>(data);
    if (msg && ctx->msg.empty()) ctx->msg = msg;
    ctx->count++;
}
static void opj_warn_cb(const char*, void*) {}
static void opj_info_cb(const char*, void*) {}

static std::string json_escape_opj(const std::string& s) {
    std::string out;
    out.reserve(s.size());
    for (char c : s) {
        if (c == '"' || c == '\\') out += '\\';
        if (c == '\n') {
            out += "\\n";
            continue;
        }
        if (c == '\r') continue;
        out += c;
    }
    return out;
}

// Try to decode with a specific codec type
static opj_image_t* try_decode(const uint8_t* data, size_t len, OPJ_CODEC_FORMAT fmt,
                               ErrorCtx& errCtx) {
    MemStream ms = {data, len, 0};

    UniqueOpjStream stream(opj_stream_create(len, OPJ_TRUE));
    if (!stream) return nullptr;

    opj_stream_set_user_data(stream.get(), &ms, nullptr);
    opj_stream_set_user_data_length(stream.get(), len);
    opj_stream_set_read_function(stream.get(), mem_read);
    opj_stream_set_seek_function(stream.get(), mem_seek);
    opj_stream_set_skip_function(stream.get(), mem_skip);

    UniqueOpjCodec codec(opj_create_decompress(fmt));
    if (!codec) return nullptr;

    opj_set_error_handler(codec.get(), opj_error_cb, &errCtx);
    opj_set_warning_handler(codec.get(), opj_warn_cb, nullptr);
    opj_set_info_handler(codec.get(), opj_info_cb, nullptr);

    // Non-strict mode for partial bitstream recovery
    opj_decoder_set_strict_mode(codec.get(), OPJ_FALSE);

    opj_dparameters_t params;
    opj_set_default_decoder_parameters(&params);
    opj_setup_decoder(codec.get(), &params);

    opj_image_t* image = nullptr;
    if (!opj_read_header(stream.get(), codec.get(), &image)) {
        if (image) opj_image_destroy(image);
        return nullptr;
    }

    if (!opj_decode(codec.get(), stream.get(), image)) {
        // Partial - image may have partial data
        // Still return the image for inspection
    }

    return image;
}

extern "C" {

JPDFIUM_EXPORT int32_t jpdfium_validate_jpx_stream(const uint8_t* jpxData, int64_t jpxLen,
                                                   char** resultJson) {
    try {
        if (!jpxData || jpxLen <= 0 || !resultJson) return JPDFIUM_ERR_INVALID;

        ErrorCtx errCtx;
        size_t len = static_cast<size_t>(jpxLen);

        // Try JP2 box format first, then raw J2K codestream
        // Own the decoded image the moment it exists: for large JPX input it is
        // large, and every exit below (including a throw while building the JSON)
        // must release it.
        UniqueOpjImage image(try_decode(jpxData, len, OPJ_CODEC_JP2, errCtx));
        if (!image) {
            errCtx = {};
            image.reset(try_decode(jpxData, len, OPJ_CODEC_J2K, errCtx));
        }

        if (!image) {
            std::ostringstream os;
            os << "{\"status\":\"unreadable\",\"width\":0,\"height\":0,\"components\":0,"
               << "\"error\":\"" << json_escape_opj(errCtx.msg) << "\"}";
            *resultJson = strdup(os.str().c_str());
            if (!*resultJson) return JPDFIUM_ERR_NATIVE;
            return -1;
        }

        const int64_t w64 = static_cast<int64_t>(image->x1) - static_cast<int64_t>(image->x0);
        const int64_t h64 = static_cast<int64_t>(image->y1) - static_cast<int64_t>(image->y0);
        const bool dimsOk = w64 >= 0 && h64 >= 0 && w64 <= std::numeric_limits<int>::max() &&
                            h64 <= std::numeric_limits<int>::max();
        const int w = dimsOk ? static_cast<int>(w64) : 0;
        const int h = dimsOk ? static_cast<int>(h64) : 0;
        const int comps = dimsOk ? static_cast<int>(image->numcomps) : 0;

        const char* status = (errCtx.count > 0) ? "partial" : "valid";
        int rc = (errCtx.count > 0) ? 1 : 0;

        std::ostringstream os;
        os << "{\"status\":\"" << status << "\",\"width\":" << w << ",\"height\":" << h
           << ",\"components\":" << comps << ",\"error\":\"" << json_escape_opj(errCtx.msg)
           << "\"}";

        *resultJson = strdup(os.str().c_str());
        if (!*resultJson) return JPDFIUM_ERR_NATIVE;
        return rc;

    } catch (...) {
        return JPDFIUM_ERR_NATIVE;
    }
}

JPDFIUM_EXPORT int32_t jpdfium_jpx_to_raw(const uint8_t* jpxData, int64_t jpxLen,
                                          uint8_t** rawPixels, int64_t* rawLen, int32_t* width,
                                          int32_t* height, int32_t* components) {
    try {
        if (!jpxData || jpxLen <= 0 || !rawPixels || !rawLen || !width || !height || !components)
            return JPDFIUM_ERR_INVALID;

        ErrorCtx errCtx;
        size_t len = static_cast<size_t>(jpxLen);

        UniqueOpjImage image(try_decode(jpxData, len, OPJ_CODEC_JP2, errCtx));
        if (!image) {
            errCtx = {};
            image.reset(try_decode(jpxData, len, OPJ_CODEC_J2K, errCtx));
        }

        if (!image) return JPDFIUM_ERR_INVALID;

        const int64_t w64 = static_cast<int64_t>(image->x1) - static_cast<int64_t>(image->x0);
        const int64_t h64 = static_cast<int64_t>(image->y1) - static_cast<int64_t>(image->y0);
        const int64_t c64 = static_cast<int64_t>(image->numcomps);
        if (w64 <= 0 || h64 <= 0 || c64 <= 0 || w64 > INT32_MAX || h64 > INT32_MAX ||
            c64 > INT32_MAX) {
            return JPDFIUM_ERR_INVALID;
        }
        *width = static_cast<int32_t>(w64);
        *height = static_cast<int32_t>(h64);
        *components = static_cast<int32_t>(c64);

        // Overflow-checked allocation: width * height * components must fit in
        // both the pixel loop index arithmetic (size_t) and the malloc size_t.
        const uint64_t uw = static_cast<uint64_t>(*width);
        const uint64_t uh = static_cast<uint64_t>(*height);
        const uint64_t uc = static_cast<uint64_t>(*components);
        if (uw > static_cast<uint64_t>(SIZE_MAX) / uh) return JPDFIUM_ERR_INVALID;
        const uint64_t pixelPositions = uw * uh;
        if (uc > static_cast<uint64_t>(SIZE_MAX) / pixelPositions) return JPDFIUM_ERR_INVALID;
        const uint64_t pixelCount = pixelPositions * uc;
        if (pixelCount > static_cast<uint64_t>(INT32_MAX)) return JPDFIUM_ERR_INVALID;
        *rawPixels = static_cast<uint8_t*>(malloc(static_cast<size_t>(pixelCount)));
        if (!*rawPixels) return JPDFIUM_ERR_NATIVE;

        // Interleave component planes into contiguous pixel buffer
        for (int y = 0; y < *height; y++) {
            for (int x = 0; x < *width; x++) {
                const size_t pixelIndex =
                    static_cast<size_t>(y) * static_cast<size_t>(*width) + static_cast<size_t>(x);
                for (int c = 0; c < *components; c++) {
                    int val = image->comps[c].data[pixelIndex];
                    // Clamp to 8-bit
                    if (val < 0) val = 0;
                    if (val > 255) val = 255;
                    (*rawPixels)[pixelIndex * static_cast<size_t>(*components) +
                                 static_cast<size_t>(c)] = static_cast<uint8_t>(val);
                }
            }
        }

        *rawLen = static_cast<int64_t>(pixelCount);
        return JPDFIUM_OK;

    } catch (...) {
        return JPDFIUM_ERR_NATIVE;
    }
}

}  // extern "C"

#else  // !JPDFIUM_HAS_OPENJPEG

extern "C" {

JPDFIUM_EXPORT int32_t jpdfium_validate_jpx_stream(const uint8_t*, int64_t, char** resultJson) {
    if (resultJson) *resultJson = strdup("{\"status\":\"unavailable\"}");
    return JPDFIUM_ERR_NATIVE;
}

JPDFIUM_EXPORT int32_t jpdfium_jpx_to_raw(const uint8_t*, int64_t, uint8_t**, int64_t*, int32_t*,
                                          int32_t*, int32_t*) {
    return JPDFIUM_ERR_NATIVE;
}

}  // extern "C"

#endif  // JPDFIUM_HAS_OPENJPEG
