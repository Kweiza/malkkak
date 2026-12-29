#include "particles.h"

#include "utf8.h"

#include <algorithm>
#include <cstring>
#include <iterator>
#include <optional>
#include <string_view>
#include <vector>

namespace mg {
namespace {

// 이어 붙을 수 있는 것들. 「들에게는」 은 들 + 에게 + 는 이다. 어느 갈래인지는 외래어 뒤에 붙어
// 다른 낱말이 되는 일이 있는지로 나눴다(온도, 헬로, 로그인, 포트란, 런던시).
constexpr const char * kFinal[] = { "은", "는", "이", "가", "을", "를", "의" };  // 뒤에 더 붙지 않는다
constexpr const char * kClear[] = {
    "에", "와", "과", "으로", "랑", "이랑", "이나", "이라", "이란",
    "이고", "이며", "이든", "이든지", "이지", "이니", "이네", "이죠", "이요", "이다", "이야", "이라고", "라고",
    "이라는", "라는", "이라서", "라서", "인데", "에게", "에서", "에는", "에도", "에선", "까지", "부터", "처럼",
    "보다", "마다", "조차", "마저", "밖에", "뿐", "대로", "만큼", "같은", "같이", "께", "께서", "한테", "하고",
    "들", "님", "측", "쪽", "용", "별", "등", "때", "팀",
};
constexpr const char * kBrief[]    = { "도", "만", "로", "나", "야" };
constexpr const char * kDoubtful[] = {
    "라", "란", "고", "며", "든", "든지", "지", "니", "네", "아", "여", "요", "다", "죠", "인", "일", "임", "인지",
    "씨", "간", "식", "형", "적", "상", "내", "외", "전", "후", "중", "어", "족", "주", "시", "군", "구", "역",
    "섬", "산", "강", "사",
};

// 뒤에 무엇이 와도 용언이나 서술격의 활용이다: 하자, 했어요, 되면, 입니다.
constexpr const char * kStems[] = {
    "하", "해", "했", "할", "한", "합", "함", "되", "돼", "됐", "된", "될", "됨", "됩",
    "시키", "시켜", "시켰", "시킨", "시킬", "입니", "이에요", "예요", "이었", "였", "이거", "거든",
};

bool starts_with(std::string_view text, std::string_view head) {
    return text.substr(0, head.size()) == head;
}

// 받침이 있을 때와 없을 때 달라지는 조사. 긴 것을 먼저 본다.
struct ParticlePair {
    const char * closed;
    const char * open;
};

constexpr ParticlePair kPairs[] = {
    { "으로", "로" }, { "이랑", "랑" }, { "이나", "나" }, { "이라", "라" }, { "은", "는" },
    { "을", "를" },   { "과", "와" },   { "이", "가" },   { "아", "야" },
};

constexpr uint32_t kNoCoda = 0;
constexpr uint32_t kRieul  = 8;

// 마지막 글자의 받침. 한글로 끝나지 않으면 값이 없다.
std::optional<uint32_t> last_coda(const std::string & text) {
    const std::vector<CodePoint> chars = decode_utf8(text);
    if (chars.empty() || !is_syllable(chars.back().value)) {
        return std::nullopt;
    }
    return (chars.back().value - kFirstSyllable) % 28;
}

// letters 를 worst 까지의 갈래로 다 나눌 수 있는가
bool splits(std::string_view letters, Suffix worst) {
    std::vector<bool> reach(letters.size() + 1, false);  // 앞 i 바이트를 나눌 수 있다
    reach[0]          = true;
    const auto extend = [&](size_t from, const auto & particles) {
        for (const char * particle : particles) {
            if (starts_with(letters.substr(from), particle)) {
                reach[from + std::strlen(particle)] = true;
            }
        }
    };
    for (size_t i = 0; i < letters.size(); ++i) {
        if (!reach[i]) {
            continue;
        }
        for (const char * stem : kStems) {
            if (starts_with(letters.substr(i), stem)) {
                return true;
            }
        }
        if (std::find(std::begin(kFinal), std::end(kFinal), letters.substr(i)) != std::end(kFinal)) {
            return true;
        }
        extend(i, kClear);
        if (worst >= Suffix::brief) {
            extend(i, kBrief);
        }
        if (worst >= Suffix::doubtful) {
            extend(i, kDoubtful);
        }
    }
    return reach[letters.size()];
}

}  // namespace

Suffix read_suffix(const std::string & suffix) {
    std::string letters;
    for (const CodePoint & c : decode_utf8(suffix)) {
        if (is_syllable(c.value)) {
            letters.append(suffix, c.byte, c.size);
        } else if (is_latin(c.value) || is_digit(c.value) || symbol_name(c.value) != nullptr) {
            return Suffix::unknown;
        }
    }
    for (const Suffix kind : { Suffix::clear, Suffix::brief, Suffix::doubtful }) {
        if (splits(letters, kind)) {
            return kind;
        }
    }
    return Suffix::unknown;
}

std::string fit_particle(const std::string & suffix, const std::string & before, const std::string & after) {
    const std::optional<uint32_t> was = last_coda(before);
    const std::optional<uint32_t> now = last_coda(after);
    if (!was || !now || read_suffix(suffix) == Suffix::unknown) {
        return suffix;
    }
    for (const ParticlePair & pair : kPairs) {
        // 「로」 는 ㄹ 받침 뒤에서도 「로」 다
        const bool   ro   = std::strcmp(pair.open, "로") == 0;
        const auto   form = [&](uint32_t coda) { return coda == kNoCoda || (ro && coda == kRieul) ? pair.open : pair.closed; };
        const char * from = form(*was);
        if (!starts_with(suffix, from)) {
            continue;
        }
        const std::string rest = suffix.substr(std::strlen(from));
        if (std::strcmp(from, "이") == 0 && !decode_utf8(rest).empty() && is_syllable(decode_utf8(rest)[0].value)) {
            return suffix;  // 「이다」, 「이에요」 의 「이」 는 조사가 아니다
        }
        return form(*now) + rest;
    }
    return suffix;
}

}  // namespace mg
