#include "sound.h"

#include "utf8.h"

#include <algorithm>
#include <array>
#include <cstring>

namespace mg {
namespace {

using Id = Phone::Id;

constexpr int kSilentOnset = 11;  // ㅇ

bool is_upper(char c) {
    return c >= 'A' && c <= 'Z';
}

struct Syllable {
    int onset;
    int nucleus;
    int coda;
};

Syllable split(uint32_t c) {
    const int index = static_cast<int>(c - kFirstSyllable);
    return { index / 588, index / 28 % 21, index % 28 };
}

// 첫소리 19개. ㅇ 은 소리가 없어 쓰지 않는다.
constexpr std::array<Phone, 19> kOnsets = { {
    { Id::G, 0 }, { Id::G, 1 }, { Id::N }, { Id::D, 0 }, { Id::D, 1 }, { Id::R }, { Id::M }, { Id::B, 0 },
    { Id::B, 1 }, { Id::S, 0 }, { Id::S, 1 }, { Id::Ng }, { Id::J, 0 }, { Id::J, 1 }, { Id::J, 2 }, { Id::G, 2 },
    { Id::D, 2 }, { Id::B, 2 }, { Id::H },
} };

// 가운뎃소리 21개: 앞의 반모음(없으면 모음을 되풀이)과 모음. ㅐ/ㅔ, ㅙ/ㅚ/ㅞ 는 같은 소리로 본다.
// ㅢ 는 말의 첫머리에 홀로 있을 때(의사)만 제 소리가 나고 나머지는 ㅣ 다(희망, 회의).
constexpr std::array<std::pair<Id, Id>, 21> kNuclei = { {
    { Id::A, Id::A },  { Id::E, Id::E },   { Id::Y, Id::A }, { Id::Y, Id::E }, { Id::Eo, Id::Eo }, { Id::E, Id::E },
    { Id::Y, Id::Eo }, { Id::Y, Id::E },   { Id::O, Id::O }, { Id::W, Id::A }, { Id::W, Id::E },   { Id::W, Id::E },
    { Id::Y, Id::O },  { Id::U, Id::U },   { Id::W, Id::Eo }, { Id::W, Id::E }, { Id::W, Id::I },  { Id::Y, Id::U },
    { Id::Eu, Id::Eu }, { Id::Eu, Id::I }, { Id::I, Id::I },
} };
constexpr int kNucleusUi = 19;  // ㅢ
constexpr int kNucleusI  = 20;  // ㅣ

// 받침 28개를 첫소리 번호로. -1 은 없음.
struct Coda {
    int stays;       // 뒤에 모음이 올 때 제자리에 남는 소리
    int moves = -1;  // 그때 뒤 음절로 넘어가는 소리. 홑받침이면 없고 stays 가 넘어간다
    int alone = -1;  // 뒤에 모음이 오지 않을 때 남는 소리. 없으면 stays 다: 읽다 는 익다, 넓다 는 널다
};

constexpr std::array<Coda, 28> kCodas = { {
    { -1 },       { 0 },     { 1 },     { 0, 9 },   { 2 },      { 2, 12 }, { 2, 18 }, { 3 },  { 5 },  { 5, 0, 0 },
    { 5, 6, 6 },  { 5, 7 },  { 5, 9 },  { 5, 16 },  { 5, 17, 7 }, { 5, 18 }, { 6 },   { 7 },  { 7, 9 }, { 9 },
    { 10 },       { 11 },    { 12 },    { 14 },     { 15 },     { 16 },    { 17 },    { 18 },
} };

// 뒤에 모음이 오지 않는 받침의 소리: ㄱ ㄷ ㅂ 과 울림소리만 남는다.
Phone closed(Phone coda, const Phone * next) {
    const bool before_nasal = next != nullptr && (next->id == Id::N || next->id == Id::M);
    coda.force              = 0;
    switch (coda.id) {
        case Id::G: return { before_nasal ? Id::Ng : Id::G };
        case Id::B: return { before_nasal ? Id::M : Id::B };
        case Id::D:
        case Id::S:
        case Id::J:
        case Id::H: return { before_nasal ? Id::N : Id::D };
        default: return coda;
    }
}

struct Reader {
    Sounds out;

    void open(size_t byte) { out.starts.push_back({ out.phones.size(), byte }); }

    void close(size_t byte, bool linked = false) { out.ends.push_back({ out.phones.size(), byte, linked }); }

    void say(Phone phone) { out.phones.push_back(phone); }

