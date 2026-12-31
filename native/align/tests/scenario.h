// 시험용 녹음 한 토막. 누가 언제 말했는지 적으면 화자 분리 엔진과 같은 꼴의 확률을 만든다.
#pragma once

#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <string>
#include <utility>
#include <vector>

#include "malgyeol_align.h"

#define CHECK(condition)                                                                \
    do {                                                                                \
        if (!(condition)) {                                                             \
            std::fprintf(stderr, "%s:%d: CHECK(%s)\n", __FILE__, __LINE__, #condition); \
            std::exit(1);                                                               \
        }                                                                               \
    } while (0)

struct Outcome {
    std::vector<mg_align_word_speaker> words;
    std::vector<mg_align_utterance> utterances;

    std::vector<int> speakers() const {
        std::vector<int> out;
        for (const auto& w : words) out.push_back(w.speaker);
        return out;
    }
};

class Scenario {
public:
    explicit Scenario(int64_t length_ms) {
        mg_align_default_config(&config);
        // 개발 묶음에서 한 사람만 말할 때 둘째로 큰 확률은 중앙값 0.001, 90% 지점 0.022 다.
        probs_.assign(static_cast<size_t>(length_ms / 10 * config.n_speakers), 0.005f);
    }

    Scenario& voice(int speaker, int64_t from_ms, int64_t to_ms, float probability = 0.97f) {
        for (int64_t i = from_ms / 10; i < to_ms / 10; ++i) {
            probs_[static_cast<size_t>(i * config.n_speakers + speaker)] = probability;
        }
        return *this;
    }

    Scenario& word(std::string text, int64_t start_ms, int64_t end_ms) {
        words_.push_back({std::move(text), start_ms, end_ms});
        return *this;
    }

    // chunk 가 0 이면 한 번에 넣는다.
    Outcome run(size_t chunk = 0) const {
        std::vector<mg_align_word> words;
        for (const Word& w : words_) words.push_back({w.text.c_str(), w.start_ms, w.end_ms});
        mg_align_session* session = nullptr;
        CHECK(mg_align_open(&config, words.data(), words.size(), &session) == MG_ALIGN_OK);
        const size_t n = probs_.size() / static_cast<size_t>(config.n_speakers);
        if (chunk == 0) chunk = n;
        for (size_t first = 0; first < n; first += chunk) {
            const size_t count = std::min(chunk, n - first);
            CHECK(mg_align_push_frames(session, static_cast<int64_t>(first),
                                       probs_.data() + first * static_cast<size_t>(config.n_speakers),
                                       count) == MG_ALIGN_OK);
        }
        mg_align_result* result = nullptr;
        CHECK(mg_align_finish(session, &result) == MG_ALIGN_OK);
        mg_align_close(session);

        Outcome out;
        for (size_t i = 0; i < mg_align_result_word_count(result); ++i) {
            out.words.push_back(*mg_align_result_word(result, i));
        }
        for (size_t i = 0; i < mg_align_result_utterance_count(result); ++i) {
            out.utterances.push_back(*mg_align_result_utterance(result, i));
        }
        mg_align_result_free(result);

        // 어떤 상황에서도 지키는 것: 단어 수가 그대로이고 모든 단어가 차례대로 정확히 한 발화에 든다.
        CHECK(out.words.size() == words_.size());
        int32_t next = 0;
        for (const auto& u : out.utterances) {
            CHECK(u.first_word == next && u.word_count > 0 && u.start_ms <= u.end_ms);
            for (int32_t i = next; i < next + u.word_count; ++i) {
                CHECK(out.words[static_cast<size_t>(i)].speaker == u.speaker);
            }
            next += u.word_count;
        }
        CHECK(next == static_cast<int32_t>(words_.size()));
        return out;
    }

    mg_align_config config;

private:
    struct Word {
        std::string text;
        int64_t start_ms, end_ms;
    };
    std::vector<float> probs_;
    std::vector<Word> words_;
};
