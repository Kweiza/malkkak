// 자주 쓰는 단어를 실제 모델로 시험할 때 함께 쓰는 것. 어느 녹음에서도 달라질 자리가 나오게,
// 받아 적은 글에서 이웃한 두 낱말을 붙여 쓴 꼴을 등록한다.
#pragma once

#include "check.h"
#include "malgyeol_asr.h"
#include "utf8.h"

#include <cstring>
#include <string>
#include <vector>

// 뒤의 문장부호를 뗀 말. 한글로만 되어 있지 않으면 빈 글이다.
inline std::string hangul_only(const char * word) {
    std::string out;
    for (const mg::CodePoint & c : mg::decode_utf8(word)) {
        if (mg::is_syllable(c.value)) {
            out.append(word + c.byte, c.size);
        } else if (c.byte + c.size != std::strlen(word)) {
            return {};
        }
    }
    return out;
}

// 받아 적은 글에서 이웃한 두 낱말을 붙인 꼴. 두 번째 낱말의 문장부호는 뗀다.
inline std::vector<std::string> joined_pairs(const mg_asr_result * result) {
    std::vector<std::string> pairs;
    for (int32_t i = 0; i + 1 < mg_asr_result_word_count(result); ++i) {
        const char *      first = mg_asr_result_word(result, i)->text;
        const std::string head  = hangul_only(first);
        const std::string tail  = hangul_only(mg_asr_result_word(result, i + 1)->text);
        if (head == first && !tail.empty()) {
            pairs.push_back(head + tail);
        }
    }
    return pairs;
}

// 예사소리 하나를 된소리로 바꾼 말: 비슷하지만 똑같지는 않은 소리. 바꿀 것이 없으면 빈 글이다.
inline std::string slightly_off(const std::string & hangul) {
    for (const mg::CodePoint & c : mg::decode_utf8(hangul)) {
        const uint32_t onset = (c.value - mg::kFirstSyllable) / 588;
        if (onset == 0 || onset == 3 || onset == 7 || onset == 9 || onset == 12) {  // ㄱ ㄷ ㅂ ㅅ ㅈ
            const uint32_t tense = c.value + 588;
            const char     bytes[] = { static_cast<char>(0xE0 | tense >> 12), static_cast<char>(0x80 | (tense >> 6 & 0x3F)),
                                       static_cast<char>(0x80 | (tense & 0x3F)) };
            return std::string(hangul).replace(c.byte, c.size, bytes, sizeof bytes);
        }
    }
    return {};
}

// texts 를 등록한다. reads_as 가 있으면 같은 차례의 것이 별칭이다.
inline mg_asr_word_list * make_list(const std::vector<std::string> & texts, const std::vector<std::string> & reads_as = {}) {
    std::vector<const char *> readings;
    for (const std::string & reading : reads_as) {
        readings.push_back(reading.c_str());
    }
    std::vector<mg_asr_list_word> words;
    for (size_t i = 0; i < texts.size(); ++i) {
        const bool             aliased = i < readings.size();
        const mg_asr_list_word word    = { texts[i].c_str(), aliased ? &readings[i] : nullptr, aliased ? 1 : 0 };
        if (mg_asr_list_word_valid(&word) && words.size() < MG_ASR_LIST_MAX_WORDS) {
            words.push_back(word);
        }
    }
    std::printf("등록한 단어 %zu개\n", words.size());
    CHECK(!words.empty());
    mg_asr_word_list * list = nullptr;
    CHECK(mg_asr_word_list_new(words.data(), static_cast<int32_t>(words.size()), &list) == MG_ASR_OK);
    return list;
}

// 바뀐 자리의 글, 단어, 시각이 서로 맞고, 모두 되돌리면 등록하지 않았을 때의 글이다.
// 바뀐 자리의 수를 돌려준다. min_gap 은 원래 글보다 점수가 이만큼은 모자라지 않는다는 뜻이다.
// 발음 칸에 적은 그대로 받아 적힌 자리에는 그런 한도가 없다.
inline int check_changes(const mg_asr_piece & piece, const mg_asr_piece & plain, float min_gap = -20.0f) {
    CHECK(piece.begin_sample == plain.begin_sample && piece.end_sample == plain.end_sample);
    CHECK((piece.change_count == 0) == (piece.changes == nullptr));
    CHECK(plain.change_count == 0 && plain.changes == nullptr);
    const std::string text = piece.text;
    std::string       undone;
    int32_t           at        = 0;
    int32_t           next_word = 0;
    for (int32_t i = 0; i < piece.change_count; ++i) {
        const mg_asr_change & c = piece.changes[i];
        CHECK(at <= c.text_begin && c.text_begin < c.text_end && static_cast<size_t>(c.text_end) <= text.size());
        const std::string now = text.substr(static_cast<size_t>(c.text_begin), static_cast<size_t>(c.text_end - c.text_begin));
        undone += text.substr(static_cast<size_t>(at), static_cast<size_t>(c.text_begin - at)) + c.original;
        at = c.text_end;

        CHECK(c.list_index >= 0 && now != c.original && c.score_gap > min_gap);
        CHECK(c.first_word >= next_word && c.word_count > 0 && c.first_word + c.word_count <= piece.word_count);
        next_word = c.first_word + c.word_count;
        std::string joined;
        for (int32_t w = c.first_word; w < next_word; ++w) {
            joined += (joined.empty() ? "" : " ") + std::string(piece.words[w].text);
        }
        CHECK(joined == now);
        CHECK(c.start_ms == piece.words[c.first_word].start_ms && c.end_ms == piece.words[next_word - 1].end_ms);
    }
    undone += text.substr(static_cast<size_t>(at));
    CHECK(undone == plain.text);
    return piece.change_count;
}

inline void check_same_words(const mg_asr_result * a, const mg_asr_result * b, int32_t skipped_in_b = 0) {
    CHECK(mg_asr_result_word_count(a) + skipped_in_b == mg_asr_result_word_count(b));
    for (int32_t i = 0; i < mg_asr_result_word_count(a); ++i) {
        const mg_asr_word * x = mg_asr_result_word(a, i);
        const mg_asr_word * y = mg_asr_result_word(b, i + skipped_in_b);
        CHECK(std::strcmp(x->text, y->text) == 0 && x->start_ms == y->start_ms && x->end_ms == y->end_ms);
    }
}
