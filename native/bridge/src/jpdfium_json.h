// jpdfium_json.h - Minimal JSON string escaping shared by the C bridge.
#pragma once

#include <string>
#include <string_view>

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

}  // namespace jpdfium_json
