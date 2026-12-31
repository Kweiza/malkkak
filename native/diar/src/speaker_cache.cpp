#include "speaker_cache.h"

#include <algorithm>
#include <cmath>
#include <limits>
#include <stdexcept>
#include <utility>

namespace mg::diar {
namespace {

constexpr float kDisabled = -std::numeric_limits<float>::infinity();

// torch.topk(sorted=False) 가 CPU 에서 고르는 것과 같은 count 개 번호(ATen TopKImpl.h).
// 겹쳐 말한 프레임은 두 화자 자리에 함께 뽑혀 캐시에 똑같은 프레임이 두 벌 생기므로 동점이 흔하다.
// 동점에서 무엇이 뽑히는지는 이 알고리즘이 정하니, 공식 결과와 맞추려면 알고리즘도 같아야 한다.
std::vector<int> top_indices(const std::vector<float>& values, int count) {
    using Entry = std::pair<float, int>;
    std::vector<Entry> queue(values.size());
    for (size_t i = 0; i < values.size(); ++i) queue[i] = {values[i], static_cast<int>(i)};
    const auto larger = [](const Entry& a, const Entry& b) { return a.first > b.first; };
    std::vector<int> picked;
    if (count < 1) return picked;
    if (static_cast<size_t>(count) * 64 <= queue.size()) {
        std::partial_sort(queue.begin(), queue.begin() + count, queue.end(), larger);
    } else {
        std::nth_element(queue.begin(), queue.begin() + count - 1, queue.end(), larger);
    }
    picked.reserve(count);
    for (int i = 0; i < count; ++i) picked.push_back(queue[i].second);
    return picked;
}

}  // namespace

SpeakerCache::SpeakerCache(SpeakerCacheConfig config) : config_(std::move(config)) {
    const SpeakerCacheConfig& c = config_;
    if (c.n_speakers < 1 || c.embedding_dim < 1 || c.fifo_frames < 0 || c.update_period < 1 ||
        c.silence_frames_per_speaker < 0 ||
        c.cache_frames < (1 + c.silence_frames_per_speaker) * c.n_speakers ||
        c.silence_embedding.size() != static_cast<size_t>(c.embedding_dim)) {
        throw std::invalid_argument("speaker cache: invalid configuration");
    }
}

void SpeakerCache::set_state(SpeakerCacheState state) {
    const size_t dim = config_.embedding_dim;
    const size_t cache_frames = state.cache.size() / dim;
    const bool ok = state.cache.size() % dim == 0 && state.fifo.size() % dim == 0 &&
                    cache_frames <= static_cast<size_t>(config_.cache_frames) &&
                    state.fifo.size() / dim <= static_cast<size_t>(config_.fifo_frames) &&
                    state.cache_probs.size() == cache_frames * config_.n_speakers;
    if (!ok) throw std::invalid_argument("speaker cache: state does not match configuration");
    state_ = std::move(state);
}

void SpeakerCache::update(const float* chunk, int chunk_frames, const float* probs) {
    const int dim = config_.embedding_dim;
    const int spk = config_.n_speakers;
    const int cache_now = cache_frames();
    const int fifo_now = fifo_frames();

    // FIFO 확률은 이번 추론에서 새로 나온 값을 쓴다.
    std::vector<float>& fifo = state_.fifo;
    fifo.insert(fifo.end(), chunk, chunk + static_cast<size_t>(chunk_frames) * dim);
    if (fifo_now + chunk_frames <= config_.fifo_frames) return;

    int pop = std::max(config_.update_period, chunk_frames - config_.fifo_frames + fifo_now);
    pop = std::min(pop, fifo_now + chunk_frames);

    const auto popped_end = fifo.begin() + static_cast<std::ptrdiff_t>(pop) * dim;
    std::vector<float> cache = std::move(state_.cache);
    cache.insert(cache.end(), fifo.begin(), popped_end);
    fifo.erase(fifo.begin(), popped_end);

    // 첫 압축 전에는 캐시 프레임의 확률도 이번 추론 값으로 갈아 끼운다.
    std::vector<float> cache_probs =
        state_.compressed ? std::move(state_.cache_probs)
                          : std::vector<float>(probs, probs + static_cast<size_t>(cache_now) * spk);
    const float* popped_probs = probs + static_cast<size_t>(cache_now) * spk;
    cache_probs.insert(cache_probs.end(), popped_probs,
                       popped_probs + static_cast<size_t>(pop) * spk);

    if (cache_now + pop > config_.cache_frames) {
        compress(std::move(cache), std::move(cache_probs));
    } else {
        state_.cache = std::move(cache);
        state_.cache_probs = std::move(cache_probs);
    }
}

void SpeakerCache::compress(std::vector<float> embeddings, std::vector<float> probs) {
    const int dim = config_.embedding_dim;
    const int spk = config_.n_speakers;
    const int keep = config_.cache_frames;
    const int silence = config_.silence_frames_per_speaker;
    const int n = static_cast<int>(embeddings.size() / dim);

    const int per_speaker = keep / spk - silence;
    const int strong = static_cast<int>(std::floor(per_speaker * double(config_.strong_boost_rate)));
    const int weak = static_cast<int>(std::floor(per_speaker * double(config_.weak_boost_rate)));
    const int min_positive =
        static_cast<int>(std::floor(per_speaker * double(config_.min_positive_rate)));
    const float log_half = static_cast<float>(std::log(0.5));

    // 화자마다 [프레임 점수 n 개 | 침묵 자리 silence 개]. 침묵 자리는 늘 뽑히도록 +inf 다.
    const int stride = n + silence;
    std::vector<float> scores(static_cast<size_t>(stride) * spk,
                              std::numeric_limits<float>::infinity());
    std::vector<float> column(n);
    std::vector<float> log_rest(static_cast<size_t>(n) * spk);
    std::vector<float> log_rest_sum(n, 0.0f);
    for (int t = 0; t < n; ++t) {
        for (int s = 0; s < spk; ++s) {
            const float rest = std::log(std::max(1.0f - probs[size_t(t) * spk + s],
                                                 config_.score_threshold));
            log_rest[size_t(t) * spk + s] = rest;
            log_rest_sum[t] += rest;
        }
    }
    for (int s = 0; s < spk; ++s) {
        int positive = 0;
        for (int t = 0; t < n; ++t) {
            const float p = probs[size_t(t) * spk + s];
            const float score = std::log(std::max(p, config_.score_threshold)) -
                                log_rest[size_t(t) * spk + s] + log_rest_sum[t] - log_half;
            column[t] = p > 0.5f ? score : kDisabled;
            positive += column[t] > 0.0f;
        }
        for (int t = 0; t < n; ++t) {
            // 겹친 말이 많은 프레임은 그 화자의 깨끗한 프레임이 넉넉할 때만 버린다.
            if (positive >= min_positive && !(column[t] > 0.0f)) column[t] = kDisabled;
            if (t >= keep) column[t] += config_.latest_boost;
        }
        for (int t : top_indices(column, std::min(strong, n))) column[t] -= 2.0f * log_half;
        for (int t : top_indices(column, std::min(weak, n))) column[t] -= log_half;
        std::copy(column.begin(), column.end(), scores.begin() + static_cast<std::ptrdiff_t>(stride) * s);
    }

    std::vector<int> picked = top_indices(scores, keep);
    // 버려진 자리는 맨 뒤로 보내고 나머지는 (화자, 시간) 순서를 지킨다.
    constexpr int kEmpty = std::numeric_limits<int>::max();
    for (int& i : picked) {
        if (scores[i] == kDisabled) i = kEmpty;
    }
    std::sort(picked.begin(), picked.end());

    state_.cache.assign(static_cast<size_t>(keep) * dim, 0.0f);
    state_.cache_probs.assign(static_cast<size_t>(keep) * spk, 0.0f);
    for (int i = 0; i < keep; ++i) {
        const int t = picked[i] == kEmpty ? n : picked[i] % stride;
        const bool is_silence = t >= n;
        const float* source =
            is_silence ? config_.silence_embedding.data() : embeddings.data() + size_t(t) * dim;
        std::copy(source, source + dim, state_.cache.begin() + static_cast<std::ptrdiff_t>(i) * dim);
        if (!is_silence) {
            std::copy_n(probs.begin() + static_cast<std::ptrdiff_t>(t) * spk, spk,
                        state_.cache_probs.begin() + static_cast<std::ptrdiff_t>(i) * spk);
        }
    }
    state_.compressed = true;
}

}  // namespace mg::diar
