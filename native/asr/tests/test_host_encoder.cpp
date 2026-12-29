// encoder 를 밖에서 받는 길(mg_asr_open_with_encoder). 모델의 encoder 를 쓴 엔진과 글, 단어,
// 시각, 다시 푼 토막이 비트까지 같은지 보고, 이어하기, 취소, 쉬기, 실패를 확인한다.
// 출력 한도를 작게 잡아(CMakeLists.txt) 다시 푸는 토막도 밖의 encoder 를 거치게 한다.
#include "check.h"
#include "cpu_encoder.h"
#include "malgyeol_asr.h"
#include "pcm_source.h"
#include "test_changes.h"
#include "test_env.h"
#include "test_pieces.h"

#include <atomic>
#include <chrono>
#include <cstring>
#include <memory>
#include <string>
#include <thread>
#include <vector>

namespace {

using Engine = std::unique_ptr<mg_asr_engine, decltype(&mg_asr_close)>;
using Result = std::unique_ptr<mg_asr_result, decltype(&mg_asr_result_free)>;

// 밖의 encoder 흉내. 부른 것을 세고, 정한 차례에 실패하거나 멈출 때까지 붙잡는다.
struct Host {
    CpuEncoder &     cpu;
    bool             half    = false;
    int              fail_at = -1;  // 몇 번째 부름에서 실패할지
    int              hold_at = -1;  // 몇 번째 부름에서 should_stop 을 기다릴지
    std::atomic<int> calls{ 0 };
    std::atomic<int> inside{ 0 };
    std::atomic<int> pieces{ 0 };
    std::atomic<bool> held{ false };
};

bool encode(const mg_asr_encoder_piece * pieces,
            int32_t                      n_pieces,
            bool (*should_stop)(void *),
            void *                stop_data,
            mg_asr_encoder_call * call,
            void *                user_data) {
    Host & host = *static_cast<Host *>(user_data);
    CHECK(host.inside.fetch_add(1) == 0);  // 겹쳐 불리지 않는다
    const int turn = host.calls.fetch_add(1);
    bool      ok   = turn != host.fail_at;
    if (!ok) {
        std::snprintf(call->error, sizeof call->error, "시험으로 낸 실패");
    }
    if (turn == host.hold_at) {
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

Engine open_with(const TestEnv & env, Host & host, int batch) {
    const mg_asr_encoder encoder = { "시험", batch, host.half, encode, &host };
    mg_asr_engine *      engine  = nullptr;
    CHECK(mg_asr_open_with_encoder(env.model, &encoder, env.threads, &engine) == MG_ASR_OK);
    return Engine(engine, mg_asr_close);
}

Result run(const Engine & engine, const std::vector<float> & pcm, const mg_asr_params & params, mg_asr_status want) {
    mg_asr_result * result = nullptr;
    mg_asr_status   status = mg_asr_transcribe_pcm(engine.get(), pcm.data(), static_cast<int64_t>(pcm.size()), &params, &result);
    // 끝내 못 푼 토막이 있는지는 음성에 달렸다. 조각을 견줄 때 함께 견준다.
    status = status == MG_ASR_TRUNCATED ? MG_ASR_OK : status;
    if (status != want) {
        std::printf("상태 %d, 바란 것 %d\n", status, want);
    }
    CHECK(status == want && result != nullptr);
    return Result(result, mg_asr_result_free);
}

// `got` 이 `all` 의 first 번째 조각부터 그대로인지.
void check_pieces(const Result & got, const Result & all, int32_t first, int32_t count) {
    CHECK(mg_asr_result_piece_count(got.get()) == count);
    for (int32_t i = 0; i < count; ++i) {
        check_same(*mg_asr_result_piece(got.get(), i), *mg_asr_result_piece(all.get(), first + i));
    }
}

}  // namespace

int main() {
    const TestEnv env = test_env();
    if (!env.ready) {
        return kTestSkipped;
    }
    mg::PcmSource source;
    CHECK(source.open(env.wav, "") == mg::PcmStatus::ok);
    CHECK(source.size() >= 20 * mg::kSampleRate);
    std::vector<float> pcm;
    constexpr auto     kSamples = static_cast<size_t>(72 * mg::kSampleRate);  // 세 조각
    while (pcm.size() < kSamples) {
        pcm.insert(pcm.end(), source.data(), source.data() + source.size());
    }
    pcm.resize(kSamples);

    const mg_asr_params plain = mg_asr_default_params();
    mg_asr_engine *     built = nullptr;
    CHECK(mg_asr_open(env.model, MG_ASR_BACKEND_CPU, env.threads, &built) == MG_ASR_OK);
    const Engine  cpu_engine(built, mg_asr_close);
    const Result  all    = run(cpu_engine, pcm, plain, MG_ASR_OK);
    const int32_t pieces = mg_asr_result_piece_count(all.get());
    CHECK(pieces == 3);
    int redone = 0;  // 다시 푼 토막
    for (int32_t i = 0; i < pieces; ++i) {
        redone += mg_asr_result_piece(all.get(), i)->part_count;
    }
    std::printf("조각 %d개, 다시 푼 토막 %d개\n", pieces, redone);
    CHECK(redone > 0);
    const mg_asr_encoder_report own = mg_asr_result_encoder(all.get());
    CHECK(std::strcmp(own.device, "cpu") == 0 && !own.is_host && own.batches == 0 && own.error == nullptr);

    CpuEncoder cpu(env.model, env.threads);
    int        split_again = -1;  // 다시 풀다가 또 나눈 토막. 나누기 전에도 한 번 encode 를 거친다. 묶음 크기와 상관없다

    // 묶음 크기가 어떻든 글, 단어, 시각, 토막이 비트까지 같다.
    for (const int batch : { 2, 1, 100 }) {
        Host         host{ cpu };
        const Engine engine = open_with(env, host, batch);
        const Result got    = run(engine, pcm, plain, MG_ASR_OK);
        check_pieces(got, all, 0, pieces);
        CHECK(std::strcmp(mg_asr_result_text(got.get()), mg_asr_result_text(all.get())) == 0);
        const mg_asr_encoder_report report = mg_asr_result_encoder(got.get());
        CHECK(std::strcmp(report.device, "시험") == 0 && report.is_host && report.error == nullptr);
        CHECK(report.batches == host.calls && report.pieces == host.pieces && report.encode_ms > 0);
        CHECK(report.nodes_accelerator == 7 * report.batches && report.nodes_cpu == report.batches);
        const int extra = host.pieces - pieces - redone;  // 다시 푼 토막도 모두 왔다
        CHECK(host.calls > (pieces + batch - 1) / batch && extra >= 0 && (split_again < 0 || extra == split_again));
        split_again = extra;
        std::printf("묶음 %d: 부름 %d번, 조각과 토막 %d개\n", batch, host.calls.load(), host.pieces.load());
    }

    // FP16 으로 받아도 글이 같다.
    {
        Host host{ cpu };
        host.half           = true;
        const Engine engine = open_with(env, host, 2);
        const Result got    = run(engine, pcm, plain, MG_ASR_OK);
        CHECK(std::strcmp(mg_asr_result_text(got.get()), mg_asr_result_text(all.get())) == 0);
        CHECK(mg_asr_result_word_count(got.get()) == mg_asr_result_word_count(all.get()));
    }

    // 자주 쓰는 단어는 decoder 로 다시 채점하므로 encoder 가 어디에 있든 같은 자리가 같게 바뀐다.
    {
        mg_asr_word_list * list   = make_list(joined_pairs(all.get()));
        mg_asr_params      params = plain;
        params.word_list          = list;
        const Result listed       = run(cpu_engine, pcm, params, MG_ASR_OK);
        Host         host{ cpu };
        const Engine engine = open_with(env, host, 2);
        const Result got    = run(engine, pcm, params, MG_ASR_OK);
        check_pieces(got, listed, 0, pieces);
        int changed = 0;
        for (int32_t i = 0; i < pieces; ++i) {
            changed += check_changes(*mg_asr_result_piece(got.get(), i), *mg_asr_result_piece(all.get(), i));
        }
        std::printf("자주 쓰는 단어로 바뀐 자리 %d개\n", changed);
        CHECK(changed > 0);
        mg_asr_word_list_free(list);
    }

    // 앞서 도는 묶음은 하나뿐이다. on_piece 에서 쉬면 새 묶음이 시작하지 않는다.
    {
        struct Rest {
            Host * host;
            int    pauses = 0;
            int    redone = 0;  // 여기까지 다시 푼 토막과, 또 나눈 토막 모두. 저마다 한 번씩 부른다
        };
        Host          host{ cpu };
        const Engine  engine = open_with(env, host, 1);
        Rest          rest{ &host, 0, split_again };
        mg_asr_params params = plain;
        params.user_data     = &rest;
        params.on_piece      = [](const mg_asr_piece * piece, void * user_data) {
            Rest & r = *static_cast<Rest *>(user_data);
            r.redone += piece->part_count;
            std::this_thread::sleep_for(std::chrono::milliseconds(300));
            CHECK(r.host->calls <= (piece->index + 1) + 1 + r.redone);
            ++r.pauses;
        };
        check_pieces(run(engine, pcm, params, MG_ASR_OK), all, 0, pieces);
        CHECK(rest.pauses == pieces);
    }

    // 도중에 실패하면 그 앞까지와 까닭이 오고, 거기서부터 CPU 로 이어 가면 처음부터 CPU 로 한 것과 같다.
    {
        Host host{ cpu };
        host.fail_at        = 0;
        const Engine engine = open_with(env, host, 2);
        const Result none   = run(engine, pcm, plain, MG_ASR_ENCODER_FAILED);
        CHECK(mg_asr_result_piece_count(none.get()) == 0);
        CHECK(std::strcmp(mg_asr_result_encoder(none.get()).error, "시험으로 낸 실패") == 0);

        // 엔진은 그대로 다시 쓸 수 있다. 뒤 두 조각만 이어서 한다.
        mg_asr_params params = plain;
        params.start_sample  = mg_asr_result_piece(all.get(), pieces - 2)->begin_sample;
        host.fail_at         = -1;
        const Result tail = run(engine, pcm, params, MG_ASR_OK);
        check_pieces(tail, all, pieces - 2, 2);
        CHECK(mg_asr_result_encoder(tail.get()).error == nullptr);
    }
    {
        // 첫 조각이 다시 풀리는 데 든 부름 뒤에 온 것, 곧 뒤 조각의 묶음에서 실패하게 한다.
        Host          host{ cpu };
        const Engine  engine = open_with(env, host, 1);
        mg_asr_params params = plain;
        params.user_data     = &host;
        params.on_piece      = [](const mg_asr_piece * piece, void * user_data) {
            Host & h = *static_cast<Host *>(user_data);
            if (piece->index == 0) {
                h.fail_at = h.calls + 1;  // 둘째 조각은 이미 돌았거나 돌고 있다
            }
        };
        const Result  some  = run(engine, pcm, params, MG_ASR_ENCODER_FAILED);
        const int32_t kept  = mg_asr_result_piece_count(some.get());
        CHECK(kept >= 1 && kept < pieces);
        check_pieces(some, all, 0, kept);
        mg_asr_params rest = plain;
        rest.start_sample  = mg_asr_result_piece(some.get(), kept - 1)->end_sample;
        check_pieces(run(cpu_engine, pcm, rest, MG_ASR_OK), all, kept, pieces - kept);
    }

    // encoder 를 기다리는 동안, 받아 적는 동안, 다시 푸는 토막이 앞서 도는 묶음 뒤에서 차례를 기다리는 동안의
    // 취소. 돌아온 뒤에는 encode 안에 아무도 없다.
    int redone_at = 0;
    while (mg_asr_result_piece(all.get(), redone_at)->part_count == 0) {
        ++redone_at;
    }
    CHECK(redone_at + 1 < pieces);
    struct Cancel {
        int    hold;      // 이 부름은 멈추라고 할 때까지 돌아오지 않는다
        double after_ms;  // 그 부름이 시작한 뒤 취소할 때까지
    };
    // 토막을 다시 풀기 시작할 만큼 기다린다. 묶음이 붙잡혀 있으니 더 기다려도 그 자리에 머문다.
    const double until_redo = mg_asr_result_stats(all.get()).decode_ms / 2;
    for (const Cancel & plan : { Cancel{ 0, 0 }, Cancel{ 1, 0 }, Cancel{ redone_at + 1, until_redo } }) {
        Host host{ cpu };
        host.hold_at         = plan.hold;
        const Engine  engine = open_with(env, host, 1);
        mg_asr_params params = plain;
        params.cancel        = mg_asr_cancel_token_new();
        std::thread canceller([&] {
            while (!host.held) {
                std::this_thread::sleep_for(std::chrono::milliseconds(1));
            }
            std::this_thread::sleep_for(std::chrono::duration<double, std::milli>(plan.after_ms));
            mg_asr_cancel(params.cancel);
        });
        const Result got = run(engine, pcm, params, MG_ASR_CANCELLED);
        canceller.join();
        mg_asr_cancel_token_free(params.cancel);
        CHECK(host.inside == 0 && mg_asr_result_encoder(got.get()).error == nullptr);
        check_pieces(got, all, 0, mg_asr_result_piece_count(got.get()));
        CHECK(mg_asr_result_piece_count(got.get()) < pieces);
    }

    // 버퍼에 담기며 글자 가운데서 잘린 까닭도 온전한 UTF-8 로 온다.
    {
        const mg_asr_encoder wordy = { "시험", 1, false,
                                       [](const mg_asr_encoder_piece *, int32_t, bool (*)(void *), void *,
                                          mg_asr_encoder_call * call, void *) {
                                           for (size_t i = 0; i < sizeof call->error - 1; ++i) {
                                               call->error[i] = "긴"[i % 3];
                                           }
                                           return false;
                                       },
                                       nullptr };
        mg_asr_engine * opened = nullptr;
        CHECK(mg_asr_open_with_encoder(env.model, &wordy, env.threads, &opened) == MG_ASR_OK);
        const Engine      engine(opened, mg_asr_close);
        const Result      none  = run(engine, pcm, plain, MG_ASR_ENCODER_FAILED);
        const std::string error = mg_asr_result_encoder(none.get()).error;
        CHECK(error.size() == 510 && error.substr(507) == "긴");
    }

    // 잘못된 인자
    const mg_asr_encoder bad    = { "시험", 0, false, encode, nullptr };
    mg_asr_engine *      engine = nullptr;
    CHECK(mg_asr_open_with_encoder(env.model, &bad, 0, &engine) == MG_ASR_INVALID_ARGUMENT && engine == nullptr);
    CHECK(mg_asr_open_with_encoder(env.model, nullptr, 0, &engine) == MG_ASR_INVALID_ARGUMENT);
    std::puts("ok");
    return 0;
}
