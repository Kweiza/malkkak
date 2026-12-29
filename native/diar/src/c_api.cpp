#include "malgyeol_diar.h"

#include <algorithm>
#include <cstring>
#include <new>
#include <string>

#include "encoder.h"
#include "errors.h"
#include "session.h"

using mg::diar::EncoderModel;
using mg::diar::Error;
using mg::diar::Session;

struct mg_diar_model {
    std::shared_ptr<const EncoderModel> model;
};

struct mg_diar_session {
    Session session;
};

namespace {

thread_local std::string g_last_error;

mg_diar_status fail(mg_diar_status status, const char* message) {
    try {
        g_last_error = message;
    } catch (...) {
        g_last_error.clear();
    }
    return status;
}

// 예외를 상태 코드로 바꾸는 유일한 자리.
template <typename F>
mg_diar_status guarded(F&& body) {
    try {
        g_last_error.clear();
        return body();
    } catch (const Error& e) {
        return fail(e.status(), e.what());
    } catch (const std::bad_alloc&) {
        return fail(MG_DIAR_OUT_OF_MEMORY, "out of memory");
    } catch (const std::exception& e) {
        return fail(MG_DIAR_INTERNAL_ERROR, e.what());
    } catch (...) {
        return fail(MG_DIAR_INTERNAL_ERROR, "unknown error");
    }
}

mg_diar_status null_argument() {
    return fail(MG_DIAR_INVALID_ARGUMENT, "null argument");
}

mg_diar_status finished(bool done) {
    return done ? MG_DIAR_OK : fail(MG_DIAR_CANCELLED, "cancelled");
}

void copy_text(char* out, size_t capacity, const std::string& text) {
    const size_t n = std::min(capacity - 1, text.size());
    std::memcpy(out, text.data(), n);
    out[n] = '\0';
}

}  // namespace

const char* mg_diar_status_name(mg_diar_status status) {
    switch (status) {
        case MG_DIAR_OK: return "ok";
        case MG_DIAR_INVALID_ARGUMENT: return "invalid argument";
        case MG_DIAR_IO_ERROR: return "io error";
        case MG_DIAR_CANCELLED: return "cancelled";
        case MG_DIAR_FINISHED: return "finished";
        case MG_DIAR_BAD_STATE: return "bad state";
        case MG_DIAR_BUFFER_TOO_SMALL: return "buffer too small";
        case MG_DIAR_OUT_OF_MEMORY: return "out of memory";
        case MG_DIAR_INTERNAL_ERROR: return "internal error";
    }
    return "unknown";
}

const char* mg_diar_last_error(void) { return g_last_error.c_str(); }

mg_diar_status mg_diar_model_open(const char* gguf_path, mg_diar_model** out) {
    if (out) *out = nullptr;
    if (!gguf_path || !out) return null_argument();
    return guarded([&] {
        *out = new mg_diar_model{EncoderModel::load(gguf_path)};
        return MG_DIAR_OK;
    });
}

void mg_diar_model_close(mg_diar_model* model) { delete model; }

mg_diar_status mg_diar_model_get_info(const mg_diar_model* model, mg_diar_model_info* out) {
    if (!model || !out) return null_argument();
    return guarded([&] {
        const EncoderModel& m = *model->model;
        *out = {};
        out->sample_rate = m.config().sample_rate;
        out->n_speakers = m.config().n_speakers;
        out->samples_per_frame = m.mel_tables()->config().hop_length;
        copy_text(out->source_revision, sizeof out->source_revision, m.revision());
        copy_text(out->weight_type, sizeof out->weight_type, m.weight_type());
        return MG_DIAR_OK;
    });
}

mg_diar_status mg_diar_preset_config(mg_diar_preset preset, mg_diar_config* out) {
    if (!out) return null_argument();
    // cache, fifo, chunk, right context, update period, threads
    switch (preset) {
        case MG_DIAR_PRESET_OFFLINE: *out = {264, 40, 340, 40, 300, 0}; return MG_DIAR_OK;
        case MG_DIAR_PRESET_LOW_LATENCY: *out = {264, 264, 9, 4, 222, 0}; return MG_DIAR_OK;
        case MG_DIAR_PRESET_VERY_LOW_LATENCY: *out = {264, 264, 6, 2, 222, 0}; return MG_DIAR_OK;
        case MG_DIAR_PRESET_ULTRA_LOW_LATENCY: *out = {264, 264, 3, 1, 222, 0}; return MG_DIAR_OK;
    }
    return fail(MG_DIAR_INVALID_ARGUMENT, "unknown preset");
}

