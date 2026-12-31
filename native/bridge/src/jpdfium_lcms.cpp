// jpdfium_lcms.cpp - ICC color profile validation and replacement via lcms2.
//
// Opt-in: requires JPDFIUM_HAS_LCMS2 at build time.
// Validates /ICCBased profile streams and generates standard replacements.

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <limits>
#include <sstream>
#include <string>
#include <vector>

#include "jpdfium.h"
#include "jpdfium_json.h"

#ifdef JPDFIUM_HAS_LCMS2

#include <lcms2.h>

// Suppress lcms2 stderr noise
static void lcms_error_handler(cmsContext, cmsUInt32Number, const char*) {}

// Build a small, valid CMYK output-class profile whose A2B0 CLUT maps naive
// CMYK emulation to Lab. A Lab profile was previously returned for the
// 4-component case, so validation reported 3 channels for a CMYK request.
static cmsHPROFILE createCmykReplacementProfile() {
    constexpr int kGrid = 5;
    constexpr size_t kNodes = static_cast<size_t>(kGrid) * kGrid * kGrid * kGrid;
    cmsUInt16Number table[kNodes * 3];

    cmsHPROFILE srgb = cmsCreate_sRGBProfile();
    cmsHPROFILE lab = cmsCreateLab4Profile(nullptr);
    if (!srgb || !lab) {
        if (srgb) cmsCloseProfile(srgb);
        if (lab) cmsCloseProfile(lab);
        return nullptr;
    }
    cmsHTRANSFORM toLab = cmsCreateTransform(srgb, TYPE_RGB_DBL, lab, TYPE_Lab_DBL,
                                             INTENT_PERCEPTUAL, cmsFLAGS_NOOPTIMIZE);
    if (!toLab) {
        cmsCloseProfile(srgb);
        cmsCloseProfile(lab);
        return nullptr;
    }

    size_t idx = 0;
    // CLUT layout varies the last input channel fastest.
    for (int ci = 0; ci < kGrid; ++ci) {
        for (int mi = 0; mi < kGrid; ++mi) {
            for (int yi = 0; yi < kGrid; ++yi) {
                for (int ki = 0; ki < kGrid; ++ki) {
                    const double c = static_cast<double>(ci) / (kGrid - 1);
                    const double m = static_cast<double>(mi) / (kGrid - 1);
                    const double y = static_cast<double>(yi) / (kGrid - 1);
                    const double k = static_cast<double>(ki) / (kGrid - 1);
                    const double rgb[3] = {(1.0 - c) * (1.0 - k), (1.0 - m) * (1.0 - k),
                                           (1.0 - y) * (1.0 - k)};
                    cmsCIELab labValue{0.0, 0.0, 0.0};
                    cmsDoTransform(toLab, rgb, &labValue, 1);
                    cmsUInt16Number encoded[3];
                    cmsFloat2LabEncoded(encoded, &labValue);
                    table[idx++] = encoded[0];
                    table[idx++] = encoded[1];
                    table[idx++] = encoded[2];
                }
            }
        }
    }
    cmsDeleteTransform(toLab);
    cmsCloseProfile(srgb);
    cmsCloseProfile(lab);

    cmsHPROFILE profile = cmsCreateProfilePlaceholder(nullptr);
    if (!profile) return nullptr;
    cmsSetProfileVersion(profile, 2.1);
    cmsSetDeviceClass(profile, cmsSigOutputClass);
    cmsSetColorSpace(profile, cmsSigCmykData);
    cmsSetPCS(profile, cmsSigLabData);
    cmsSetHeaderRenderingIntent(profile, INTENT_PERCEPTUAL);

    bool ok = cmsWriteTag(profile, cmsSigMediaWhitePointTag, cmsD50_XYZ()) != 0;
    cmsMLU* description = cmsMLUalloc(nullptr, 1);
    if (!description) {
        cmsCloseProfile(profile);
        return nullptr;
    }
    ok = ok && cmsMLUsetASCII(description, "en", "US", "JPDFium CMYK replacement") != 0;
    ok = ok && cmsWriteTag(profile, cmsSigProfileDescriptionTag, description) != 0;
    cmsMLUfree(description);

    cmsPipeline* pipeline = cmsPipelineAlloc(nullptr, 4, 3);
    if (!pipeline) {
        cmsCloseProfile(profile);
        return nullptr;
    }
    cmsStage* clut = cmsStageAllocCLut16bit(nullptr, kGrid, 4, 3, table);
    if (!clut || !cmsPipelineInsertStage(pipeline, cmsAT_END, clut)) {
        if (clut) cmsStageFree(clut);
        cmsPipelineFree(pipeline);
        cmsCloseProfile(profile);
        return nullptr;
    }
    ok = ok && cmsWriteTag(profile, cmsSigAToB0Tag, pipeline) != 0;
    cmsPipelineFree(pipeline);
    if (!ok) {
        cmsCloseProfile(profile);
        return nullptr;
    }
    return profile;
}

