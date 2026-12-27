// jpdfium_lcms.cpp - ICC color profile validation and replacement via lcms2.
//
// Opt-in: requires JPDFIUM_HAS_LCMS2 at build time.
// Validates /ICCBased profile streams and generates standard replacements.

#include <array>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <limits>
#include <memory>
#include <string>
#include <string_view>

#include "jpdfium.h"
#include "jpdfium_json.h"

namespace {

char* dupCString(std::string_view text) {
    char* out = static_cast<char*>(std::malloc(text.size() + 1));
    if (!out) return nullptr;
    if (!text.empty()) std::memcpy(out, text.data(), text.size());
    out[text.size()] = '\0';
    return out;
}

}  // namespace

#ifdef JPDFIUM_HAS_LCMS2

#include <lcms2.h>

// Suppress lcms2 stderr noise
static void lcms_error_handler(cmsContext, cmsUInt32Number, const char*) {}

namespace {

struct CmsProfileDeleter {
    void operator()(void* profile) const noexcept {
        if (profile) cmsCloseProfile(profile);
    }
};

struct CmsTransformDeleter {
    void operator()(void* transform) const noexcept {
        if (transform) cmsDeleteTransform(transform);
    }
};

struct CmsToneCurveDeleter {
    void operator()(cmsToneCurve* curve) const noexcept {
        if (curve) cmsFreeToneCurve(curve);
    }
};

using UniqueCmsProfile = std::unique_ptr<void, CmsProfileDeleter>;
using UniqueCmsTransform = std::unique_ptr<void, CmsTransformDeleter>;
using UniqueCmsToneCurve = std::unique_ptr<cmsToneCurve, CmsToneCurveDeleter>;

}  // namespace

