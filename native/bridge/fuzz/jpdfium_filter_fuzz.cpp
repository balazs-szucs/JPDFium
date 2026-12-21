// jpdfium_filter_fuzz - libFuzzer harness for PDF stream filters and predictors.
//
// Builds a minimal image XObject around the input and selects one of 14 filter
// and DecodeParms combinations (ASCII85, CCITTFax K=-1/0/1, RunLength, LZW,
// JBIG2, Flate, ASCIIHex, DCT, JPX, PNG/TIFF predictors, and chained filter
// arrays) with hash-derived geometry, color spaces, BPC, and render flags.

#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

#include "jpdfium.h"
#include "jpdfium_fuzz_common.h"

namespace {

constexpr size_t kMaxInputSize = 1024 * 1024;

using jpdfium_fuzz::deriveHashPair;
using jpdfium_fuzz::deriveRenderFlags;
using jpdfium_fuzz::DocGuard;
using jpdfium_fuzz::ensureInit;
using jpdfium_fuzz::freeBuffer;
using jpdfium_fuzz::PageGuard;

void appendObject(std::string& pdf, std::vector<size_t>& offsets, int number,
                  const std::string& body) {
    offsets.push_back(pdf.size());
    pdf += std::to_string(number) + " 0 obj\n" + body + "\nendobj\n";
}

struct FilterSpec {
    const char* filter;
    std::string parms;
    const char* colorSpace;
    int bpc;
    int width;
    int height;
};

FilterSpec selectSpec(uint8_t mode, jpdfium_fuzz::HashPair hp) {
    static constexpr int kPngPredictors[] = {10, 11, 12, 13, 14, 15};
    static constexpr int kColors[] = {1, 3, 4};
    static constexpr const char* kColorSpaces[] = {"/DeviceGray", "/DeviceRGB", "/DeviceCMYK"};
    static constexpr int kBpcs[] = {1, 2, 4, 8};

    const int colorIdx = static_cast<int>(hp.b % 3);
    const int colors = kColors[colorIdx];
    const int pngPred = kPngPredictors[(hp.b >> 2) % 6];
    const int earlyChange = static_cast<int>((hp.b >> 5) & 1);
    const int ccittFlags = static_cast<int>((hp.b >> 6) & 7);
    const int bpc = kBpcs[(hp.b >> 9) % 4];
    const int w = 1 + static_cast<int>((hp.b >> 11) & 0x0F);  // 1..16
    const int h = 1 + static_cast<int>((hp.b >> 15) & 0x0F);  // 1..16

    switch (mode % 14) {
        case 0:
            return {"/ASCII85Decode", "", "/DeviceGray", 8, 8, 8};
        case 1:
            return {"/CCITTFaxDecode",
                    "/DecodeParms << /K -1 /Columns 8 /Rows 8 /BlackIs1 " +
                        std::string((ccittFlags & 1) ? "true" : "false") + " /EndOfLine " +
                        std::string((ccittFlags & 2) ? "true" : "false") + " /EncodedByteAlign " +
                        std::string((ccittFlags & 4) ? "true" : "false") + " >>",
                    "/DeviceGray",
                    1,
                    8,
                    8};
        case 2:
            return {"/RunLengthDecode", "", "/DeviceGray", 8, 8, 8};
        case 3:
            return {"/LZWDecode",
                    "/DecodeParms << /EarlyChange " + std::to_string(earlyChange) + " >>",
                    "/DeviceGray",
                    8,
                    8,
                    8};
        case 4:
            return {"/JBIG2Decode", "", "/DeviceGray", 1, 8, 8};
        case 5:
            return {"/FlateDecode", "", kColorSpaces[colorIdx], bpc, w, h};
        case 6:
            return {"/ASCIIHexDecode", "", "/DeviceGray", 8, 8, 8};
        case 7:
            return {"/DCTDecode", "", kColorSpaces[colorIdx], 8, w, h};
        case 8:
            return {"/JPXDecode", "", "/DeviceRGB", 8, w, h};
        case 9:
            return {"/FlateDecode",
                    "/DecodeParms << /Predictor " + std::to_string(pngPred) + " /Colors " +
                        std::to_string(colors) + " /BitsPerComponent 8 /Columns " +
                        std::to_string(w) + " >>",
                    kColorSpaces[colorIdx],
                    8,
                    w,
                    h};
        case 10:
            return {"/FlateDecode",
                    "/DecodeParms << /Predictor 2 /Colors " + std::to_string(colors) +
                        " /BitsPerComponent 8 /Columns " + std::to_string(w) + " >>",
                    kColorSpaces[colorIdx],
                    8,
                    w,
                    h};
        case 11:
            return {"[/ASCII85Decode /FlateDecode]", "", "/DeviceGray", 1, 8, 8};
        case 12:
            return {"[/ASCIIHexDecode /FlateDecode]", "", "/DeviceGray", 1, 8, 8};
        default:
            return {"/CCITTFaxDecode",
                    "/DecodeParms << /K " + std::to_string((ccittFlags & 1) ? 0 : 1) +
                        " /Columns 8 /Rows 8 >>",
                    "/DeviceGray",
                    1,
                    8,
                    8};
    }
}

std::string buildPdf(const uint8_t* data, size_t size, uint8_t mode, jpdfium_fuzz::HashPair hp) {
    const FilterSpec spec = selectSpec(mode, hp);
    const std::string payload(reinterpret_cast<const char*>(data), size);

    std::string pdf = "%PDF-1.7\n";
    std::vector<size_t> offsets;
    offsets.reserve(5);

    appendObject(pdf, offsets, 1, "<< /Type /Catalog /Pages 2 0 R >>");
    appendObject(pdf, offsets, 2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>");
    appendObject(pdf, offsets, 3,
                 "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 64 64] "
                 "/Resources << /XObject << /Im0 5 0 R >> >> /Contents 4 0 R >>");

    const std::string content = "q\n64 0 0 64 0 0 cm\n/Im0 Do\nQ\n";
    appendObject(
        pdf, offsets, 4,
        "<< /Length " + std::to_string(content.size()) + " >>\nstream\n" + content + "endstream");

    const std::string imageDict =
        "<< /Type /XObject /Subtype /Image /Width " + std::to_string(spec.width) + " /Height " +
        std::to_string(spec.height) + " /ColorSpace " + spec.colorSpace + " /BitsPerComponent " +
        std::to_string(spec.bpc) + " /Filter " + spec.filter + " " + spec.parms + " /Length " +
        std::to_string(payload.size()) + " >>\nstream\n" + payload + "\nendstream";
    appendObject(pdf, offsets, 5, imageDict);

    const size_t xref = pdf.size();
    pdf += "xref\n0 6\n0000000000 65535 f \n";
    char entry[32];
    for (size_t offset : offsets) {
        std::snprintf(entry, sizeof(entry), "%010zu 00000 n \n", offset);
        pdf += entry;
    }
    pdf += "trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n" + std::to_string(xref) + "\n%%EOF\n";
    return pdf;
}

}  // namespace

extern "C" int LLVMFuzzerTestOneInput(const uint8_t* data, size_t size) {
    if (size < 2 || size > kMaxInputSize) return 0;
    ensureInit();
    const auto hp = deriveHashPair(data + 1, size - 1);
    const std::string pdf = buildPdf(data + 1, size - 1, data[0], hp);

    int64_t docHandle = 0;
    if (jpdfium_doc_open_bytes(reinterpret_cast<const uint8_t*>(pdf.data()),
                               static_cast<int64_t>(pdf.size()), &docHandle) != JPDFIUM_OK) {
        return 0;
    }
    DocGuard doc(docHandle);

    int32_t pageCount = 0;
    if (jpdfium_doc_page_count(doc.handle, &pageCount) == JPDFIUM_OK && pageCount > 0) {
        int64_t pageHandle = 0;
        if (jpdfium_page_open(doc.handle, 0, &pageHandle) == JPDFIUM_OK) {
            PageGuard page(pageHandle);
            uint8_t* rgba = nullptr;
            int32_t width = 0;
            int32_t height = 0;
            if (jpdfium_render_page_flags(page.handle, 36, deriveRenderFlags(hp), &rgba, &width,
                                          &height) == JPDFIUM_OK) {
                freeBuffer(rgba);
            }
        }
    }
    return 0;
}
