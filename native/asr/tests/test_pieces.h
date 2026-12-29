// 같은 음성에서 나온 두 조각이 글, 단어, 시각, 다시 푼 토막까지 같은지.
#pragma once

#include "check.h"
#include "malgyeol_asr.h"

#include <cstring>

inline void check_same(const mg_asr_piece & a, const mg_asr_piece & b) {
    CHECK(a.begin_sample == b.begin_sample && a.end_sample == b.end_sample && a.truncated == b.truncated);
    CHECK(std::strcmp(a.text, b.text) == 0);
    CHECK(a.word_count == b.word_count && a.part_count == b.part_count);
    for (int32_t i = 0; i < a.word_count; ++i) {
        CHECK(std::strcmp(a.words[i].text, b.words[i].text) == 0);
        CHECK(a.words[i].start_ms == b.words[i].start_ms && a.words[i].end_ms == b.words[i].end_ms);
    }
    if (a.parts != nullptr) {
        CHECK(std::strcmp(a.first_text, b.first_text) == 0);
    }
    for (int32_t i = 0; i < a.part_count; ++i) {
        CHECK(a.parts[i].begin_sample == b.parts[i].begin_sample && a.parts[i].end_sample == b.parts[i].end_sample);
        CHECK(a.parts[i].failed == b.parts[i].failed && std::strcmp(a.parts[i].text, b.parts[i].text) == 0);
    }
}
