// 긴 녹음에서 들고 있는 확률이 녹음 길이에 따라 늘지 않는다.
#include <algorithm>

#include "aligner.h"
#include "scenario.h"

int main() {
    mg_align_config config;
    mg_align_default_config(&config);
    std::vector<mg_align_word> words;
    constexpr int64_t kHours = 4;
    for (int64_t t = 0; t < kHours * 3600 * 1000; t += 1500) {
        words.push_back({t % 6000 == 0 ? "네" : "단어", t, t % 9000 == 0 ? t + 1500 : t + 400});  // 가끔 끝이 늘어난다
    }
    mg::align::Aligner aligner(config, words.data(), words.size());
    const std::vector<float> chunk(static_cast<size_t>(3040 * config.n_speakers), 0.9f);
    size_t most = 0;
    while (aligner.frames_accepted() < kHours * 3600 * 100) {
        aligner.push(chunk.data(), 3040);
        most = std::max(most, aligner.frames_held());
    }
    CHECK(most <= 400);  // 단어 창 하나(최대 2초)와 짧은 응답의 앞뒤 1초
    CHECK(aligner.finish().words.size() == words.size());
    return 0;
}
