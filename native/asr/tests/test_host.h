// 밖의 encoder 를 쓰는 시험이 함께 쓰는 것. CpuEncoder 가 답을 내고, 부른 것을 세고, 정한 차례에
// 실패하거나 멈춘다.
#pragma once

#include "check.h"
#include "cpu_encoder.h"
#include "malgyeol_asr.h"
#include "test_env.h"
#include "test_pieces.h"
#include "test_wav.h"

#include <atomic>
#include <chrono>
#include <cstdio>
#include <memory>
#include <thread>
#include <vector>

using Engine = std::unique_ptr<mg_asr_engine, decltype(&mg_asr_close)>;
using Result = std::unique_ptr<mg_asr_result, decltype(&mg_asr_result_free)>;

// 밖의 encoder 흉내. 부른 것을 세고, 정한 차례에 실패하거나 멈출 때까지 붙잡는다.
struct Host {
    CpuEncoder &     cpu;
    bool             half = false;
    int              fail_at = -1;        // 몇 번째 부름에서 실패할지
    int              hold_at = -1;        // 몇 번째 부름에서 should_stop 을 기다릴지
    int              fail_at_piece = -1;  // 또는 몇 번째 조각이 든 부름에서
    int              hold_at_piece = -1;
    std::atomic<int> calls{ 0 };
    std::atomic<int> inside{ 0 };
    std::atomic<int> pieces{ 0 };
    std::atomic<bool> held{ false };

    explicit Host(CpuEncoder & encoder) : cpu(encoder) {}
};

inline bool encode(const mg_asr_encoder_piece * pieces,
                   int32_t                      n_pieces,
                   bool (*should_stop)(void *),
                   void *                stop_data,
                   mg_asr_encoder_call * call,
                   void *                user_data) {
    Host & host = *static_cast<Host *>(user_data);
    CHECK(host.inside.fetch_add(1) == 0);  // 겹쳐 불리지 않는다
    const int  turn   = host.calls.fetch_add(1);
    const auto chosen = [&](int call, int piece) {
        return turn == call || (host.pieces <= piece && piece < host.pieces + n_pieces);
    };
    bool ok = !chosen(host.fail_at, host.fail_at_piece);
    if (!ok) {
        std::snprintf(call->error, sizeof call->error, "시험으로 낸 실패");
    }
    if (chosen(host.hold_at, host.hold_at_piece)) {
        host.held = true;
        while (!should_stop(stop_data)) {
            std::this_thread::sleep_for(std::chrono::milliseconds(1));
        }
        ok = false;
    }
    for (int32_t i = 0; ok && i < n_pieces; ++i) {
        host.cpu.fill(pieces[i], host.half);
        host.pieces.fetch_add(1);
    }
    call->nodes_accelerator = 7;
    call->nodes_cpu         = 1;
    host.inside.fetch_sub(1);
    return ok;
}

inline Engine open_with(const TestEnv & env, Host & host, int batch) {
    const mg_asr_encoder encoder = { "시험", batch, host.half, encode, &host };
    mg_asr_engine *      engine  = nullptr;
    CHECK(mg_asr_open_with_encoder(env.model, &encoder, env.threads, &engine) == MG_ASR_OK);
    return Engine(engine, mg_asr_close);
}

inline Result ended(mg_asr_status status, mg_asr_result * result, mg_asr_status want) {
    // 끝내 못 푼 토막이 있는지는 음성에 달렸다. 조각을 견줄 때 함께 견준다.
    status = status == MG_ASR_TRUNCATED ? MG_ASR_OK : status;
    if (status != want) {
        std::printf("상태 %d, 바란 것 %d\n", status, want);
    }
    CHECK(status == want && result != nullptr);
    return Result(result, mg_asr_result_free);
}

inline Result run(const Engine &             engine,
                  const std::vector<float> & pcm,
                  const mg_asr_params &      params,
                  mg_asr_status              want) {
    mg_asr_result *     result = nullptr;
    const mg_asr_status status = mg_asr_transcribe_pcm(engine.get(), pcm.data(), static_cast<int64_t>(pcm.size()), &params, &result);
    return ended(status, result, want);
}

inline Result run(const Engine & engine, const WavFile & file, const mg_asr_params & params, mg_asr_status want) {
    mg_asr_result *     result = nullptr;
    const mg_asr_status status = mg_asr_transcribe_file(engine.get(), file.path().c_str(), &params, &result);
    return ended(status, result, want);
}

// `got` 이 `all` 의 first 번째 조각부터 그대로인지.
inline void check_pieces(const Result & got, const Result & all, int32_t first, int32_t count) {
    CHECK(mg_asr_result_piece_count(got.get()) == count);
    for (int32_t i = 0; i < count; ++i) {
        check_same(*mg_asr_result_piece(got.get(), i), *mg_asr_result_piece(all.get(), first + i));
    }
}
