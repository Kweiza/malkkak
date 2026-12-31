#include "lexicon.h"

#include <string>
#include <string_view>
#include <unordered_set>

namespace mg::align {
namespace {

bool drop_tail(std::string_view& word, std::string_view tail) {
    if (word.size() < tail.size() || word.substr(word.size() - tail.size()) != tail) return false;
    word.remove_suffix(tail.size());
    return true;
}

template <typename Tails>
bool drop_any(std::string_view& word, const Tails& tails) {
    for (const std::string_view tail : tails) {
        if (drop_tail(word, tail)) return true;
    }
    return false;
}

constexpr std::string_view kClosing[] = {"\"", "'", ")", "”", "’"};
constexpr std::string_view kSentenceEnd[] = {".", "?", "!", "…", "。", "？", "！"};

// 「좋아요」, 「right」 처럼 제 말의 일부로도 자주 쓰는 말은 넣지 않는다. 개발 묶음에서 넣으나 빼나 결과가 같았다.
// 화자가 뚜렷한 자리에서는 이 목록에 있든 없든 결과가 같고, 겹친 자리에서만 차이가 난다.
const std::unordered_set<std::string_view>& replies() {
    static const std::unordered_set<std::string_view> words = {
        "응",   "어",     "네",     "넵",   "예",     "아",       "음",   "맞아",  "맞아요", "맞습니다",
        "그래", "그래요", "그렇죠", "그쵸", "그러게", "그러게요", "yeah", "yep",   "yes",    "yup",
        "okay", "ok",     "mmhmm",  "mhm",  "uhhuh",  "hmm",      "mm"};
    return words;
}

}  // namespace

bool ends_sentence(const char* text) {
    if (text == nullptr) return false;
    std::string_view word(text);
    while (drop_any(word, kClosing)) {
    }
    return drop_any(word, kSentenceEnd);
}

bool is_short_reply(const char* text) {
    if (text == nullptr) return false;
    std::string_view word(text);
    while (drop_any(word, kClosing) || drop_any(word, kSentenceEnd) || drop_tail(word, ",")) {
    }
    std::string plain;
    for (const char c : word) {
        if (c >= 'A' && c <= 'Z') {
            plain += static_cast<char>(c - 'A' + 'a');
        } else if (c != '-' && c != '"' && c != '\'' && c != '(') {
            plain += c;
        }
    }
    return replies().count(plain) > 0;
}

}  // namespace mg::align