    void hangul(const std::vector<CodePoint> & text, size_t begin, size_t end) {
        for (size_t i = begin; i < end; ++i) {
            const Syllable now = split(text[i].value);
            open(text[i].byte);
            if (now.onset != kSilentOnset) {
                say(kOnsets[static_cast<size_t>(now.onset)]);
            }
            const bool ui             = now.nucleus == kNucleusUi && (i > begin || now.onset != kSilentOnset);
            const auto [glide, vowel] = kNuclei[static_cast<size_t>(ui ? kNucleusI : now.nucleus)];
            if (glide != vowel) {
                say({ glide });
            }
            say({ vowel });
            bool linked = false;
            if (now.coda != 0) {
                const int    next_onset = i + 1 < end ? split(text[i + 1].value).onset : -1;
                const Coda & coda  = kCodas[static_cast<size_t>(now.coda)];
                const auto   onset = [](int index) { return kOnsets[static_cast<size_t>(index)]; };
                if (next_onset == kSilentOnset) {
                    const Phone last = onset(coda.moves < 0 ? coda.stays : coda.moves);
                    if (coda.moves >= 0) {
                        say(closed(onset(coda.stays), nullptr));
                    }
                    if (last.id != Id::H) {
                        say(last);
                    }
                    linked = true;
                } else {
                    const Phone last  = onset(coda.alone < 0 ? coda.stays : coda.alone);
                    const Phone alone = closed(last, nullptr);
                    say(closed(last, next_onset < 0 ? nullptr : &kOnsets[static_cast<size_t>(next_onset)]));
                    linked = !(out.phones.back() == alone);
                }
            }
            close(text[i].byte + text[i].size, linked);
        }
    }

    // 한글로 적은 읽기를 소리만 더한다. 끊는 자리는 부른 쪽이 정한다.
    void spoken(const std::string & syllables) {
        Reader                       inner;
        const std::vector<CodePoint> chars = decode_utf8(syllables);
        inner.hangul(chars, 0, chars.size());
        out.phones.insert(out.phones.end(), inner.out.phones.begin(), inner.out.phones.end());
    }

