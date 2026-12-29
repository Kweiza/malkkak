#include <cmath>
#include <stdexcept>

#include "check.h"
#include "speaker_cache.h"

using mg::diar::SpeakerCache;
using mg::diar::SpeakerCacheConfig;
using mg::diar::SpeakerCacheState;

namespace {

SpeakerCacheConfig model_rules(int speakers, int dim) {
    SpeakerCacheConfig c;
    c.n_speakers = speakers;
    c.embedding_dim = dim;
    c.silence_frames_per_speaker = 1;
    c.score_threshold = 0.25f;
    c.latest_boost = 0.05f;
    c.strong_boost_rate = 0.75f;
    c.weak_boost_rate = 1.5f;
    c.min_positive_rate = 0.5f;
    c.silence_embedding.assign(dim, 0.0f);
    return c;
}

// 공식 streaming_update 와 단계마다 상태가 같은지. 임베딩은 고르기만 하므로 값이 정확히 같아야 한다.
void against_official(const std::string& path) {
    Fixture f(path);
    const std::vector<int32_t> h = f.ints(8);
    const int speakers = h[0], dim = h[1], chunk = h[4], right = h[5], steps = h[7];
    SpeakerCacheConfig c = model_rules(speakers, dim);
    c.cache_frames = h[2];
    c.fifo_frames = h[3];
    c.update_period = h[6];
    c.silence_embedding = f.floats(dim);
    SpeakerCache cache(c);
    int compressions = 0;
    for (int i = 0; i < steps; ++i) {
        const std::vector<int32_t> s = f.ints(4);
        CHECK(s[0] == cache.cache_frames() + cache.fifo_frames() + chunk + right);
        const std::vector<float> embeddings = f.floats(size_t(chunk + right) * dim);
        const std::vector<float> probs = f.floats(size_t(s[0]) * speakers);
        cache.update(embeddings.data(), chunk, probs.data());
        CHECK(cache.cache_frames() == s[1]);
        CHECK(cache.fifo_frames() == s[2]);
        CHECK(cache.state().compressed == (s[3] != 0));
        CHECK(cache.state().cache == f.floats(size_t(s[1]) * dim));
        if (s[3]) {
            ++compressions;
            CHECK(cache.state().cache_probs == f.floats(size_t(s[1]) * speakers));
        }
        CHECK(cache.state().fifo == f.floats(size_t(s[2]) * dim));
    }
    CHECK(f.at_end());
    CHECK(compressions > 1);
}

void rules() {
    SpeakerCacheConfig c = model_rules(2, 1);
    c.cache_frames = 8;
    c.fifo_frames = 4;
    c.update_period = 4;
    c.silence_embedding = {-1.0f};

    SpeakerCache cache(c);
    // FIFO 에 들어갈 만큼이면 캐시는 그대로다.
    const std::vector<float> chunk{1, 2, 3, 4};
    std::vector<float> probs(8, 0.0f);
    cache.update(chunk.data(), 4, probs.data());
    CHECK(cache.cache_frames() == 0 && cache.fifo_frames() == 4);

    // 아무도 말하지 않으면 압축한 캐시는 모두 침묵 자리로 채워지고 길이는 상한을 지킨다.
    for (int i = 0; i < 5; ++i) {
        probs.assign(size_t(cache.cache_frames() + cache.fifo_frames() + 4) * 2, 0.0f);
        cache.update(chunk.data(), 4, probs.data());
        CHECK(cache.cache_frames() <= 8 && cache.fifo_frames() <= 4);
    }
    CHECK(cache.state().compressed);
    CHECK(cache.state().cache == std::vector<float>(8, -1.0f));

    const auto rejected = [&](SpeakerCacheState state) {
        try {
            cache.set_state(std::move(state));
        } catch (const std::invalid_argument&) {
            return true;
        }
        return false;
    };
    SpeakerCacheState too_long;
    too_long.cache.assign(9, 0.0f);
    too_long.cache_probs.assign(18, 0.0f);
    CHECK(rejected(too_long));
    SpeakerCacheState missing_probs;
    missing_probs.cache.assign(8, 0.0f);
    CHECK(rejected(missing_probs));
}

}  // namespace

int main(int argc, char** argv) {
    argc > 1 ? against_official(argv[1]) : rules();
    return 0;
}
