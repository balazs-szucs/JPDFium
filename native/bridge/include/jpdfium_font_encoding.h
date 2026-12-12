#pragma once

#include <algorithm>
#include <array>
#include <cctype>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

namespace jpdfium_font_encoding {

#include "../src/adobe_glyph_names.inc"

constexpr uint16_t kUnmapped = 0;


// StandardEncoding: ISO 32000-1:2008 Table D.1 (Character codes 0xA0..0xFF)
inline constexpr std::array<uint16_t, 96> kStandardHigh = {{
    kUnmapped,
    0x00A1,
    0x00A2,
    0x00A3,
    0x2044,
    0x00A5,
    0x0192,
    0x00A7,
    0x00A4,
    0x0027,
    0x201C,
    0x00AB,
    0x2039,
    0x203A,
    0xFB01,
    0xFB02,
    kUnmapped,
    0x2013,
    0x2020,
    0x2021,
    0x00B7,
    kUnmapped,
    0x00B6,
    0x2022,
    0x201A,
    0x201E,
    0x201D,
    0x00BB,
    0x2026,
    0x2030,
    kUnmapped,
    0x00BF,
    kUnmapped,
    0x0060,
    0x00B4,
    0x02C6,
    0x02DC,
    0x00AF,
    0x02D8,
    0x02D9,
    0x00A8,
    kUnmapped,
    0x02DA,
    0x00B8,
    kUnmapped,
    0x02DD,
    0x02DB,
    0x02C7,
    0x2014,
    kUnmapped,
    kUnmapped,
    kUnmapped,
    kUnmapped,
    kUnmapped,
    kUnmapped,
    kUnmapped,
    kUnmapped,
    kUnmapped,
    kUnmapped,
    kUnmapped,
    kUnmapped,
    kUnmapped,
    kUnmapped,
    kUnmapped,
    kUnmapped,
    0x00C6,
    kUnmapped,
    0x00AA,
    kUnmapped,
    kUnmapped,
    kUnmapped,
    kUnmapped,
    0x0141,
    0x00D8,
    0x0152,
    0x00BA,
    kUnmapped,
    kUnmapped,
    kUnmapped,
    kUnmapped,
    kUnmapped,
    0x00E6,
    kUnmapped,
    kUnmapped,
    kUnmapped,
    0x0131,
    kUnmapped,
    kUnmapped,
    0x0142,
    0x00F8,
    0x0153,
    0x00DF,
    kUnmapped,
    kUnmapped,
    kUnmapped,
    kUnmapped,
}};

// MacRomanEncoding: ISO 32000-1:2008 Table D.4 (Character codes 0x80..0xFF)
inline constexpr std::array<uint16_t, 128> kMacRomanHigh = {{
    0x00C4,
    0x00C5,
    0x00C7,
    0x00C9,
    0x00D1,
    0x00D6,
    0x00DC,
    0x00E1,
    0x00E0,
    0x00E2,
    0x00E4,
    0x00E3,
    0x00E5,
    0x00E7,
    0x00E9,
    0x00E8,
    0x00EA,
    0x00EB,
    0x00ED,
    0x00EC,
    0x00EE,
    0x00EF,
    0x00F1,
    0x00F3,
    0x00F2,
    0x00F4,
    0x00F6,
    0x00F5,
    0x00FA,
    0x00F9,
    0x00FB,
    0x00FC,
    0x2020,
    0x00B0,
    0x00A2,
    0x00A3,
    0x00A7,
    0x2022,
    0x00B6,
    0x00DF,
    0x00AE,
    0x00A9,
    0x2122,
    0x00B4,
    0x00A8,
    0x2260,
    0x00C6,
    0x00D8,
    0x221E,
    0x00B1,
    0x2264,
    0x2265,
    0x00A5,
    0x00B5,
    0x2202,
    0x2211,
    0x220F,
    0x03C0,
    0x222B,
    0x00AA,
    0x00BA,
    0x03A9,
    0x00E6,
    0x00F8,
    0x00BF,
    0x00A1,
    0x00AC,
    0x221A,
    0x0192,
    0x2248,
    0x2206,
    0x00AB,
    0x00BB,
    0x2026,
    0x0020,
    0x00C0,
    0x00C3,
    0x00D5,
    0x0152,
    0x0153,
    0x2013,
    0x2014,
    0x201C,
    0x201D,
    0x2018,
    0x2019,
    0x00F7,
    0x25CA,
    0x00FF,
    0x0178,
    0x2044,
    0x00A4,
    0x2039,
    0x203A,
    0xFB01,
    0xFB02,
    0x2021,
    0x00B7,
    0x201A,
    0x201E,
    0x2030,
    0x00C2,
    0x00CA,
    0x00C1,
    0x00CB,
    0x00C8,
    0x00CD,
    0x00CE,
    0x00CF,
    0x00CC,
    0x00D3,
    0x00D4,
    0xF8FF,
    0x00D2,
    0x00DA,
    0x00DB,
    0x00D9,
    0x0131,
    0x02C6,
    0x02DC,
    0x00AF,
    0x02D8,
    0x02D9,
    0x02DA,
    0x00B8,
    0x02DD,
    0x02DB,
    0x02C7,
}};

// WinAnsiEncoding: ISO 32000-1:2008 Annex D.2 & Table D.5 (Codes 0x80..0x9F)
inline constexpr std::array<uint16_t, 32> kWinAnsiHigh = {{
    0x20AC,
    0x2022,
    0x201A,
    0x0192,
    0x201E,
    0x2026,
    0x2020,
    0x2021,
    0x02C6,
    0x2030,
    0x0160,
    0x2039,
    0x0152,
    0x2022,
    0x017D,
    0x2022,
    0x2022,
    0x2018,
    0x2019,
    0x201C,
    0x201D,
    0x2022,
    0x2013,
    0x2014,
    0x02DC,
    0x2122,
    0x0161,
    0x203A,
    0x0153,
    0x2022,
    0x017E,
    0x0178,
}};

enum class BaseEncoding : uint8_t { Standard, WinAnsi, MacRoman };

inline uint32_t baseEncodingUnicode(BaseEncoding enc, int code) {
    if (code < 0x20 || code > 0xFF) return kUnmapped;
    if (code < 0x7F) {
        if (enc == BaseEncoding::Standard && code == 0x27) return 0x2019;
        if (enc == BaseEncoding::Standard && code == 0x60) return 0x2018;
        return static_cast<uint32_t>(code);
    }
    if (code == 0x7F) return enc == BaseEncoding::WinAnsi ? 0x2022 : kUnmapped;
    if (enc == BaseEncoding::MacRoman) return kMacRomanHigh[code - 0x80];
    if (enc == BaseEncoding::WinAnsi) {
        if (code == 0xA0) return 0x0020;
        if (code == 0xAD) return 0x002D;
        return code >= 0xA0 ? static_cast<uint32_t>(code) : kWinAnsiHigh[code - 0x80];
    }
    return code >= 0xA0 ? kStandardHigh[code - 0xA0] : kUnmapped;
}

namespace detail {
inline std::string stripGlyphVariant(std::string const& raw_name) {
    std::string name = raw_name;
    if (!name.empty() && name[0] != '.') {
        auto dot = name.find('.');
        if (dot != std::string::npos) name.resize(dot);
    }
    return name;
}

inline bool allHex(std::string const& value, size_t start, size_t end) {
    for (size_t i = start; i < end; ++i)
        if (!std::isxdigit(static_cast<unsigned char>(value[i]))) return false;
    return true;
}

inline bool allUpperHex(std::string const& value, size_t start, size_t end) {
    for (size_t i = start; i < end; ++i) {
        char c = value[i];
        if (!((c >= '0' && c <= '9') || (c >= 'A' && c <= 'F'))) return false;
    }
    return true;
}

inline bool hasDecimalDigit(std::string const& value, size_t start, size_t end) {
    for (size_t i = start; i < end; ++i)
        if (value[i] >= '0' && value[i] <= '9') return true;
    return false;
}

inline bool isSurrogate(uint32_t value) {
    return value >= 0xD800 && value <= 0xDFFF;
}
}

inline uint32_t unicodeForGlyphName(std::string const& raw_name) {
    std::string name = detail::stripGlyphVariant(raw_name);
    if (name.size() == 1) return static_cast<uint8_t>(name[0]);
    if (name.size() >= 5 && name.size() <= 7 && name[0] == 'u' &&
        detail::allHex(name, 1, name.size())) {
        const uint32_t value = static_cast<uint32_t>(std::strtoul(name.c_str() + 1, nullptr, 16));
        const bool unambiguous = detail::allUpperHex(name, 1, name.size()) ||
                                 detail::hasDecimalDigit(name, 1, name.size());
        if (unambiguous && value <= 0x10FFFF && !detail::isSurrogate(value)) return value;
    }
    if (name.size() == 7 && name.compare(0, 3, "uni") == 0) {
        if (detail::allHex(name, 3, 7)) {
            uint32_t value = static_cast<uint32_t>(std::strtoul(name.c_str() + 3, nullptr, 16));
            if (value <= 0x10FFFF && !detail::isSurrogate(value)) return value;
        }
    }
    auto const* first = std::begin(kAdobeGlyphNames);
    auto const* last = std::end(kAdobeGlyphNames);
    auto it = std::lower_bound(first, last, name,
                               [](AdobeGlyphName const& entry, std::string const& value) {
                                   return std::strcmp(entry.name, value.c_str()) < 0;
                               });
    if (it != last && name == it->name) return it->unicode;
    return 0;
}

inline bool isAdobeGlyphListMember(std::string const& raw_name) {
    if (raw_name == ".notdef") return true;
    std::string name = detail::stripGlyphVariant(raw_name);
    auto const* first = std::begin(kAdobeGlyphNames);
    auto const* last = std::end(kAdobeGlyphNames);
    auto it = std::lower_bound(first, last, name,
                               [](AdobeGlyphName const& entry, std::string const& value) {
                                   return std::strcmp(entry.name, value.c_str()) < 0;
                               });
    if (it != last && name == it->name) return true;
    auto const* seq_first = std::begin(kAdobeGlyphSequences);
    auto const* seq_last = std::end(kAdobeGlyphSequences);
    auto seq_it = std::lower_bound(seq_first, seq_last, name,
                                   [](AdobeGlyphSequence const& entry, std::string const& value) {
                                       return std::strcmp(entry.name, value.c_str()) < 0;
                                   });
    return seq_it != seq_last && name == seq_it->name;
}

inline std::vector<uint32_t> unicodeSequenceForGlyphName(std::string const& raw_name) {
    std::string name = detail::stripGlyphVariant(raw_name);
    if (name.size() > 7 && name.compare(0, 3, "uni") == 0 && (name.size() - 3) % 4 == 0 &&
        detail::allHex(name, 3, name.size())) {
        std::vector<uint32_t> sequence;
        for (size_t i = 3; i < name.size(); i += 4) {
            uint32_t value =
                static_cast<uint32_t>(std::strtoul(name.substr(i, 4).c_str(), nullptr, 16));
            if (value > 0xFFFF || detail::isSurrogate(value)) return {};
            sequence.push_back(value);
        }
        return sequence;
    }
    auto const* seq_first = std::begin(kAdobeGlyphSequences);
    auto const* seq_last = std::end(kAdobeGlyphSequences);
    auto seq_it = std::lower_bound(seq_first, seq_last, name,
                                   [](AdobeGlyphSequence const& entry, std::string const& value) {
                                       return std::strcmp(entry.name, value.c_str()) < 0;
                                   });
    if (seq_it != seq_last && name == seq_it->name) {
        return std::vector<uint32_t>(seq_it->unicode.begin(),
                                     seq_it->unicode.begin() + seq_it->length);
    }
    if (name.find('_') != std::string::npos) {
        std::vector<uint32_t> sequence;
        size_t start = 0;
        while (start <= name.size()) {
            auto separator = name.find('_', start);
            std::string component = name.substr(
                start, separator == std::string::npos ? std::string::npos : separator - start);
            uint32_t value = unicodeForGlyphName(component);
            if (!value) return {};
            sequence.push_back(value);
            if (separator == std::string::npos) break;
            start = separator + 1;
        }
        return sequence;
    }
    uint32_t value = unicodeForGlyphName(name);
    if (!value) return {};
    return {value};
}

inline const char* adobeGlyphNameForUnicode(uint32_t unicode) {
    if (!unicode) return nullptr;
    auto const* first = std::begin(kAdobeGlyphByUnicode);
    auto const* last = std::end(kAdobeGlyphByUnicode);
    auto it = std::lower_bound(
        first, last, unicode,
        [](AdobeGlyphName const& entry, uint32_t value) { return entry.unicode < value; });
    if (it != last && it->unicode == unicode) return it->name;
    return nullptr;
}

}
