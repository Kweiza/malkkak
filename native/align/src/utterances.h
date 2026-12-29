// 화자가 정해진 단어를 발화로 묶는다. 입력만 보는 순수 함수다.
#pragma once

#include <vector>

#include "attribution.h"

namespace mg::align {

std::vector<mg_align_utterance> group_utterances(const std::vector<WordTiming>& words,
                                                 const std::vector<Evidence>& evidence,
                                                 const std::vector<mg_align_word_speaker>& speakers,
                                                 const mg_align_config& config);

}  // namespace mg::align
