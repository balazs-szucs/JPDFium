// jpdfium_json.h - Minimal JSON string escaping shared by the C bridge.
#pragma once

#include <charconv>
#include <cmath>
#include <string>
#include <string_view>
#include <system_error>

namespace jpdfium_json {

inline void appendEscaped(std::string& out, std::string_view value) {
    static constexpr char kHex[] = "0123456789abcdef";
    for (unsigned char c : value) {
        switch (c) {
            case '"':
                out += "\\\"";
                break;
            case '\\':
                out += "\\\\";
                break;
            case '\b':
                out += "\\b";
                break;
            case '\f':
                out += "\\f";
                break;
            case '\n':
                out += "\\n";
                break;
            case '\r':
                out += "\\r";
                break;
            case '\t':
                out += "\\t";
                break;
            default:
                if (c < 0x20) {
                    out += "\\u00";
                    out.push_back(kHex[(c >> 4) & 0x0F]);
                    out.push_back(kHex[c & 0x0F]);
                } else {
                    out.push_back(static_cast<char>(c));
                }
                break;
        }
    }
}

inline std::string escape(std::string_view value) {
    std::string out;
    out.reserve(value.size() + 8);
    appendEscaped(out, value);
    return out;
}

// Append a JSON number, substituting 0 for NaN/Infinity which JSON cannot
// represent. Precision 6 matches the bridge's previous "%g" formatting.
inline void appendNumber(std::string& out, double value) {
    if (!std::isfinite(value)) {
        out.push_back('0');
        return;
    }
    char buf[32];
    auto result = std::to_chars(buf, buf + sizeof(buf), value, std::chars_format::general, 6);
    if (result.ec == std::errc()) {
        out.append(buf, result.ptr);
    } else {
        out.push_back('0');
    }
}

}  // namespace jpdfium_json
