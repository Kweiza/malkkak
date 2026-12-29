#include "word_list.h"

#include "particles.h"
#include "utf8.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <functional>
#include <optional>
#include <set>
#include <tuple>
#include <unordered_map>
#include <utility>

namespace mg {
namespace {

// 고르는 규칙이 바뀌면 올린다. 지문에 들어가 옛 판의 결과와 섞이지 않게 한다.
constexpr const char * kRulesVersion = "1";

// 아래 값은 FLEURS Korean 의 train, dev 와 HiKE 의 소프트웨어 밖 주제에서 골랐다
// (docs/ACCURACY_REPORT.md 「자주 쓰는 단어」).
constexpr float  kSameSound         = 20.0f;  // 한글로 들은 로마자 단어: 소리가 똑같고 적는 꼴만 다르다
constexpr float  kSameSoundUnsure   = 12.0f;  // 소리는 똑같지만 남남일 수 있다: 짧은 말, 한글끼리, 더 띄어 적힌 말
constexpr float  kNearSound         = 10.0f;  // 비슷한 소리: 거리가 0 일 때
constexpr float  kNearAlias         = 8.0f;   // 별칭과 비슷한 소리. 읽는 소리를 정확히 아니 덜 봐준다
constexpr float  kNearLatin         = 5.0f;   // 모델이 로마자로 적은 말. 철자까지 가려들은 것이다
constexpr float  kPerDistance       = 25.0f;  // 거리 1 마다 깎는 값
constexpr float  kMaxDistance       = 0.25f;
constexpr float  kUnknownSuffix     = 4.0f;   // 조사로 볼 수 없는 뒷말이 붙었을 때 깎는 값
constexpr size_t kMinNearPhones     = 4;      // 이보다 짧은 말은 똑같은 소리만 받는다
constexpr size_t kMinRespacedPhones = 9;      // 더 띄어 적힌 자리를 붙일 때. 짧으면 남남인 두 낱말이기 쉽다
constexpr float  kLinkedCoda        = 0.8f;   // 받침이 뒷말에 이어져 달라진 소리에 드는 값은 이보다 작다
constexpr float  kClearlyCloser     = 0.05f;
constexpr size_t kMaxCandidates = 64;  // 글 하나에서. 넘으면 bonus 가 큰 것부터 남긴다

bool has_latin(const std::string & text) {
    return std::any_of(text.begin(), text.end(),
                       [](char c) { return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'); });
}

std::string spelling_key(const std::string & text) {
    std::string out;
    for (const char c : text) {
        if (c != ' ') {
            out += c >= 'A' && c <= 'Z' ? static_cast<char>(c + ('a' - 'A')) : c;
        }
    }
    return out;
}

// events 와 event, optimize 와 optimized 처럼 한쪽이 다른 쪽의 앞부분인 영어 낱말.
// 활용은 앞뒤 말이 정하는 것이라 모델이 들은 대로 둔다.
bool same_stem(const std::string & a, const std::string & b) {
    const std::string & shorter = a.size() < b.size() ? a : b;
    const std::string & longer  = a.size() < b.size() ? b : a;
    return shorter.size() >= 3 && longer.compare(0, shorter.size() - 1, shorter, 0, shorter.size() - 1) == 0;
}

// 소문자로만 된 낱말의 첫 글자가 대문자로 적힌 것: meeting 과 Meeting. 등록한 꼴과 같다고 본다.
bool capitalized(const std::string & heard, const std::string & want) {
    const auto lower = [](char c) { return c >= 'a' && c <= 'z'; };
    return heard.size() == want.size() && std::all_of(want.begin(), want.end(), lower) &&
           heard[0] == want[0] - ('a' - 'A') && heard.compare(1, std::string::npos, want, 1, std::string::npos) == 0;
}

size_t count_spaces(const std::string & text) {
    return static_cast<size_t>(std::count(text.begin(), text.end(), ' '));
}

// 문장이나 구가 끝난 자리를 건너는가: 「애플. 페이」
bool crosses_a_stop(const std::string & text) {
    for (size_t at = text.find(' '); at != std::string::npos; at = text.find(' ', at + 1)) {
        if (at > 0 && std::strchr(".,?!;:", text[at - 1]) != nullptr) {
            return true;
        }
    }
    return false;
}

uint64_t fnv1a(const std::string & bytes) {
    uint64_t hash = 0xcbf29ce484222325ull;
    for (const char c : bytes) {
        hash = (hash ^ static_cast<unsigned char>(c)) * 0x100000001b3ull;
    }
    return hash;
}

std::string make_fingerprint(const std::vector<ListedWord> & words) {
    if (words.empty()) {
        return {};
    }
    std::vector<std::string> lines;
    for (const ListedWord & word : words) {
        std::vector<std::string> readings = word.readings;
        std::sort(readings.begin(), readings.end());
        std::string line = word.text;
        for (const std::string & reading : readings) {
            line += '\t' + reading;
        }
        lines.push_back(std::move(line));
    }
    std::sort(lines.begin(), lines.end());
    std::string all = kRulesVersion;
    for (const std::string & line : lines) {
        all += '\n' + line;
    }
    char hex[17];
    std::snprintf(hex, sizeof hex, "%016llx", static_cast<unsigned long long>(fnv1a(all)));
    return hex;
}

// 등록한 소리 want 를 글의 소리 heard 의 앞에서부터 맞춘 값. out[j] 는 heard 의 앞 j 소리를
// 썼을 때다. worst 를 넘을 수밖에 없으면 거짓이다.
bool align_sounds(const std::vector<Phone> & want,
                  const Phone *              heard,
                  size_t                     n_heard,
                  float                      worst,
                  std::vector<float> &       out,
                  std::vector<float> &       scratch) {
    out.assign(n_heard + 1, 0.0f);
    scratch.assign(n_heard + 1, 0.0f);
    for (size_t j = 1; j <= n_heard; ++j) {
        out[j] = out[j - 1] + gap_cost(heard[j - 1], j > 1 ? &heard[j - 2] : nullptr);
    }
    for (size_t i = 1; i <= want.size(); ++i) {
        const float skip = gap_cost(want[i - 1], i > 1 ? &want[i - 2] : nullptr);
        scratch[0]       = out[0] + skip;
        float best       = scratch[0];
        for (size_t j = 1; j <= n_heard; ++j) {
            scratch[j] = std::min({ out[j - 1] + substitution_cost(want[i - 1], heard[j - 1]), out[j] + skip,
                                    scratch[j - 1] + gap_cost(heard[j - 1], j > 1 ? &heard[j - 2] : nullptr) });
            best       = std::min(best, scratch[j]);
        }
        out.swap(scratch);
        if (best > worst) {
            return false;
        }
    }
    return true;
}

}  // namespace

bool WordList::usable(const std::string & text) {
    return read_aloud(text).phones.size() >= 2;
}

WordList::WordList(std::vector<ListedWord> words) : words_(std::move(words)), fingerprint_(make_fingerprint(words_)) {
    std::set<std::pair<std::string, std::vector<std::string>>> seen;
    for (size_t i = 0; i < words_.size(); ++i) {
        if (!seen.emplace(words_[i].text, words_[i].readings).second) {
            continue;  // 앞의 것과 똑같다
        }
        const auto entry = static_cast<int32_t>(i);
        add_reading(entry, words_[i].text, Latin::as_written, false);
        add_reading(entry, words_[i].text, Latin::as_word, false);
        for (const std::string & reading : words_[i].readings) {
            add_reading(entry, reading, Latin::as_written, true);
        }
        spellings_.insert(spelling_key(words_[i].text));
    }
}

void WordList::add_reading(int32_t entry, const std::string & text, Latin latin, bool alias) {
    const ListedWord & word   = words_[static_cast<size_t>(entry)];
    std::vector<Phone> phones = read_aloud(text, latin).phones;
    const bool rough = std::any_of(phones.begin(), phones.end(), [](const Phone & p) { return p.rough; });
    const auto known = [&](const Reading & r) { return r.entry == entry && r.phones == phones; };
    // 별칭이 있으면 철자에서 어림한 소리는 쓰지 않는다
    if (phones.size() < 2 || (rough && !alias && !word.readings.empty()) ||
        std::any_of(readings_.begin(), readings_.end(), known)) {
        return;
    }
    readings_.push_back({ entry, std::move(phones), alias, rough, std::max(count_spaces(word.text), count_spaces(text)),
                          spelling_key(text), rough ? "" : write_in_hangul(text) });
}

WordList::Heard::Heard(const std::vector<std::string> & words) {
    for (const std::string & word : words) {
        begins.push_back(text.size());
        text += word;
        ends.push_back(text.size());
        text += ' ';
    }
    sounds = read_aloud(text);
}

size_t WordList::Heard::word_at(size_t byte) const {
    return static_cast<size_t>(std::upper_bound(begins.begin(), begins.end(), byte) - begins.begin()) - 1;
}

// 글의 span 이 이 읽기로 들린다고 할 때의 후보. 바꿀 까닭이 없으면 값이 없다.
std::optional<WordList::Match> WordList::judge(const Reading & reading, const Heard & in, const Span & span, float cost) const {
    const std::string   prefix = in.text.substr(in.begins[span.first], span.begin - in.begins[span.first]);
    const std::string   heard  = in.text.substr(span.begin, span.end - span.begin);
    const std::string   suffix = in.text.substr(span.end, in.ends[span.last] - span.end);
    const std::string & want   = words_[static_cast<size_t>(reading.entry)].text;

    Match m;
    m.span                 = span;
    m.written              = heard == want || capitalized(heard, want);
    m.candidate.first_word = static_cast<int32_t>(span.first);
    m.candidate.n_words    = static_cast<int32_t>(span.last - span.first + 1);
    m.candidate.entry      = reading.entry;
    if (m.written) {
        m.candidate.bonus = kSameSound;
        return m;
    }

    const std::string key          = spelling_key(heard);
    const bool        same_letters = key == spelling_key(want);
    const bool        heard_latin  = has_latin(heard);
    const bool        brief        = reading.phones.size() < kMinNearPhones;
    const bool        respaced     = count_spaces(heard) > reading.spaces;
    const Suffix      kind         = read_suffix(suffix);
    if (crosses_a_stop(heard) || (respaced && (reading.phones.size() < kMinRespacedPhones || kind > Suffix::brief))) {
        return std::nullopt;  // 「애플. 페이」, 「이 정도는」 을 「이정도는」 으로
    }
    if (!same_letters && spellings_.count(key) != 0) {
        return std::nullopt;  // 등록한 다른 단어다
    }
    if (!same_letters && has_latin(want) &&
        (kind > (brief ? Suffix::clear : Suffix::brief) ||  // 「로그인」 을 「log인」 으로
         (heard_latin && same_stem(key, spelling_key(want))))) {
        return std::nullopt;
    }

    const std::string fitted = fit_particle(suffix, heard, reading.hangul.empty() ? want : reading.hangul);
    m.candidate.text         = prefix + want + fitted;
    if (same_letters || key == reading.key || (cost == 0.0f && !reading.rough && !heard_latin)) {
        const bool sure   = (same_letters || has_latin(want) != heard_latin) && !brief && !respaced;
        m.candidate.bonus = sure ? kSameSound : kSameSoundUnsure;
    } else if (!brief) {
        const float nearest  = heard_latin ? kNearLatin : reading.alias ? kNearAlias : kNearSound;
        m.candidate.distance = cost / static_cast<float>(reading.phones.size());
        m.candidate.bonus    = nearest - kPerDistance * m.candidate.distance;
        // 들은 말이 한글이면 점수도 한글로 읽은 꼴로 매긴다. 로마자로 적은 꼴로 매기면
        // 소리가 다른 값에 글자가 바뀌는 값까지 얹힌다.
        if (!heard_latin && !reading.hangul.empty() && reading.hangul != want) {
            m.candidate.spoken = prefix + reading.hangul + fitted;
        }
    }
    m.candidate.bonus -= kind == Suffix::unknown ? kUnknownSuffix : 0.0f;
    return m.candidate.bonus > 0.0f ? std::optional<Match>(std::move(m)) : std::nullopt;
}

// 읽기마다, 글에서 시작하는 자리마다 가장 그럴듯한 끝을 고른 것. 이미 등록한 꼴로 적힌 자리도 있다.
std::vector<WordList::Match> WordList::match(const Heard & in) const {
    const Sounds &     sounds = in.sounds;
    std::vector<Match> matches;
    std::vector<float> costs, alone, scratch;
    for (size_t s = 0; s < sounds.starts.size(); ++s) {
        const Mark   start = sounds.starts[s];
        const size_t first = in.word_at(start.byte);
        if (s > 0 && in.word_at(sounds.starts[s - 1].byte) == first) {
            continue;  // 낱말의 첫소리부터만 본다
        }
        for (const Reading & reading : readings_) {
            const size_t n_want = reading.phones.size();
            const float  worst  = n_want < kMinNearPhones ? 0.0f : kMaxDistance * static_cast<float>(n_want);
            const size_t limit  = std::min(sounds.phones.size() - start.phone, n_want + n_want / 2 + 2);
            if (!align_sounds(reading.phones, &sounds.phones[start.phone], limit, worst + kLinkedCoda, costs, scratch)) {
                continue;
            }
            // 뒷말이 조사로 남는 자리에서 끊는 것이 소리가 조금 더 가까운 자리보다 낫다.
            std::optional<Match> best;
            for (size_t e = s; e < sounds.ends.size() && sounds.ends[e].phone <= start.phone + limit; ++e) {
                const Mark & end  = sounds.ends[e];
                float        cost = costs[end.phone - start.phone];
                if (end.linked && cost > 0.0f && cost <= worst + kLinkedCoda) {
                    // 로봇은[로보슨] 에서 「로봇」 만 떼어 다시 읽는다
                    const std::vector<Phone> heard = read_aloud(in.text.substr(start.byte, end.byte - start.byte)).phones;
                    align_sounds(reading.phones, heard.data(), heard.size(), INFINITY, alone, scratch);
                    cost = alone.back();
                }
                if (cost > worst) {
                    continue;
                }
                std::optional<Match> found = judge(reading, in, { first, in.word_at(end.byte - 1), start.byte, end.byte }, cost);
                if (found && (!best || found->candidate.bonus > best->candidate.bonus)) {
                    best = std::move(found);
                }
            }
            if (best) {
                matches.push_back(std::move(*best));
            }
        }
    }
    return matches;
}

std::vector<WordCandidate> WordList::find(const std::vector<std::string> & words) const {
    std::vector<Match> matches = match(Heard(words));
    // 등록한 차례와 상관없는 차례로 놓는다. 앞의 것일수록 먼저 남긴다.
    std::sort(matches.begin(), matches.end(), [&](const Match & a, const Match & b) {
        const auto order = [&](const Match & m) {
            const WordCandidate & c = m.candidate;
            return std::make_tuple(-c.bonus, c.distance, m.span.begin, m.span.end, std::cref(c.text), std::cref(c.spoken));
        };
        return order(a) < order(b);
    });
    std::unordered_map<int32_t, std::vector<const Match *>> of_entry;
    std::vector<const Match *>                              exact;
    for (const Match & m : matches) {
        of_entry[m.candidate.entry].push_back(&m);
        if (m.candidate.distance == 0.0f) {
            exact.push_back(&m);
        }
    }

    std::vector<WordCandidate> found;
    for (const Match & m : matches) {
        const WordCandidate & c = m.candidate;
        // 같은 단어가 겹친 자리에 여럿 걸리면 소리가 가장 가까운 것만 남긴다. 이미 등록한 꼴로
        // 적힌 자리도 견주어, 그 옆의 말까지 삼킨 후보를 떨어뜨린다.
        const auto closer = [&](const Match * other) {
            const bool overlaps = other->span.first <= m.span.last && m.span.first <= other->span.last;
            return other != &m && overlaps && (other->written || other->candidate.distance + kClearlyCloser < c.distance);
        };
        // 「Claude Code」 로 똑같이 들린 자리에서 「Claude」 만 바꾸지 않는다.
        const auto longer = [&](const Match * other) {
            return other->span.begin <= m.span.begin && m.span.end <= other->span.end &&
                   other->span.end - other->span.begin > m.span.end - m.span.begin;
        };
        const auto same = [&](const WordCandidate & o) {
            return o.first_word == c.first_word && o.n_words == c.n_words && o.text == c.text && o.spoken == c.spoken;
        };
        const std::vector<const Match *> & entry = of_entry[c.entry];
        if (!m.written && std::none_of(entry.begin(), entry.end(), closer) &&
            std::none_of(exact.begin(), exact.end(), longer) && std::none_of(found.begin(), found.end(), same)) {
            found.push_back(c);
            if (found.size() == kMaxCandidates) {
                break;
            }
        }
    }
    return found;
}

}  // namespace mg
