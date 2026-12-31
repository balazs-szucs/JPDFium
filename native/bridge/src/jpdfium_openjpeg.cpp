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
#include "jpdfium_json.h"

#ifdef JPDFIUM_HAS_OPENJPEG

#include <openjpeg.h>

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
    const size_t toRead = bytes > remaining ? remaining : static_cast<size_t>(bytes);
    memcpy(buf, ms->data + ms->pos, toRead);
    ms->pos += toRead;
    return static_cast<OPJ_SIZE_T>(toRead);
}

static OPJ_OFF_T mem_skip(OPJ_OFF_T bytes, void* userData) {
    auto* ms = static_cast<MemStream*>(userData);
    if (bytes < 0) {
        const uint64_t back = static_cast<uint64_t>(-(bytes + 1)) + 1;
        if (ms->pos < back)
            ms->pos = 0;
        else
            ms->pos -= static_cast<size_t>(back);
    } else {
        const uint64_t forward = static_cast<uint64_t>(bytes);
        const size_t remaining = ms->len - ms->pos;
        ms->pos += forward > remaining ? remaining : static_cast<size_t>(forward);
    }
    return static_cast<OPJ_OFF_T>(bytes);
}

static OPJ_BOOL mem_seek(OPJ_OFF_T bytes, void* userData) {
    auto* ms = static_cast<MemStream*>(userData);
    if (bytes < 0 || static_cast<size_t>(bytes) > ms->len) return OPJ_FALSE;
    ms->pos = static_cast<size_t>(bytes);
    return OPJ_TRUE;
}

struct OpjImageDeleter {
    void operator()(opj_image_t* image) const noexcept {
        if (image) opj_image_destroy(image);
    }
};
using UniqueOpjImage = std::unique_ptr<opj_image_t, OpjImageDeleter>;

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
    return jpdfium_json::escape(s);
}

// Try to decode with a specific codec type
static opj_image_t* try_decode(const uint8_t* data, size_t len, OPJ_CODEC_FORMAT fmt,
                               ErrorCtx& errCtx) {
    MemStream ms = {data, len, 0};

    opj_stream_t* stream = opj_stream_create(len, OPJ_TRUE);
    if (!stream) return nullptr;

    opj_stream_set_user_data(stream, &ms, nullptr);
    opj_stream_set_user_data_length(stream, len);
    opj_stream_set_read_function(stream, mem_read);
    opj_stream_set_seek_function(stream, mem_seek);
    opj_stream_set_skip_function(stream, mem_skip);

    opj_codec_t* codec = opj_create_decompress(fmt);
    if (!codec) {
        opj_stream_destroy(stream);
        return nullptr;
    }

    opj_set_error_handler(codec, opj_error_cb, &errCtx);
    opj_set_warning_handler(codec, opj_warn_cb, nullptr);
    opj_set_info_handler(codec, opj_info_cb, nullptr);

    // Non-strict mode for partial bitstream recovery
    opj_decoder_set_strict_mode(codec, OPJ_FALSE);

    opj_dparameters_t params;
    opj_set_default_decoder_parameters(&params);
    opj_setup_decoder(codec, &params);

    opj_image_t* image = nullptr;
    if (!opj_read_header(stream, codec, &image)) {
        opj_destroy_codec(codec);
        opj_stream_destroy(stream);
        return nullptr;
    }

    if (!opj_decode(codec, stream, image)) {
        // Partial - image may have partial data
        // Still return the image for inspection
    }

    opj_destroy_codec(codec);
    opj_stream_destroy(stream);
    return image;
}

