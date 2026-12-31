#include "aligner.h"

#include <algorithm>

#include "lexicon.h"

namespace mg::align {
namespace {

// 큰 조각이 와도 한 번에 이만큼씩만 복사한다. 단어가 없는 구간은 들고 있지 않는다.
constexpr int64_t kCopyFrames = 4096;

}  // namespace

Aligner::Aligner(const mg_align_config& config, const mg_align_word* words, size_t n_words)
    : config_(config), evidence_(n_words) {
    timings_.reserve(n_words);
    pending_.reserve(n_words);
    for (size_t i = 0; i < n_words; ++i) {
        timings_.push_back({words[i].start_ms, ends_sentence(words[i].text), is_short_reply(words[i].text)});
        pending_.push_back({i, locate(words[i], config)});
    }
    std::stable_sort(pending_.begin(), pending_.end(), [](const Pending& a, const Pending& b) {
        return a.span.around.begin < b.span.around.begin;
    });
}

void Aligner::push(const float* probs, size_t n_frames) {
    for (int64_t left = static_cast<int64_t>(n_frames); left > 0;) {
        const int64_t n = std::min(left, kCopyFrames);
        append(probs, n);
        measure_ready(false);
        drop_unneeded();
        probs += n * config_.n_speakers;
        left -= n;
    }
}

Result Aligner::finish() {
    measure_ready(true);
    Result out;
    out.words = attribute(timings_, evidence_, config_);
    out.utterances = group_utterances(timings_, evidence_, out.words, config_);
    return out;
}

void Aligner::append(const float* probs, int64_t n_frames) {
    buffer_.insert(buffer_.end(), probs, probs + n_frames * config_.n_speakers);
    accepted_ += n_frames;
}

void Aligner::measure_ready(bool at_end) {
    const FrameView held{buffer_.data(), buffer_first_, accepted_ - buffer_first_, config_.n_speakers};
    for (; next_ < pending_.size(); ++next_) {
        const Pending& pending = pending_[next_];
        if (!at_end && pending.span.around.end > accepted_) return;
        evidence_[pending.word] = measure(pending.span, held, config_);
    }
}

void Aligner::drop_unneeded() {
    const int64_t needed =
        next_ < pending_.size() ? std::min(pending_[next_].span.around.begin, accepted_) : accepted_;
    buffer_.erase(buffer_.begin(), buffer_.begin() + (needed - buffer_first_) * config_.n_speakers);
    buffer_first_ = needed;
}

}  // namespace mg::align
