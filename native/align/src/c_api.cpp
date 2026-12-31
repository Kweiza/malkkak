#include "malgyeol_align.h"

#include <memory>
#include <new>

#include "aligner.h"

struct mg_align_session {
    mg_align_config config;
    mg::align::Aligner aligner;
    bool finished = false;
};

struct mg_align_result {
    mg::align::Result value;
};

namespace {

// 녹음 한 해치보다 긴 시각은 잘못된 값이다. 프레임 번호를 곱할 때 넘치지 않게 여기서 막는다.
constexpr int64_t kLatestMs = int64_t{366} * 24 * 3600 * 1000;

bool valid(const mg_align_config& c) {
    return c.n_speakers >= 2 && c.n_speakers <= 64 && c.frame_us >= 1000 && c.frame_us <= 1000000 &&
           c.active_probability > 0 && c.active_probability < 1 && c.silence_break_ms >= 0 &&
           c.activity_floor >= 1e-6f && c.activity_floor < 1 && c.switch_cost >= 0 &&
           c.switch_cost <= 20 && c.reply_focus >= 0 && c.reply_focus <= 1 && c.context_ms > 0 && c.uncertain_below >= 0 &&
           c.uncertain_below <= 1 && c.overlap_share >= 0 && c.overlap_share < 1 && c.utterance_gap_ms > 0;
}

bool valid(const mg_align_word& w) {
    return w.start_ms >= 0 && w.start_ms <= w.end_ms && w.end_ms <= kLatestMs;
}

bool valid(const float* probs, size_t count) {
    for (size_t i = 0; i < count; ++i) {
        if (!(probs[i] >= 0.0f && probs[i] <= 1.0f)) return false;  // NaN 도 여기서 걸린다
    }
    return true;
}

template <typename Body>
mg_align_status guarded(Body body) {
    try {
        return body();
    } catch (const std::bad_alloc&) {
        return MG_ALIGN_OUT_OF_MEMORY;
    } catch (...) {
        return MG_ALIGN_INTERNAL_ERROR;
    }
}

template <typename T>
const T* at(const std::vector<T>& items, size_t index) {
    return index < items.size() ? &items[index] : nullptr;
}

}  // namespace

const char* mg_align_status_name(mg_align_status status) {
    switch (status) {
        case MG_ALIGN_OK: return "ok";
        case MG_ALIGN_INVALID_ARGUMENT: return "invalid argument";
        case MG_ALIGN_NOT_CONTIGUOUS: return "frames are not contiguous";
        case MG_ALIGN_FINISHED: return "already finished";
        case MG_ALIGN_OUT_OF_MEMORY: return "out of memory";
        case MG_ALIGN_INTERNAL_ERROR: return "internal error";
    }
    return "unknown";
}

void mg_align_default_config(mg_align_config* out) {
    if (out == nullptr) return;
    mg_align_config c{};
    c.n_speakers = 8;
    c.frame_us = 10000;
    c.active_probability = 0.5f;
    c.silence_break_ms = 200;
    c.activity_floor = 0.01f;
    c.switch_cost = 1.5f;
    c.reply_focus = 0.8f;
    c.context_ms = 1000;
    c.uncertain_below = 0.7f;
    c.overlap_share = 0.3f;
    c.utterance_gap_ms = 1500;
    *out = c;
}

mg_align_status mg_align_open(const mg_align_config* config, const mg_align_word* words, size_t n_words,
                              mg_align_session** out) {
    if (out == nullptr) return MG_ALIGN_INVALID_ARGUMENT;
    *out = nullptr;
    if (config == nullptr || !valid(*config) || (words == nullptr && n_words > 0) || n_words > INT32_MAX) {
        return MG_ALIGN_INVALID_ARGUMENT;
    }
    for (size_t i = 0; i < n_words; ++i) {
        if (!valid(words[i])) return MG_ALIGN_INVALID_ARGUMENT;
    }
    return guarded([&] {
        *out = new mg_align_session{*config, mg::align::Aligner(*config, words, n_words)};
        return MG_ALIGN_OK;
    });
}

void mg_align_close(mg_align_session* session) { delete session; }

mg_align_status mg_align_push_frames(mg_align_session* session, int64_t first_frame, const float* probs,
                                     size_t n_frames) {
    if (session == nullptr || (probs == nullptr && n_frames > 0)) return MG_ALIGN_INVALID_ARGUMENT;
    if (session->finished) return MG_ALIGN_FINISHED;
    if (first_frame != session->aligner.frames_accepted()) return MG_ALIGN_NOT_CONTIGUOUS;
    if (!valid(probs, n_frames * static_cast<size_t>(session->config.n_speakers))) return MG_ALIGN_INVALID_ARGUMENT;
    return guarded([&] {
        session->aligner.push(probs, n_frames);
        return MG_ALIGN_OK;
    });
}

int64_t mg_align_frames_accepted(const mg_align_session* session) {
    return session == nullptr ? 0 : session->aligner.frames_accepted();
}

mg_align_status mg_align_finish(mg_align_session* session, mg_align_result** out) {
    if (out == nullptr) return MG_ALIGN_INVALID_ARGUMENT;
    *out = nullptr;
    if (session == nullptr) return MG_ALIGN_INVALID_ARGUMENT;
    if (session->finished) return MG_ALIGN_FINISHED;
    // 실패해도 끝난 것으로 둔다. 남은 단어를 근거 없음으로 재 둔 뒤라 확률을 더 받으면 결과가 틀린다.
    session->finished = true;
    return guarded([&] {
        auto result = std::make_unique<mg_align_result>();
        result->value = session->aligner.finish();
        *out = result.release();
        return MG_ALIGN_OK;
    });
}

size_t mg_align_result_word_count(const mg_align_result* result) {
    return result == nullptr ? 0 : result->value.words.size();
}

const mg_align_word_speaker* mg_align_result_word(const mg_align_result* result, size_t index) {
    return result == nullptr ? nullptr : at(result->value.words, index);
}

size_t mg_align_result_utterance_count(const mg_align_result* result) {
    return result == nullptr ? 0 : result->value.utterances.size();
}

const mg_align_utterance* mg_align_result_utterance(const mg_align_result* result, size_t index) {
    return result == nullptr ? nullptr : at(result->value.utterances, index);
}

void mg_align_result_free(mg_align_result* result) { delete result; }
