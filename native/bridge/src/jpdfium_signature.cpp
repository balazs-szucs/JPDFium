// jpdfium_signature.cpp - Signature inspection via the EmbedPDF signature model.

#include <epdf_signature.h>
#include <fpdfview.h>

#include <array>
#include <concepts>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <span>
#include <string>
#include <string_view>
#include <type_traits>
#include <vector>

#include "jpdfium.h"
#include "jpdfium_internal.h"
#include "jpdfium_json.h"

namespace {

struct SigModelCloser {
    void operator()(EPDF_SIGNATURE_MODEL model) const noexcept {
        if (model) EPDFSig_CloseModel(model);
    }
};

using UniqueSigModel = std::unique_ptr<std::remove_pointer_t<EPDF_SIGNATURE_MODEL>, SigModelCloser>;

std::string utf16leToUtf8(std::span<const uint16_t> s) {
    std::string out;
    out.reserve(s.size());
    size_t i = 0;
    while (i < s.size()) {
        uint32_t cp = s[i];
        size_t advance = 1;
        if (cp >= 0xD800 && cp <= 0xDBFF && i + 1 < s.size()) {
            uint32_t lo = s[i + 1];
            if (lo >= 0xDC00 && lo <= 0xDFFF) {
                cp = 0x10000 + ((cp - 0xD800) << 10) + (lo - 0xDC00);
                advance = 2;
            }
        }
        i += advance;
        if (cp < 0x80) {
            out.push_back(static_cast<char>(cp));
        } else if (cp < 0x800) {
            out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else if (cp < 0x10000) {
            out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else {
            out.push_back(static_cast<char>(0xF0 | (cp >> 18)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        }
    }
    return out;
}

template <typename Fn>
    requires std::invocable<Fn&, FPDF_WCHAR*, unsigned long> &&
             std::convertible_to<std::invoke_result_t<Fn&, FPDF_WCHAR*, unsigned long>,
                                 unsigned long>
std::string readUtf16(Fn&& fn) {
    unsigned long need = static_cast<unsigned long>(fn(nullptr, 0));
    if (need == 0) return {};
    std::vector<uint16_t> buf(need / sizeof(uint16_t) + 1, 0);
    unsigned long got =
        static_cast<unsigned long>(fn(reinterpret_cast<FPDF_WCHAR*>(buf.data()), need));
    if (got == 0) return {};
    size_t chars = got / sizeof(uint16_t);
    while (chars > 0 && buf[chars - 1] == 0) --chars;
    return utf16leToUtf8(std::span<const uint16_t>(buf.data(), chars));
}

char* dupString(std::string_view s) {
    char* out = static_cast<char*>(std::malloc(s.size() + 1));
    if (!out) return nullptr;
    if (!s.empty()) std::memcpy(out, s.data(), s.size());
    out[s.size()] = '\0';
    return out;
}

std::string sigString(EPDF_SIGNATURE_MODEL model, int index, int key) {
    return readUtf16(
        [&](FPDF_WCHAR* b, unsigned long n) { return EPDFSig_GetString(model, index, key, b, n); });
}

}  // namespace

int32_t jpdfium_signature_count(int64_t doc, int32_t* count) {
    if (!count) return JPDFIUM_ERR_INVALID;
    DocWrapper* w = decodeDoc(doc);
    if (!w || !w->core->doc) return JPDFIUM_ERR_INVALID;
    return jpdfium_guarded([&] {
        UniqueSigModel model(EPDFSig_LoadModel(w->core->doc));
        if (!model) {
            *count = 0;
            return JPDFIUM_OK;
        }
        int n = EPDFSig_Count(model.get());
        if (n < 0) return JPDFIUM_ERR_NATIVE;
        *count = n;
        return JPDFIUM_OK;
    });
}

// Number of byte revisions (signed prefixes) in the loaded document.
int32_t jpdfium_signature_revision_count(int64_t doc, int32_t* count) {
    if (!count) return JPDFIUM_ERR_INVALID;
    DocWrapper* w = decodeDoc(doc);
    if (!w || !w->core->doc) return JPDFIUM_ERR_INVALID;
    return jpdfium_guarded([&] {
        *count = EPDFDoc_GetRevisionCount(w->core->doc);
        return JPDFIUM_OK;
    });
}

// Flat JSON with the signature field facts:
//   {"fieldName":...,"signed":bool,"kind":N,"coverage":N,"revisionIndex":N,
//    "br0":N,"br1":N,"br2":N,"br3":N,"docMdpPermission":N,
//    "catalogCertification":bool,"revisionChainValid":bool,
//    "filter":...,"subFilter":...,"name":...,"reason":...,"location":...,
//    "contactInfo":...,"signingTime":...,"contentsLength":N}
int32_t jpdfium_signature_info(int64_t doc, int32_t index, char** json) {
    if (!json) return JPDFIUM_ERR_INVALID;
    DocWrapper* w = decodeDoc(doc);
    if (!w || !w->core->doc) return JPDFIUM_ERR_INVALID;
    return jpdfium_guarded([&] {
        UniqueSigModel model(EPDFSig_LoadModel(w->core->doc));
        if (!model) return JPDFIUM_ERR_NATIVE;
        int n = EPDFSig_Count(model.get());
        if (index < 0 || index >= n) {
            return JPDFIUM_ERR_NOT_FOUND;
        }

        std::string fieldName = readUtf16([&](FPDF_WCHAR* b, unsigned long l) {
            return EPDFSig_GetFieldName(model.get(), index, b, l);
        });
        bool signedFlag = EPDFSig_IsSigned(model.get(), index) != 0;
        unsigned long long range[4] = {0, 0, 0, 0};
        bool hasRange = EPDFSig_GetByteRange(model.get(), index, range) != 0;
        unsigned long contentsLen = EPDFSig_GetContents(model.get(), index, nullptr, 0);
        bool chainValid = EPDFSig_IsRevisionChainValid(model.get()) != 0;

        std::string jsonText;
        jsonText.reserve(512);
        jsonText += "{\"fieldName\":\"";
        jsonText += jpdfium_json::escape(fieldName);
        jsonText += "\",\"signed\":";
        jsonText += signedFlag ? "true" : "false";
        jsonText += ",\"kind\":";
        jsonText += std::to_string(EPDFSig_GetKind(model.get(), index));
        jsonText += ",\"coverage\":";
        jsonText += std::to_string(EPDFSig_GetCoverage(model.get(), index));
        jsonText += ",\"revisionIndex\":";
        jsonText += std::to_string(EPDFSig_GetRevisionIndex(model.get(), index));
        const auto appendRange = [&](std::string_view key, unsigned long long value) {
            jsonText += ",\"";
            jsonText += key;
            jsonText += "\":";
            if (hasRange) {
                jsonText += std::to_string(value);
            } else {
                jsonText += "-1";
            }
        };
        appendRange("br0", range[0]);
        appendRange("br1", range[1]);
        appendRange("br2", range[2]);
        appendRange("br3", range[3]);
        jsonText += ",\"docMdpPermission\":";
        jsonText += std::to_string(EPDFSig_GetDocMDPPermission(model.get(), index));
        jsonText += ",\"catalogCertification\":";
        jsonText += EPDFSig_IsCatalogCertification(model.get(), index) ? "true" : "false";
        jsonText += ",\"revisionChainValid\":";
        jsonText += chainValid ? "true" : "false";
        jsonText += ",\"filter\":\"";
        jsonText += jpdfium_json::escape(sigString(model.get(), index, EPDF_SIG_STRING_FILTER));
        jsonText += "\",\"subFilter\":\"";
        jsonText += jpdfium_json::escape(sigString(model.get(), index, EPDF_SIG_STRING_SUBFILTER));
        jsonText += "\",\"name\":\"";
        jsonText += jpdfium_json::escape(sigString(model.get(), index, EPDF_SIG_STRING_NAME));
        jsonText += "\",\"reason\":\"";
        jsonText += jpdfium_json::escape(sigString(model.get(), index, EPDF_SIG_STRING_REASON));
        jsonText += "\",\"location\":\"";
        jsonText += jpdfium_json::escape(sigString(model.get(), index, EPDF_SIG_STRING_LOCATION));
        jsonText += "\",\"contactInfo\":\"";
        jsonText +=
            jpdfium_json::escape(sigString(model.get(), index, EPDF_SIG_STRING_CONTACT_INFO));
        jsonText += "\",\"signingTime\":\"";
        jsonText += jpdfium_json::escape(sigString(model.get(), index, EPDF_SIG_STRING_M));
        jsonText += "\",\"contentsLength\":";
        jsonText += std::to_string(contentsLen);
        jsonText += '}';

        char* out = dupString(jsonText);
        if (!out) return JPDFIUM_ERR_NATIVE;
        *json = out;
        return JPDFIUM_OK;
    });
}

// Digest of the signature's /ByteRange (EPDF_DIGEST_* algorithm). Caller frees
// the digest with jpdfium_free_buffer. Fails for unsigned fields.
int32_t jpdfium_signature_digest(int64_t doc, int32_t index, int32_t algorithm, uint8_t** digest,
                                 int64_t* len) {
    if (!digest || !len) return JPDFIUM_ERR_INVALID;
    if (algorithm < EPDF_DIGEST_SHA1 || algorithm > EPDF_DIGEST_SHA512) {
        return JPDFIUM_ERR_INVALID;
    }
    DocWrapper* w = decodeDoc(doc);
    if (!w || !w->core->doc) return JPDFIUM_ERR_INVALID;
    return jpdfium_guarded([&] {
        UniqueSigModel model(EPDFSig_LoadModel(w->core->doc));
        if (!model) return JPDFIUM_ERR_NATIVE;
        int n = EPDFSig_Count(model.get());
        if (index < 0 || index >= n) {
            return JPDFIUM_ERR_NOT_FOUND;
        }
        unsigned long long range[4] = {0, 0, 0, 0};
        bool hasRange = EPDFSig_GetByteRange(model.get(), index, range) != 0;
        model.reset();
        if (!hasRange) return JPDFIUM_ERR_NOT_FOUND;

        std::array<unsigned char, 64> buf{};
        unsigned long bufLen = static_cast<unsigned long>(buf.size());
        if (!EPDFSig_DigestByteRange(w->core->doc, range, algorithm, buf.data(), &bufLen)) {
            return JPDFIUM_ERR_NATIVE;
        }
        if (bufLen == 0) return JPDFIUM_ERR_NATIVE;
        auto* out = static_cast<uint8_t*>(malloc(bufLen));
        if (!out) return JPDFIUM_ERR_NATIVE;
        memcpy(out, buf.data(), bufLen);
        *digest = out;
        *len = static_cast<int64_t>(bufLen);
        return JPDFIUM_OK;
    });
}