    void latin_word(const std::string & word);
};

constexpr std::array<const char *, 26> kLetterNames = {
    "에이", "비", "씨", "디", "이", "에프", "지", "에이치", "아이", "제이", "케이", "엘", "엠",
    "엔", "오", "피", "큐", "알", "에스", "티", "유", "브이", "더블유", "엑스", "와이", "지",
};

constexpr std::array<const char *, 10> kDigits = { "영", "일", "이", "삼", "사", "오", "육", "칠", "팔", "구" };

// 로마자 철자 -> 소리. 긴 것을 먼저 맞춘다. 소리는 두벌식 자모로 적고 y, w 는 반모음이다.
struct Spelling {
    const char * letters;
    const char * sounds;
};

constexpr Spelling kSpellings[] = {
    { "tion", "syen" }, { "sion", "syen" }, { "ture", "Ce" },  { "igh", "ai" },  { "tch", "Ci" }, { "sch", "suK" },
    { "ch", "C" },      { "sh", "sy" },     { "ph", "P" },     { "th", "s" },    { "ck", "K" },   { "qu", "Kw" },
    { "wh", "w" },      { "ng", "x" },      { "ee", "i" },     { "ea", "i" },    { "oo", "U" },   { "ou", "aU" },
    { "ow", "aU" },     { "oa", "o" },      { "ai", "Ei" },    { "ay", "Ei" },   { "ei", "Ei" },  { "ey", "i" },
    { "au", "o" },      { "aw", "o" },      { "er", "e" },     { "ir", "e" },    { "ur", "e" },   { "ar", "a" },
    { "or", "o" },      { "ew", "yU" },     { "ce", "sE" },    { "ci", "si" },   { "cy", "si" },  { "ge", "jE" },
    { "gi", "ji" },     { "a", "E" },       { "b", "b" },      { "c", "K" },     { "d", "d" },    { "e", "E" },
    { "f", "P" },       { "g", "g" },       { "h", "h" },      { "i", "i" },     { "j", "j" },    { "k", "K" },
    { "l", "r" },       { "m", "m" },       { "n", "n" },      { "o", "o" },     { "p", "P" },    { "q", "K" },
    { "r", "r" },       { "s", "s" },       { "t", "T" },      { "u", "e" },     { "v", "b" },    { "w", "w" },
    { "x", "gs" },      { "y", "i" },       { "z", "j" },
};

Phone sound_letter(char c) {
    switch (c) {
        case 'g': return { Id::G, 0 };
        case 'K': return { Id::G, 2 };
        case 'd': return { Id::D, 0 };
        case 'T': return { Id::D, 2 };
        case 'b': return { Id::B, 0 };
        case 'P': return { Id::B, 2 };
        case 'j': return { Id::J, 0 };
        case 'C': return { Id::J, 2 };
        case 's': return { Id::S };
        case 'h': return { Id::H };
        case 'n': return { Id::N };
        case 'm': return { Id::M };
        case 'r': return { Id::R };
        case 'x': return { Id::Ng };
        case 'y': return { Id::Y };
        case 'w': return { Id::W };
        case 'a': return { Id::A };
        case 'e': return { Id::Eo };
        case 'o': return { Id::O };
        case 'U': return { Id::U };
        case 'u': return { Id::Eu };
        case 'i': return { Id::I };
        default: return { Id::E };
    }
}

void Reader::latin_word(const std::string & word) {
    size_t end = word.size();
    if (end > 3 && word[end - 1] == 'e' && std::strchr("aeiou", word[end - 2]) == nullptr) {
        --end;  // 소리 나지 않는 끝의 e
    }
    for (size_t i = 0; i < end;) {
        const Spelling * match = nullptr;
        for (const Spelling & s : kSpellings) {
            const size_t n = std::strlen(s.letters);
            if (i + n <= end && word.compare(i, n, s.letters) == 0) {
                match = &s;
                break;
            }
        }
        for (const char * c = match->sounds; *c != '\0'; ++c) {
            Phone phone = sound_letter(*c);
            phone.rough = true;
            const bool doubled = i > 0 && word[i] == word[i - 1] && !phone.vowel();
            if (!doubled) {
                say(phone);
            }
        }
        i += std::strlen(match->letters);
    }
}

// 로마자 덩어리를 한 번에 읽는 토막으로 나눈다: OpenLineage 는 Open + Lineage, vLLM 은 v + LLM.
size_t latin_part_end(const std::string & run, size_t begin) {
    size_t i = begin + 1;
    if (is_upper(run[begin])) {
        while (i < run.size() && is_upper(run[i])) {
            ++i;
        }
        if (i - begin > 1) {
            return i < run.size() && i - begin > 2 ? i - 1 : i;
        }
    }
    while (i < run.size() && !is_upper(run[i])) {
        ++i;
    }
    return i;
}

// 글자 이름으로 읽는 토막인가: 한 글자, 모음이 없는 말, 대문자로만 쓴 말.
bool spelled_out(const std::string & part, Latin latin) {
    return part.size() == 1 || part.find_first_of("aeiouyAEIOUY") == std::string::npos ||
           (latin == Latin::as_written && std::all_of(part.begin(), part.end(), is_upper));
}

char to_lower(char c) {
    return is_upper(c) ? static_cast<char>(c + ('a' - 'A')) : c;
}

std::string letter_names(const std::string & part) {
    std::string out;
    for (const char c : part) {
        out += kLetterNames[static_cast<size_t>(to_lower(c) - 'a')];
    }
    return out;
}

std::string number_in_hangul(const std::string & digits) {
    static constexpr std::array<const char *, 4> kSmall = { "", "십", "백", "천" };
    static constexpr std::array<const char *, 3> kLarge = { "", "만", "억" };
    std::string                                  out;
    if (digits.size() > 12 || digits[0] == '0') {  // 번호처럼 한 자씩
        for (const char c : digits) {
            out += kDigits[static_cast<size_t>(c - '0')];
        }
        return out;
    }
    bool group = false;  // 이 네 자리에 0 이 아닌 숫자가 있었다
    for (size_t i = 0; i < digits.size(); ++i) {
        const size_t place = digits.size() - 1 - i;
        const int    digit = digits[i] - '0';
        if (digit != 0) {
            out += digit == 1 && place % 4 != 0 ? "" : kDigits[static_cast<size_t>(digit)];
            out += kSmall[place % 4];
            group = true;
        }
        if (place % 4 == 0 && group) {
            out += kLarge[place / 4];
            group = false;
        }
    }
    return out;
}

enum class Script { hangul, latin, digit, symbol, other };

Script script_of(uint32_t c) {
    return is_syllable(c)              ? Script::hangul :
           is_latin(c)                 ? Script::latin :
           is_digit(c)                 ? Script::digit :
           symbol_name(c) != nullptr   ? Script::symbol :
                                         Script::other;
}

std::string symbols_in_hangul(const std::string & symbols) {
    std::string out;
    for (const char c : symbols) {
        out += symbol_name(static_cast<unsigned char>(c));
    }
    return out;
}

// 글을 같은 문자끼리 이어진 덩어리로 나눠 차례로 넘긴다: fn(문자, 덩어리의 첫 글자, 끝 글자 다음).
template <typename Fn>
void for_each_run(const std::vector<CodePoint> & chars, Fn && fn) {
    for (size_t i = 0; i < chars.size();) {
        const Script script = script_of(chars[i].value);
        size_t       end    = i + 1;
        while (end < chars.size() && script_of(chars[end].value) == script) {
            ++end;
        }
        fn(script, i, end);
        i = end;
    }
}

size_t end_byte(const CodePoint & c) {
    return c.byte + c.size;
}

}  // namespace

Sounds read_aloud(const std::string & text, Latin latin) {
    const std::vector<CodePoint> chars = decode_utf8(text);
    Reader                       reader;
    for_each_run(chars, [&](Script script, size_t begin, size_t end) {
        if (script == Script::hangul) {
            reader.hangul(chars, begin, end);
        }
        if (script == Script::hangul || script == Script::other) {
            return;
        }
        const std::string run = text.substr(chars[begin].byte, end_byte(chars[end - 1]) - chars[begin].byte);
        reader.open(chars[begin].byte);
        if (script != Script::latin) {
            reader.spoken(script == Script::digit ? number_in_hangul(run) : symbols_in_hangul(run));
        }
        for (size_t at = 0; script == Script::latin && at < run.size();) {
            const size_t next = latin_part_end(run, at);
            std::string  part = run.substr(at, next - at);
            if (spelled_out(part, latin)) {
                reader.spoken(letter_names(part));
            } else {
                std::transform(part.begin(), part.end(), part.begin(), to_lower);
                reader.latin_word(part);
            }
            at = next;
        }
        reader.close(end_byte(chars[end - 1]));
    });
    return reader.out;
}

std::string write_in_hangul(const std::string & text) {
    const std::vector<CodePoint> chars = decode_utf8(text);
    std::string                  out;
    bool                         possible = true;
    for_each_run(chars, [&](Script script, size_t begin, size_t end) {
        const std::string run = text.substr(chars[begin].byte, end_byte(chars[end - 1]) - chars[begin].byte);
        if (script == Script::digit) {
            out += number_in_hangul(run);
        } else if (script == Script::symbol) {
            out += symbols_in_hangul(run);
        } else if (script == Script::latin) {
            for (size_t at = 0; at < run.size();) {
                const size_t      next = latin_part_end(run, at);
                const std::string part = run.substr(at, next - at);
                possible               = possible && spelled_out(part, Latin::as_written);
                out += letter_names(part);
                at = next;
            }
        } else {
            out += run;
        }
    });
    return possible ? out : "";
}

float substitution_cost(const Phone & a, const Phone & b) {
    if (a.id == b.id) {
        return a.force == b.force ? 0.0f : 0.2f;
    }
    if (a.vowel() != b.vowel() || a.glide() != b.glide()) {
        return 1.0f;
    }
    const auto pair = [&](Id x, Id y) { return (a.id == x && b.id == y) || (a.id == y && b.id == x); };
    if (a.vowel()) {
        if (a.rough || b.rough) {
            return 0.3f;
        }
        const bool close = pair(Id::Eo, Id::O) || pair(Id::Eo, Id::A) || pair(Id::Eo, Id::Eu) || pair(Id::Eu, Id::U) ||
                           pair(Id::Eu, Id::I) || pair(Id::O, Id::U) || pair(Id::E, Id::I) || pair(Id::E, Id::A) ||
                           pair(Id::E, Id::Eo);
        return close ? 0.5f : 0.8f;
    }
    const bool close = pair(Id::N, Id::R) || pair(Id::N, Id::M) || pair(Id::N, Id::Ng) || pair(Id::M, Id::Ng) ||
                       pair(Id::D, Id::J) || pair(Id::D, Id::S) || pair(Id::S, Id::J) || pair(Id::D, Id::R) ||
                       pair(Id::B, Id::H) || pair(Id::B, Id::M) || pair(Id::D, Id::N) || pair(Id::D, Id::B) ||
                       pair(Id::D, Id::G) || pair(Id::G, Id::H) || pair(Id::G, Id::B);
    return close ? 0.6f : 1.0f;
}

float gap_cost(const Phone & phone, const Phone * previous) {
    if (phone.id == Id::Eu || phone.glide()) {
        return 0.3f;
    }
    if (phone.id == Id::H || (previous != nullptr && previous->id == phone.id)) {
        return 0.4f;
    }
    if (phone.vowel()) {
        return phone.rough ? 0.4f : 0.8f;
    }
    return 0.8f;
}

}  // namespace mg
