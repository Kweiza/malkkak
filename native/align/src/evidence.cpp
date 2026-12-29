#include "evidence.h"

#include <algorithm>
#include <initializer_list>

#include "lexicon.h"

namespace mg::align {
namespace {

// 이보다 짧은 단어(길이 0 포함)는 가운데를 두고 이만큼 넓혀 본다. 한 음절 길이다.
constexpr int64_t kShortestMs = 100;
// 단어 하나를 이보다 길게 말하지 않는다. 더 긴 것은 끝이 늘어난 시각이다.
constexpr int64_t kLongestMs = 2000;
// 짧은 응답의 앞뒤로 이만큼을 본다. 단어에 붙은 kEdgeMs 는 경계가 조금 어긋난 것일 수 있어 뺀다.
constexpr int64_t kAroundMs = 1000;
constexpr int64_t kEdgeMs = 100;

int64_t to_frame(int64_t ms, const mg_align_config& config) { return ms * 1000 / config.frame_us; }

int64_t silence_break_frames(const mg_align_config& config) {
    return std::max<int64_t>(1, to_frame(config.silence_break_ms, config));
}

int count_active(const float* probs, int32_t speakers, float threshold) {
    return static_cast<int>(std::count_if(probs, probs + speakers, [&](float p) { return p > threshold; }));
}

// 단어는 시작 쪽에 붙어 있다. 말이 시작된 뒤 silence_break_ms 만큼 끊기면 그 앞까지만 단어로 본다.
// 끝이 무음까지 늘어난 단어가 뒤에 나오는 다른 사람의 말을 제 근거로 삼지 않게 한다.
// 아무도 말하지 않는다고 본 단어면 빈 구간이다.
FrameRange spoken_part(FrameRange word, const FrameView& frames, const mg_align_config& config) {
    const int64_t longest_break = silence_break_frames(config);
    FrameRange spoken{word.begin, word.begin};
    int64_t last = -1;
    for (int64_t i = word.begin; i < word.end; ++i) {
        if (count_active(frames.frame(i), frames.speakers, config.active_probability) == 0) {
            if (last >= 0 && i - last >= longest_break) break;
            continue;
        }
        if (last < 0) spoken.begin = i;
        last = i;
    }
    if (last >= 0) spoken.end = last + 1;
    return spoken;
}

// 화자마다 ranges 안의 평균 확률.
std::vector<float> average(const FrameView& frames, std::initializer_list<FrameRange> ranges) {
    std::vector<float> out(static_cast<size_t>(frames.speakers), 0.0f);
    int64_t n = 0;
    for (const FrameRange& range : ranges) {
        for (int64_t i = range.begin; i < range.end; ++i, ++n) {
            const float* p = frames.frame(i);
            for (size_t k = 0; k < out.size(); ++k) out[k] += p[k];
        }
    }
    for (float& v : out) v /= static_cast<float>(std::max<int64_t>(n, 1));
    return out;
}

}  // namespace

FrameRange FrameView::clip(FrameRange range) const {
    const int64_t begin = std::clamp(range.begin, first, first + count);
    return {begin, std::clamp(range.end, begin, first + count)};
}

Span locate(const mg_align_word& word, const mg_align_config& config) {
    int64_t begin = word.start_ms;
    int64_t end = std::min(word.end_ms, word.start_ms + kLongestMs);
    Span out;
    out.start_ms = word.start_ms;
    out.end_ms = word.end_ms;
    out.cut = end < word.end_ms;
    if (end - begin < kShortestMs) {
        begin = std::max<int64_t>(0, (begin + end - kShortestMs) / 2);
        end = begin + kShortestMs;
    }
    out.word.begin = to_frame(begin, config);
    out.word.end = std::max(out.word.begin + 1, (end * 1000 + config.frame_us - 1) / config.frame_us);
    out.around = out.word;
    if (is_short_reply(word.text)) {
        const int64_t reach = to_frame(kAroundMs, config);
        out.around = {std::max<int64_t>(0, out.word.begin - reach), out.word.end + reach};
    }
    return out;
}

Evidence measure(const Span& span, const FrameView& frames, const mg_align_config& config) {
    Evidence out;
    out.end_ms = std::min(span.end_ms, span.start_ms + kLongestMs);
    const FrameRange word = frames.clip(span.word);
    const FrameRange spoken = spoken_part(word, frames, config);
    out.speech = spoken.end > spoken.begin;
    // 문턱을 넘은 프레임이 없어도 낮은 확률이 한 사람에게 쏠려 있으면 그것도 근거다.
    const FrameRange used = out.speech ? spoken : word;
    out.activity = average(frames, {used});
    if (out.speech) {
        int64_t together = 0;
        for (int64_t i = used.begin; i < used.end; ++i) {
            together += count_active(frames.frame(i), frames.speakers, config.active_probability) > 1;
        }
        out.overlap = static_cast<float>(together) / static_cast<float>(used.end - used.begin);
        // 줄인 구간의 끝까지 말이 이어졌으면 정말로 길게 말한 단어다. 그때는 끝을 당기지 않는다.
        const bool goes_on = span.cut && word.end - spoken.end < silence_break_frames(config);
        out.end_ms = goes_on ? span.end_ms
                             : std::clamp(spoken.end * config.frame_us / 1000, span.start_ms, span.end_ms);
    }
    if (span.around.end > span.word.end) {
        const int64_t edge = to_frame(kEdgeMs, config);
        out.surrounding = average(frames, {frames.clip({span.around.begin, word.begin - edge}),
                                           frames.clip({word.end + edge, span.around.end})});
    }
    return out;
}

}  // namespace mg::align
