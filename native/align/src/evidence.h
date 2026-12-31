// 단어 하나가 차지한 프레임에서 화자별 근거를 잰다. 입력만 보는 순수 함수다.
#pragma once

#include <cstdint>
#include <vector>

#include "malgyeol_align.h"

namespace mg::align {

// 녹음 처음부터 센 프레임 번호 [begin, end).
struct FrameRange {
    int64_t begin = 0;
    int64_t end = 0;
};

// 녹음의 [first, first + count) 프레임. 값은 프레임 우선으로 놓여 있다.
struct FrameView {
    const float* probs = nullptr;
    int64_t first = 0;
    int64_t count = 0;
    int32_t speakers = 0;

    const float* frame(int64_t index) const { return probs + (index - first) * speakers; }
    // range 가운데 실제로 있는 프레임.
    FrameRange clip(FrameRange range) const;
};

struct Evidence {
    std::vector<float> activity;     // 화자마다 단어 동안의 평균 확률
    std::vector<float> surrounding;  // 화자마다 단어 앞뒤 1초의 평균 확률. 짧은 응답에서만 잰다
    bool speech = false;             // 문턱을 넘은 프레임이 하나라도 있다
    float overlap = 0;               // 둘 이상이 함께 말하는 프레임의 비율
    int64_t end_ms = 0;              // 뒤따르는 무음을 뺀 단어의 끝
};

// 근거를 잴 단어 하나. around 는 word 를 품는다. 짧은 응답이 아니면 둘이 같다.
struct Span {
    int64_t start_ms = 0;
    int64_t end_ms = 0;  // 전사 엔진이 준 끝
    bool cut = false;    // 너무 길어 word 를 앞부분으로 줄였다
    FrameRange word;
    FrameRange around;  // 이 프레임이 있어야 근거를 잴 수 있다
};

Span locate(const mg_align_word& word, const mg_align_config& config);

// frames 는 span.around 가운데 실제로 있는 만큼이다(녹음이 먼저 끝나면 짧다).
Evidence measure(const Span& span, const FrameView& frames, const mg_align_config& config);

}  // namespace mg::align
