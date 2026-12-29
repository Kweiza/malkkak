#pragma once

#include <cstddef>
#include <cstdint>
#include <string_view>
#include <vector>

namespace mg {

struct CodePoint {
    uint32_t value = 0;
    size_t   byte  = 0;  // 글에서의 자리
    size_t   size  = 0;
};

// 깨진 바이트는 U+FFFD 한 글자로 읽는다. 필요한 것보다 길게 적은 글자, 반쪽 대리쌍, 유니코드 밖의
// 값도 깨진 것이다. 그래서 ASCII 로 읽힌 글자는 늘 한 바이트다.
inline std::vector<CodePoint> decode_utf8(std::string_view text) {
    std::vector<CodePoint> out;
    out.reserve(text.size());
    for (size_t i = 0; i < text.size();) {
        const auto     lead = static_cast<unsigned char>(text[i]);
        const size_t   size = lead < 0x80 ? 1 : lead >> 5 == 0x6 ? 2 : lead >> 4 == 0xE ? 3 : lead >> 3 == 0x1E ? 4 : 0;
        uint32_t       value = size == 1 ? lead : size == 2 ? lead & 0x1F : size == 3 ? lead & 0x0F : lead & 0x07;
        bool           valid = size > 0 && i + size <= text.size();
        for (size_t k = 1; valid && k < size; ++k) {
            const auto next = static_cast<unsigned char>(text[i + k]);
            valid           = next >> 6 == 0x2;
            value           = value << 6 | (next & 0x3F);
        }
        constexpr uint32_t kSmallest[] = { 0, 0, 0x80, 0x800, 0x10000 };  // 바이트 수마다
        valid = valid && value >= kSmallest[size] && value <= 0x10FFFF && (value < 0xD800 || value > 0xDFFF);
        out.push_back({ valid ? value : 0xFFFD, i, valid ? size : 1 });
        i += out.back().size;
    }
    return out;
}

constexpr uint32_t kFirstSyllable = 0xAC00;
constexpr uint32_t kLastSyllable  = 0xD7A3;

// 완성형 한글 음절
constexpr bool is_syllable(uint32_t c) {
    return c >= kFirstSyllable && c <= kLastSyllable;
}

constexpr bool is_latin(uint32_t c) {
    return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
}

constexpr bool is_digit(uint32_t c) {
    return c >= '0' && c <= '9';
}

// 낱말의 한 부분으로 소리 내어 읽는 기호(C++, C#, R&D). 읽지 않는 글자면 nullptr.
constexpr const char * symbol_name(uint32_t c) {
    return c == '+' ? "플러스" : c == '#' ? "샵" : c == '&' ? "앤" : nullptr;
}

}  // namespace mg