extern "C" {

JPDFIUM_EXPORT int32_t jpdfium_validate_icc_profile(const uint8_t* profileData, int64_t profileLen,
                                                    int32_t expectedComponents, char** resultJson) {
    try {
        if (resultJson) *resultJson = nullptr;
        if (!profileData || profileLen <= 0 || !resultJson) return JPDFIUM_ERR_INVALID;
        if (profileLen > static_cast<int64_t>(std::numeric_limits<cmsUInt32Number>::max())) {
            return JPDFIUM_ERR_INVALID;
        }

        cmsSetLogErrorHandler(lcms_error_handler);

        cmsHPROFILE hProfile =
            cmsOpenProfileFromMem(profileData, static_cast<cmsUInt32Number>(profileLen));

        if (!hProfile) {
            char* out = strdup(
                "{\"status\":\"corrupt\",\"colorspace\":\"unknown\","
                "\"components\":0,\"expected_components\":0,"
                "\"description\":\"Failed to parse ICC profile\"}");
            if (!out) return JPDFIUM_ERR_NATIVE;
            *resultJson = out;
            return -1;
        }

        cmsColorSpaceSignature cs = cmsGetColorSpace(hProfile);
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

        char desc[256] = {0};
        cmsGetProfileInfoASCII(hProfile, cmsInfoDescription, "en", "US", desc, sizeof(desc));

        int status = 0;
        const char* statusStr = "valid";

        // Check /N mismatch
        if (actualComponents != expectedComponents) {
            status = 1;
            statusStr = "fixable";
        }

        // Create a test transform to verify the profile is functional
        if (status == 0) {
            cmsHPROFILE hSRGB = cmsCreate_sRGBProfile();
            if (!hSRGB) {
                status = -1;
                statusStr = "corrupt";
                snprintf(desc, sizeof(desc), "Profile parses but sRGB profile creation fails");
            } else {
                cmsUInt32Number inFmt = (actualComponents == 3)   ? TYPE_RGB_8
                                        : (actualComponents == 4) ? TYPE_CMYK_8
                                        : (actualComponents == 1) ? TYPE_GRAY_8
                                                                  : TYPE_RGB_8;

                cmsHTRANSFORM hTransform = cmsCreateTransform(
                    hProfile, inFmt, hSRGB, TYPE_RGB_8, INTENT_PERCEPTUAL, cmsFLAGS_NOOPTIMIZE);

                if (!hTransform) {
                    status = -1;
                    statusStr = "corrupt";
                    snprintf(desc, sizeof(desc), "Profile parses but transform creation fails");
                } else {
                    cmsDeleteTransform(hTransform);
                }
                cmsCloseProfile(hSRGB);
            }
        }

        cmsCloseProfile(hProfile);

        std::ostringstream os;
        os << "{\"status\":\"" << statusStr << "\",";
        os << "\"colorspace\":\"" << csName << "\",";
        os << "\"components\":" << actualComponents << ",";
        os << "\"expected_components\":" << expectedComponents << ",";
        os << "\"description\":\"" << jpdfium_json::escape(desc) << "\"}";

        // Report the allocation failure instead of handing back a null pointer
        // with a success-looking status.
        char* json = strdup(os.str().c_str());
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
        if (profileOutput) *profileOutput = nullptr;
        if (profileLen) *profileLen = 0;
        if (!profileOutput || !profileLen) return JPDFIUM_ERR_INVALID;

        cmsSetLogErrorHandler(lcms_error_handler);
        cmsHPROFILE hProfile = nullptr;

        switch (numComponents) {
            case 1: {
                cmsToneCurve* gamma22 = cmsBuildGamma(nullptr, 2.2);
                if (gamma22) {
                    hProfile = cmsCreateGrayProfile(cmsD50_xyY(), gamma22);
                    cmsFreeToneCurve(gamma22);
                }
                break;
            }
            case 3:
                hProfile = cmsCreate_sRGBProfile();
                break;
            case 4:
                hProfile = createCmykReplacementProfile();
                break;
            default:
                return JPDFIUM_ERR_INVALID;
        }

        if (!hProfile) return JPDFIUM_ERR_NATIVE;

        cmsUInt32Number len = 0;
        cmsSaveProfileToMem(hProfile, nullptr, &len);
        if (len == 0) {
            cmsCloseProfile(hProfile);
            return JPDFIUM_ERR_NATIVE;
        }
        uint8_t* out = static_cast<uint8_t*>(malloc(len));
        if (!out) {
            cmsCloseProfile(hProfile);
            return JPDFIUM_ERR_NATIVE;
        }
        if (!cmsSaveProfileToMem(hProfile, out, &len) || len == 0) {
            free(out);
            cmsCloseProfile(hProfile);
            return JPDFIUM_ERR_NATIVE;
        }
        *profileOutput = out;
        *profileLen = static_cast<int64_t>(len);

        cmsCloseProfile(hProfile);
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
    if (!resultJson) return JPDFIUM_ERR_INVALID;
    *resultJson = strdup("{\"status\":\"unavailable\"}");
    return *resultJson ? JPDFIUM_ERR_NATIVE : JPDFIUM_ERR_ALLOC;
}

JPDFIUM_EXPORT int32_t jpdfium_generate_replacement_icc(int32_t, uint8_t** profileOutput,
                                                        int64_t* profileLen) {
    if (profileOutput) *profileOutput = nullptr;
    if (profileLen) *profileLen = 0;
    return JPDFIUM_ERR_NATIVE;
}

}  // extern "C"

#endif  // JPDFIUM_HAS_LCMS2