mg_diar_status mg_diar_session_open(const mg_diar_model* model, const mg_diar_config* config,
                                    mg_diar_session** out) {
    if (out) *out = nullptr;
    if (!model || !config || !out) return null_argument();
    return guarded([&] {
        *out = new mg_diar_session{{model->model, *config}};
        return MG_DIAR_OK;
    });
}

void mg_diar_session_close(mg_diar_session* session) { delete session; }

mg_diar_status mg_diar_push_f32(mg_diar_session* session, const float* pcm, size_t n_samples,
                                size_t* consumed) {
    if (consumed) *consumed = 0;
    if (!session || (!pcm && n_samples > 0)) return null_argument();
    return guarded([&] {
        size_t taken = 0;
        const bool done = session->session.push(pcm, n_samples, taken);
        if (consumed) *consumed = taken;
        return finished(done);
    });
}

mg_diar_status mg_diar_push_i16(mg_diar_session* session, const int16_t* pcm, size_t n_samples,
                                size_t* consumed) {
    if (consumed) *consumed = 0;
    if (!session || (!pcm && n_samples > 0)) return null_argument();
    return guarded([&] {
        float block[4096];
        size_t total = 0;
        bool done = true;
        do {
            const size_t n = std::min(sizeof block / sizeof block[0], n_samples - total);
            for (size_t i = 0; i < n; ++i) block[i] = static_cast<float>(pcm[total + i]) / 32768.0f;
            size_t taken = 0;
            done = session->session.push(block, n, taken);
            total += taken;
            if (consumed) *consumed = total;
        } while (done && total < n_samples);
        return finished(done);
    });
}

mg_diar_status mg_diar_flush(mg_diar_session* session) {
    if (!session) return null_argument();
    return guarded([&] { return finished(session->session.flush()); });
}

int64_t mg_diar_samples_accepted(const mg_diar_session* session) {
    return session ? session->session.samples_accepted() : 0;
}

int64_t mg_diar_frames_available(const mg_diar_session* session) {
    return session ? session->session.frames_available() : 0;
}

mg_diar_status mg_diar_read_frames(mg_diar_session* session, float* probs, size_t capacity_frames,
                                   int64_t* first_frame, size_t* n_frames) {
    if (n_frames) *n_frames = 0;
    if (!session || !n_frames || (!probs && capacity_frames > 0)) return null_argument();
    return guarded([&] {
        int64_t first = 0;
        *n_frames = session->session.read(probs, capacity_frames, first);
        if (first_frame) *first_frame = first;
        return MG_DIAR_OK;
    });
}

mg_diar_status mg_diar_state_size(const mg_diar_session* session, size_t* n_bytes) {
    if (!session || !n_bytes) return null_argument();
    return guarded([&] {
        *n_bytes = session->session.save().size();
        return MG_DIAR_OK;
    });
}

mg_diar_status mg_diar_state_save(const mg_diar_session* session, void* buffer, size_t capacity,
                                  size_t* n_bytes) {
    if (!session || !buffer || !n_bytes) return null_argument();
    return guarded([&] {
        const std::vector<uint8_t> state = session->session.save();
        *n_bytes = state.size();
        if (state.size() > capacity) {
            return fail(MG_DIAR_BUFFER_TOO_SMALL, "state buffer is too small");
        }
        std::memcpy(buffer, state.data(), state.size());
        return MG_DIAR_OK;
    });
}

mg_diar_status mg_diar_state_load(mg_diar_session* session, const void* buffer, size_t n_bytes) {
    if (!session || !buffer) return null_argument();
    return guarded([&] {
        session->session.load(static_cast<const uint8_t*>(buffer), n_bytes);
        return MG_DIAR_OK;
    });
}

void mg_diar_cancel(mg_diar_session* session) {
    if (session) session->session.set_cancelled(true);
}

void mg_diar_cancel_clear(mg_diar_session* session) {
    if (session) session->session.set_cancelled(false);
}
