#include "particles.h"

#include "utf8.h"

#include <algorithm>
#include <cstring>
#include <optional>
#include <string_view>
#include <vector>

namespace mg {
namespace {

// 이어 붙을 수 있는 것들. 「들에게는」 은 들 + 에게 + 는 이다. 조사와 접미사는 외래어 뒤에 붙어
// 다른 낱말이 되는 일이 있는지로 나눴다(온도, 헬로, 로그인, 포트란, 런던시).
using Endings = std::vector<std::string_view>;

const Endings kFinal     = { "은", "는", "이", "가", "을", "를", "의" };  // 뒤에 더 붙지 않는다
const Endings kParticles = {
    "에", "와", "과", "으로", "랑", "이랑", "이나", "이라", "이란",
    "이고", "이며", "이든", "이든지", "이지", "이니", "이네", "이죠", "이요", "이다", "이야", "이라고", "라고",
    "이라는", "라는", "이라서", "라서", "인데", "에게", "에서", "에는", "에도", "에선", "까지", "부터", "처럼",
    "보다", "마다", "조차", "마저", "밖에", "뿐", "만큼", "같은", "같이", "께", "께서", "한테", "하고",
};
const Endings kForPeople      = { "들", "님" };
const Endings kAffixes        = { "측", "쪽", "용", "별", "등", "때", "팀" };
const Endings kBriefParticles = { "도", "만", "로", "나", "야", "대로" };
const Endings kDoubtful       = {
    "라", "란", "고", "며", "든", "든지", "지", "니", "네", "아", "여", "요", "다", "죠", "인", "일", "임", "인지",
    "씨", "간", "식", "형", "적", "상", "내", "외", "전", "후", "중", "어", "족", "주", "시", "군", "구", "역",
    "섬", "산", "강", "사",
};

// 뒤에 무엇이 와도 서술격이나 용언의 활용이다: 입니다, 하자, 했어요, 되면.
const Endings kCopulas = { "입니", "이에요", "예요", "이었", "였", "이거", "거든" };
const Endings kVerbs   = {
    "하", "해", "했", "할", "한", "합", "함", "되", "돼", "됐", "된", "될", "됨", "됩",
    "시키", "시켜", "시켰", "시킨", "시킬",
};

// 뒷말로 받아 주는 것들
struct Grammar {
    std::vector<const Endings *> pieces;  // 이어 붙는다
    std::vector<const Endings *> stems;   // 이것으로 시작하면 뒤는 보지 않는다
};

const Grammar kOnlyParticles = { { &kParticles, &kBriefParticles }, {} };
const Grammar kSureEndings   = { { &kParticles, &kForPeople }, { &kCopulas } };
const Grammar kAnyEndings    = { { &kParticles, &kForPeople, &kBriefParticles }, { &kCopulas } };
const Grammar kAfterLatin    = { { &kParticles, &kForPeople, &kBriefParticles, &kAffixes }, { &kCopulas } };
const Grammar kClear         = { { &kParticles, &kForPeople, &kAffixes }, { &kCopulas, &kVerbs } };
const Grammar kBrief         = { { &kParticles, &kForPeople, &kAffixes, &kBriefParticles }, { &kCopulas, &kVerbs } };
const Grammar kAnyDoubtful   = { { &kParticles, &kForPeople, &kAffixes, &kBriefParticles, &kDoubtful }, { &kCopulas, &kVerbs } };

constexpr int kSureLength = 3;  // 이보다 짧은 한글 뒤에서는 한 글자 조사가 낱말의 끝이기 쉽다: 제주 + 도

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

// coda 뒤에 오는 꼴. 「로」 는 ㄹ 받침 뒤에서도 「로」 다.
const char * form_after(const ParticlePair & pair, uint32_t coda) {
    const bool ro = std::strcmp(pair.open, "로") == 0;
    return coda == kNoCoda || (ro && coda == kRieul) ? pair.open : pair.closed;
}

// letters 의 첫 조사가 coda 에 맞는 꼴인가. 「이다」, 「이라고」 는 받침이 없어도 온다.
bool fits(std::string_view letters, uint32_t coda) {
    for (const ParticlePair & pair : kPairs) {
        const std::string_view right = form_after(pair, coda);
        const std::string_view wrong = right == pair.open ? pair.closed : pair.open;
        if (starts_with(letters, right)) {
            return true;
        }
        if (starts_with(letters, wrong)) {
            return starts_with(wrong, "이") && letters != "이";
        }
    }
    return true;
}

// 소리를 적은 글자인가: 한글, 로마자, 숫자
bool sounds(const CodePoint & c) {
    return is_syllable(c.value) || is_latin(c.value) || is_digit(c.value);
}

// 문장부호를 뺀 마지막 글자의 받침. 그것이 한글이 아니면 값이 없다.
std::optional<uint32_t> last_coda(const std::string & text) {
    const std::vector<CodePoint> chars = decode_utf8(text);
    const auto                   last  = std::find_if(chars.rbegin(), chars.rend(), sounds);
    if (last == chars.rend() || !is_syllable(last->value)) {
        return std::nullopt;
    }
    return (last->value - kFirstSyllable) % 28;
}

// letters 를 grammar 가 받아 주는 것들로 다 나눌 수 있는가
bool splits(std::string_view letters, const Grammar & grammar) {
    std::vector<bool> reach(letters.size() + 1, false);  // 앞 i 바이트를 나눌 수 있다
    reach[0] = true;
    for (size_t i = 0; i < letters.size(); ++i) {
        if (!reach[i]) {
            continue;
        }
        const std::string_view rest = letters.substr(i);
        for (const Endings * stems : grammar.stems) {
            if (std::any_of(stems->begin(), stems->end(), [&](std::string_view stem) { return starts_with(rest, stem); })) {
                return true;
            }
        }
        if (std::find(kFinal.begin(), kFinal.end(), rest) != kFinal.end()) {
            return true;
        }
        for (const Endings * pieces : grammar.pieces) {
            for (const std::string_view piece : *pieces) {
                if (starts_with(rest, piece)) {
                    reach[i + piece.size()] = true;
                }
            }
        }
    }
    return reach[letters.size()];
}

// 뒷말에서 한글만 남긴 것. 로마자, 숫자, 읽는 기호가 있으면 조사가 아니므로 값이 없다.
std::optional<std::string> hangul_of(const std::string & suffix) {
    std::string letters;
    for (const CodePoint & c : decode_utf8(suffix)) {
        if (is_syllable(c.value)) {
            letters.append(suffix, c.byte, c.size);
        } else if (is_latin(c.value) || is_digit(c.value) || symbol_name(c.value) != nullptr) {
            return std::nullopt;
        }
    }
    return letters;
}

}  // namespace

Suffix read_suffix(const std::string & suffix) {
    const std::optional<std::string> letters = hangul_of(suffix);
    if (!letters) {
        return Suffix::unknown;
    }
    return splits(*letters, kClear)       ? Suffix::clear :
           splits(*letters, kBrief)       ? Suffix::brief :
           splits(*letters, kAnyDoubtful) ? Suffix::doubtful :
                                            Suffix::unknown;
}

bool ends_before(const std::string & word, const std::string & suffix) {
    const std::optional<std::string> letters = hangul_of(suffix);
    const std::optional<uint32_t>    coda    = last_coda(word);
    if (!letters || !coda) {
        return letters && splits(*letters, kAfterLatin);
    }
    const std::vector<CodePoint> chars = decode_utf8(word);
    const auto                   size  = std::count_if(chars.begin(), chars.end(), sounds);
    return fits(*letters, *coda) && splits(*letters, size < kSureLength ? kSureEndings : kAnyEndings);
}

bool is_particle(const std::string & text) {
    const std::optional<std::string> letters = hangul_of(text);
    return letters && !letters->empty() && splits(*letters, kOnlyParticles);
}

std::string fit_particle(const std::string & suffix, const std::string & before, const std::string & after) {
    const std::optional<uint32_t> was = last_coda(before);
    const std::optional<uint32_t> now = last_coda(after);
    if (!now || read_suffix(suffix) == Suffix::unknown) {
        return suffix;
    }
    for (const ParticlePair & pair : kPairs) {
        // 읽는 법을 모르는 로마자 뒤에는 어느 꼴이든 올 수 있다: Zoom을, Figma를
        const char * from = was ? form_after(pair, *was) : starts_with(suffix, pair.open) ? pair.open : pair.closed;
        if (!starts_with(suffix, from)) {
            continue;
        }
        const std::string rest = suffix.substr(std::strlen(from));
        if (std::strcmp(from, "이") == 0 && !decode_utf8(rest).empty() && is_syllable(decode_utf8(rest)[0].value)) {
            return suffix;  // 「이다」, 「이에요」 의 「이」 는 조사가 아니다
        }
        return form_after(pair, *now) + rest;
    }
    return suffix;
}

}  // namespace mg
