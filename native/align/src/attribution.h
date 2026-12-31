// 단어마다의 근거에 앞뒤 단어를 더해 화자를 정한다. 입력만 보는 순수 함수다.
#pragma once

#include <vector>

#include "evidence.h"

namespace mg::align {

struct WordTiming {
    int64_t start_ms = 0;
    bool ends_sentence = false;
    bool short_reply = false;
};

// words 와 evidence 는 길이와 차례가 같다.
std::vector<mg_align_word_speaker> attribute(const std::vector<WordTiming>& words,
                                             const std::vector<Evidence>& evidence,
                                             const mg_align_config& config);

}  // namespace mg::align
