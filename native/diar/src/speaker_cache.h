// Arrival-Order Speaker Cache 와 FIFO. NeMo SortformerModules.streaming_update(추론, 동기판)와
// _compress_spkcache 의 규칙을 그대로 옮긴 순수 계산이다. ggml 이나 파일을 모른다.
#pragma once

#include <cstddef>
#include <vector>

namespace mg::diar {

struct SpeakerCacheConfig {
    int n_speakers = 0;
    int embedding_dim = 0;
    int cache_frames = 0;
    int fifo_frames = 0;
    int update_period = 0;
    int silence_frames_per_speaker = 0;
    float score_threshold = 0.0f;
    float latest_boost = 0.0f;
    float strong_boost_rate = 0.0f;
    float weak_boost_rate = 0.0f;
    float min_positive_rate = 0.0f;
    std::vector<float> silence_embedding;  // embedding_dim
};

struct SpeakerCacheState {
    std::vector<float> cache;        // 프레임 x embedding_dim
    std::vector<float> cache_probs;  // 프레임 x n_speakers. 첫 압축 뒤에만 뜻이 있다
    std::vector<float> fifo;         // 프레임 x embedding_dim
    bool compressed = false;
};

class SpeakerCache {
public:
    explicit SpeakerCache(SpeakerCacheConfig config);

    int cache_frames() const { return frames(state_.cache); }
    int fifo_frames() const { return frames(state_.fifo); }
    const SpeakerCacheState& state() const { return state_; }
    // 크기가 설정과 맞지 않으면 std::invalid_argument.
    void set_state(SpeakerCacheState state);

    // chunk: chunk_frames x embedding_dim. right context 는 빼고 넘긴다.
    // probs: 방금 [cache | fifo | chunk] 로 추론한 80 ms 확률, 프레임 x n_speakers.
    void update(const float* chunk, int chunk_frames, const float* probs);

private:
    int frames(const std::vector<float>& embeddings) const {
        return static_cast<int>(embeddings.size() / config_.embedding_dim);
    }
    void compress(std::vector<float> embeddings, std::vector<float> probs);

    SpeakerCacheConfig config_;
    SpeakerCacheState state_;
};

}  // namespace mg::diar