extern "C" {

JPDFIUM_EXPORT int32_t jpdfium_validate_icc_profile(const uint8_t* profileData, int64_t profileLen,
                                                    int32_t expectedComponents, char** resultJson) {
    try {
        if (!profileData || profileLen <= 0 || !resultJson) return JPDFIUM_ERR_INVALID;
        if (static_cast<uint64_t>(profileLen) > std::numeric_limits<cmsUInt32Number>::max()) {
            return JPDFIUM_ERR_INVALID;
        }

        cmsSetLogErrorHandler(lcms_error_handler);

        UniqueCmsProfile hProfile(
            cmsOpenProfileFromMem(profileData, static_cast<cmsUInt32Number>(profileLen)));

        if (!hProfile) {
            *resultJson = dupCString(
                "{\"status\":\"corrupt\",\"colorspace\":\"unknown\","
                "\"components\":0,\"expected_components\":0,"
                "\"description\":\"Failed to parse ICC profile\"}");
            return *resultJson ? -1 : JPDFIUM_ERR_NATIVE;
        }

        cmsColorSpaceSignature cs = cmsGetColorSpace(hProfile.get());
        int actualComponents = static_cast<int>(cmsChannelsOfColorSpace(cs));

        const char* csName = "Other";
        switch (cs) {
            case cmsSigRgbData:
                csName = "RGB";
                break;
            case cmsSigCmykData:
                csName = "CMYK";
                break;
            case cmsSigGrayData:
                csName = "Gray";
                break;
            case cmsSigLabData:
                csName = "Lab";
                break;
            default:
                break;
        }

        std::array<char, 256> descBuf{};
        cmsGetProfileInfoASCII(hProfile.get(), cmsInfoDescription, "en", "US", descBuf.data(),
                               static_cast<cmsUInt32Number>(descBuf.size()));
        std::string_view descView(descBuf.data());

        int status = 0;
        const char* statusStr = "valid";

        // Check /N mismatch
        if (actualComponents != expectedComponents) {
            status = 1;
            statusStr = "fixable";
        }

        // Create a test transform to verify the profile is functional
        if (status == 0) {
            UniqueCmsProfile hSRGB(cmsCreate_sRGBProfile());
            if (!hSRGB) {
                status = -1;
                statusStr = "corrupt";
                descView = "Profile parses but transform creation fails";
            } else {
                cmsUInt32Number inFmt = (actualComponents == 3)   ? TYPE_RGB_8
                                        : (actualComponents == 4) ? TYPE_CMYK_8
                                        : (actualComponents == 1) ? TYPE_GRAY_8
                                                                  : TYPE_RGB_8;

                UniqueCmsTransform hTransform(cmsCreateTransform(hProfile.get(), inFmt, hSRGB.get(),
                                                                 TYPE_RGB_8, INTENT_PERCEPTUAL,
                                                                 cmsFLAGS_NOOPTIMIZE));

                if (!hTransform) {
                    status = -1;
                    statusStr = "corrupt";
                    descView = "Profile parses but transform creation fails";
                }
            }
        }

        std::string out;
        out.reserve(128 + descView.size());
        out += "{\"status\":\"";
        out += statusStr;
        out += "\",\"colorspace\":\"";
        out += csName;
        out += "\",\"components\":";
        out += std::to_string(actualComponents);
        out += ",\"expected_components\":";
        out += std::to_string(expectedComponents);
        out += ",\"description\":\"";
        out += jpdfium_json::escape(descView);
        out += "\"}";

        // Report the allocation failure instead of handing back a null pointer
        // with a success-looking status.
        char* json = dupCString(out);
        if (!json) {
            return JPDFIUM_ERR_NATIVE;
        }
        *resultJson = json;
        return status;

    } catch (...) {
        return JPDFIUM_ERR_NATIVE;
    }
}

JPDFIUM_EXPORT int32_t jpdfium_generate_replacement_icc(int32_t numComponents,
                                                        uint8_t** profileOutput,
                                                        int64_t* profileLen) {
    try {
        if (!profileOutput || !profileLen) return JPDFIUM_ERR_INVALID;

        cmsSetLogErrorHandler(lcms_error_handler);
        UniqueCmsProfile hProfile;

        switch (numComponents) {
            case 1: {
                UniqueCmsToneCurve gamma22(cmsBuildGamma(nullptr, 2.2));
                if (gamma22) hProfile.reset(cmsCreateGrayProfile(cmsD50_xyY(), gamma22.get()));
                break;
            }
            case 3:
                hProfile.reset(cmsCreate_sRGBProfile());
                break;
            case 4:
                // Minimal synthetic synthetic Lab-CMYK profile as placeholder
                hProfile.reset(cmsCreateLab4Profile(nullptr));
                break;
            default:
                return JPDFIUM_ERR_INVALID;
        }

        if (!hProfile) return JPDFIUM_ERR_INVALID;

        cmsUInt32Number len = 0;
        if (!cmsSaveProfileToMem(hProfile.get(), nullptr, &len) || len == 0) {
            return JPDFIUM_ERR_NATIVE;
        }
        auto* bytes = static_cast<uint8_t*>(std::malloc(len));
        if (!bytes) {
            return JPDFIUM_ERR_NATIVE;
        }
        *profileOutput = bytes;
        if (!cmsSaveProfileToMem(hProfile.get(), bytes, &len) || len == 0) {
            std::free(bytes);
            *profileOutput = nullptr;
            return JPDFIUM_ERR_NATIVE;
        }
        *profileLen = static_cast<int64_t>(len);

        return JPDFIUM_OK;

    } catch (...) {
        return JPDFIUM_ERR_NATIVE;
    }
}

}  // extern "C"

#else  // !JPDFIUM_HAS_LCMS2

extern "C" {

JPDFIUM_EXPORT int32_t jpdfium_validate_icc_profile(const uint8_t*, int64_t, int32_t,
                                                    char** resultJson) {
    if (resultJson) {
        *resultJson = dupCString("{\"status\":\"unavailable\"}");
        if (!*resultJson) return JPDFIUM_ERR_NATIVE;
    }
    return JPDFIUM_ERR_NATIVE;
}

JPDFIUM_EXPORT int32_t jpdfium_generate_replacement_icc(int32_t, uint8_t**, int64_t*) {
    return JPDFIUM_ERR_NATIVE;
}

}  // extern "C"

#endif  // JPDFIUM_HAS_LCMS2
