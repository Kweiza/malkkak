// 확률 조각을 받아 단어마다 필요한 프레임만 잠깐 들고 있다가 근거를 재고, 끝에 화자와 발화를 정한다.
#pragma once

#include <vector>

#include "utterances.h"

namespace mg::align {

struct Result {
    std::vector<mg_align_word_speaker> words;
    std::vector<mg_align_utterance> utterances;
};

class Aligner {
public:
    Aligner(const mg_align_config& config, const mg_align_word* words, size_t n_words);

    void push(const float* probs, size_t n_frames);
    int64_t frames_accepted() const { return accepted_; }
    size_t frames_held() const { return buffer_.size() / static_cast<size_t>(config_.n_speakers); }
    Result finish();

private:
    struct Pending {
        size_t word;
        Span span;
    };

    void append(const float* probs, int64_t n_frames);
    void measure_ready(bool at_end);
    void drop_unneeded();

    mg_align_config config_;
    std::vector<WordTiming> timings_;
    std::vector<Evidence> evidence_;
    std::vector<Pending> pending_;  // 필요한 프레임이 시작하는 순
    size_t next_ = 0;               // pending_ 에서 아직 근거를 재지 않은 첫 단어
    std::vector<float> buffer_;  // 녹음의 [buffer_first_, accepted_) 프레임
    int64_t buffer_first_ = 0;
    int64_t accepted_ = 0;
};

}  // namespace mg::align