extern "C" {

JPDFIUM_EXPORT int32_t jpdfium_validate_jpx_stream(const uint8_t* jpxData, int64_t jpxLen,
                                                   char** resultJson) {
    try {
        if (resultJson) *resultJson = nullptr;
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

        const int64_t w64 = static_cast<int64_t>(image->x1) - image->x0;
        const int64_t h64 = static_cast<int64_t>(image->y1) - image->y0;
        const int64_t comps64 = static_cast<int64_t>(image->numcomps);
        if (w64 < 0 || h64 < 0 || comps64 < 0 || w64 > std::numeric_limits<int32_t>::max() ||
            h64 > std::numeric_limits<int32_t>::max() ||
            comps64 > std::numeric_limits<int32_t>::max()) {
            return -1;
        }
        int w = static_cast<int>(w64);
        int h = static_cast<int>(h64);
        int comps = static_cast<int>(comps64);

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
    if (rawPixels) *rawPixels = nullptr;
    if (rawLen) *rawLen = 0;
    if (width) *width = 0;
    if (height) *height = 0;
    if (components) *components = 0;
    try {
        if (!jpxData || jpxLen <= 0 || !rawPixels || !rawLen || !width || !height || !components)
            return JPDFIUM_ERR_INVALID;

        ErrorCtx errCtx;
        size_t len = static_cast<size_t>(jpxLen);

        opj_image_t* image = try_decode(jpxData, len, OPJ_CODEC_JP2, errCtx);
        if (!image) {
            errCtx = {};
            image = try_decode(jpxData, len, OPJ_CODEC_J2K, errCtx);
        }

        if (!image) return JPDFIUM_ERR_INVALID;

        const int64_t width64 = static_cast<int64_t>(image->x1) - image->x0;
        const int64_t height64 = static_cast<int64_t>(image->y1) - image->y0;
        const int64_t components64 = static_cast<int64_t>(image->numcomps);
        if (width64 <= 0 || height64 <= 0 || components64 <= 0 ||
            width64 > std::numeric_limits<int32_t>::max() ||
            height64 > std::numeric_limits<int32_t>::max() ||
            components64 > std::numeric_limits<int32_t>::max() || !image->comps) {
            opj_image_destroy(image);
            return JPDFIUM_ERR_INVALID;
        }

        const uint64_t w = static_cast<uint64_t>(width64);
        const uint64_t h = static_cast<uint64_t>(height64);
        const uint64_t cCount = static_cast<uint64_t>(components64);
        if (w > static_cast<uint64_t>(INT32_MAX) / h) {
            opj_image_destroy(image);
            return JPDFIUM_ERR_INVALID;
        }
        const uint64_t pixels = w * h;
        if (pixels > static_cast<uint64_t>(INT32_MAX) / cCount) {
            opj_image_destroy(image);
            return JPDFIUM_ERR_INVALID;
        }
        const uint64_t byteCount = pixels * cCount;
        for (uint64_t c = 0; c < cCount; ++c) {
            const opj_image_comp_t& comp = image->comps[c];
            if (!comp.data || comp.w <= 0 || comp.h <= 0) {
                opj_image_destroy(image);
                return JPDFIUM_ERR_INVALID;
            }
        }

        uint8_t* out = static_cast<uint8_t*>(malloc(static_cast<size_t>(byteCount)));
        if (!out) {
            opj_image_destroy(image);
            return JPDFIUM_ERR_NATIVE;
        }

        // Interleave component planes into a contiguous pixel buffer. Component
        // planes may be subsampled independently, so index each plane using its
        // own dimensions rather than assuming width x height.
        for (uint64_t y = 0; y < h; ++y) {
            for (uint64_t x = 0; x < w; ++x) {
                for (uint64_t c = 0; c < cCount; ++c) {
                    const opj_image_comp_t& comp = image->comps[c];
                    const uint64_t sx = x * static_cast<uint64_t>(comp.w) / w;
                    const uint64_t sy = y * static_cast<uint64_t>(comp.h) / h;
                    int val = comp.data[sy * static_cast<uint64_t>(comp.w) + sx];
                    if (val < 0) val = 0;
                    if (val > 255) val = 255;
                    out[(y * w + x) * cCount + c] = static_cast<uint8_t>(val);
                }
            }
        }

        *width = static_cast<int32_t>(width64);
        *height = static_cast<int32_t>(height64);
        *components = static_cast<int32_t>(components64);
        *rawPixels = out;
        *rawLen = static_cast<int64_t>(byteCount);
        opj_image_destroy(image);
        return JPDFIUM_OK;

    } catch (...) {
        return JPDFIUM_ERR_NATIVE;
    }
}

}  // extern "C"

#else  // !JPDFIUM_HAS_OPENJPEG

extern "C" {

JPDFIUM_EXPORT int32_t jpdfium_validate_jpx_stream(const uint8_t*, int64_t, char** resultJson) {
    if (!resultJson) return JPDFIUM_ERR_INVALID;
    *resultJson = strdup("{\"status\":\"unavailable\"}");
    return *resultJson ? JPDFIUM_ERR_NATIVE : JPDFIUM_ERR_ALLOC;
}

JPDFIUM_EXPORT int32_t jpdfium_jpx_to_raw(const uint8_t*, int64_t, uint8_t** rawPixels,
                                          int64_t* rawLen, int32_t* width, int32_t* height,
                                          int32_t* components) {
    if (rawPixels) *rawPixels = nullptr;
    if (rawLen) *rawLen = 0;
    if (width) *width = 0;
    if (height) *height = 0;
    if (components) *components = 0;
    return JPDFIUM_ERR_NATIVE;
}

}  // extern "C"

#endif  // JPDFIUM_HAS_OPENJPEG
