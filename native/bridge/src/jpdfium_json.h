// jpdfium_json.h - RFC 8259 JSON string escaping shared by bridge JSON emitters.

#pragma once

#include <string>
#include <string_view>

namespace jpdfium_json {

inline std::string escape(std::string_view in) {
    std::string out;
    out.reserve(in.size());
    static constexpr char kHex[] = "0123456789abcdef";
    for (char ch : in) {
        const auto c = static_cast<unsigned char>(ch);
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
                    out.push_back(kHex[c >> 4]);
                    out.push_back(kHex[c & 0x0F]);
                } else {
                    out.push_back(static_cast<char>(c));
                }
                break;
        }
    }
    return out;
}

}  // namespace jpdfium_json
