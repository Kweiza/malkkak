// 밖의 encoder(NPU)에서 빠진 말을 다시 들을 때. 다시 들을 구간이 제 묶음을 따로 갖지 않고 다음 묶음에
// 얹혀 가는지, 그래도 글, 단어, 시각이 모델의 encoder 를 쓴 엔진과 비트까지 같은지 보고, 구간이 돌아오지
// 않은 조각을 끝난 것으로 내지 않는지 쉬기, 취소, 실패, 이어 하기로 확인한다.
//   MG_ASR_TEST_QUIET_WAV    test_rehear.cpp 와 같다. 첫 조각에 빠지는 말이 있어야 한다
#include "check.h"
#include "cpu_encoder.h"
#include "malgyeol_asr.h"
#include "pcm_source.h"
#include "test_changes.h"
#include "test_env.h"
#include "test_host.h"
#include "test_pieces.h"

#include <atomic>
#include <chrono>
#include <thread>
#include <vector>

namespace {

constexpr int     kPieces  = 6;
constexpr int     kBatch   = 2;
constexpr int64_t kPart    = 33 * mg::kSampleRate;       // 녹음에서 떼는 두 토막의 길이
constexpr int64_t kSilence = mg::kSampleRate / 5;        // 토막 앞마다 넣는 무음. 엔진이 늘 여기서 자른다
constexpr int64_t kPeriod  = kSilence + kPart;           // 그래서 조각의 길이도 이것이다

// 두 토막을 번갈아 n 샘플까지 되풀이한 녹음. 같은 조각이 여러 번 나와 encoder 를 한 번씩만 돌리면 된다.
std::vector<float> repeated(const std::vector<float> & clip, int64_t n) {
    std::vector<float> pcm;
    for (int64_t part = 0; static_cast<int64_t>(pcm.size()) < n; part = 1 - part) {
        pcm.insert(pcm.end(), kSilence, 0.0f);
        pcm.insert(pcm.end(), clip.begin() + part * kPart, clip.begin() + (part + 1) * kPart);
    }
    pcm.resize(static_cast<size_t>(n));
    return pcm;
}

// got 이 first 번째 조각부터 count 개이고, 저마다 base 의 같은 토막과 자리만 다른지.
void check_repeated(const Result & got, const Result & base, int32_t first, int32_t count) {
    CHECK(mg_asr_result_piece_count(got.get()) == count);
    for (int32_t i = 0; i < count; ++i) {
        const int32_t index = first + i;
        check_same(*mg_asr_result_piece(got.get(), i), *mg_asr_result_piece(base.get(), index % 2), index / 2 * 2 * kPeriod);
    }
}

// 조각마다 적힌 연산이 그 조각의 것인지. 몰아서 넘겨도 같은 토막은 같은 수이고, 모으면 전체와 같다.
void check_placed(const Result & got) {
    int64_t       on_cpu = 0;
    const int32_t count  = mg_asr_result_piece_count(got.get());
    for (int32_t i = 0; i < count; ++i) {
        const mg_asr_piece & piece = *mg_asr_result_piece(got.get(), i);
        CHECK(piece.nodes_cpu > 0 && piece.nodes_accelerator == 0);
        CHECK(i < 2 || piece.nodes_cpu == mg_asr_result_piece(got.get(), i - 2)->nodes_cpu);
        on_cpu += piece.nodes_cpu;
    }
    CHECK(on_cpu == mg_asr_result_stats(got.get()).nodes_cpu);
}

// 부르는 쪽이 본 것.
struct Seen {
    Host &           host;
    std::atomic<int> pieces{ 0 };
    int              steps = 0;

    explicit Seen(Host & h) : host(h) {}
};

void see_piece(const mg_asr_piece * piece, void * user_data) {
    Seen & seen = *static_cast<Seen *>(user_data);
    CHECK(piece->index == seen.pieces && piece->count == kPieces);  // 차례대로 온다
    ++seen.pieces;
}

// 끝나지 않은 조각이 있어도 조각을 풀 때마다 쉴 수 있고, 쉬는 동안에는 이미 시작한 묶음 하나 말고는 부르지 않는다.
void rest_a_while(int32_t decoded, int32_t piece_count, void * user_data) {
    Seen & seen = *static_cast<Seen *>(user_data);
    CHECK(decoded == ++seen.steps && piece_count == kPieces && seen.pieces <= decoded);
    const int before = seen.host.calls;
    std::this_thread::sleep_for(std::chrono::milliseconds(200));
    CHECK(seen.host.calls <= before + 1);
}

}  // namespace

int main() {
    const TestEnv env = test_env("MG_ASR_TEST_QUIET_WAV");
    if (!env.ready) {
        return kTestSkipped;
    }
    mg::PcmSource source;
    CHECK(source.open(env.wav, "") == mg::PcmStatus::ok);
    CHECK(source.size() >= 2 * kPart);
    const std::vector<float> clip(source.data(), source.data() + 2 * kPart);
    const std::vector<float> pcm = repeated(clip, kPieces * kPeriod);

    mg_asr_params plain = mg_asr_default_params();
    mg_asr_params on    = plain;
    on.rehear_missed    = true;

    mg_asr_engine * built = nullptr;
    CHECK(mg_asr_open(env.model, MG_ASR_BACKEND_CPU, env.threads, &built) == MG_ASR_OK);
    // 두 조각이 녹음에서와 똑같이 잘리도록 뒤를 조금 더 붙인다.
    const std::vector<float> twice = repeated(clip, 2 * kPeriod + 3 * mg::kSampleRate);
    const Result             base  = run(Engine(built, mg_asr_close), twice, on, MG_ASR_OK);
    CHECK(mg_asr_result_piece_count(base.get()) == 3);
    int windows = 0;  // 두 토막에서 다시 들은 창
    int talking = 0;  // 다시 들은 토막
    for (int32_t i = 0; i < 2; ++i) {
        const int32_t reheard = mg_asr_result_piece(base.get(), i)->reheard_count;
        windows += reheard;
        talking += reheard > 0;
    }
    CHECK(mg_asr_result_piece(base.get(), 0)->end_sample == kPeriod);
    CHECK(mg_asr_result_piece(base.get(), 0)->recovered_count > 0);
    CpuEncoder cpu(env.model, env.threads);

    int all = 0;  // encode 가 받을 조각과 창의 수

    // 따로 부르면 다시 듣는 조각마다, 곧 토막 하나에 적어도 세 번 는다. 얹어 보내면 마지막 묶음이 떠난 뒤에
    // 나온 것만 따로 간다. 두 묶음의 네 조각이고, 마지막 두 조각의 것은 함께 간다.
    {
        Host         host(cpu);
        const Engine engine = open_with(env, host, kBatch);
        const Result off    = run(engine, pcm, plain, MG_ASR_OK);
        const int    calls  = host.calls;
        const int    pieces = host.pieces;
        CHECK(mg_asr_result_piece_count(off.get()) == kPieces);

        host.calls  = 0;
        host.pieces = 0;
        Seen          seen(host);
        mg_asr_params params = on;
        params.on_piece      = see_piece;
        params.on_step       = rest_a_while;
        params.user_data     = &seen;
        const Result got     = run(engine, pcm, params, MG_ASR_OK);
        check_repeated(got, base, 0, kPieces);
        check_placed(got);
        CHECK(seen.pieces == kPieces && seen.steps == kPieces);
        std::printf("부름 %d번에서 %d번, 조각과 창 %d개에서 %d개\n", calls, host.calls.load(), pieces, host.pieces.load());
        CHECK(host.pieces == pieces + kPieces / 2 * windows);
        CHECK(calls < host.calls && host.calls <= calls + talking + 1);
        all = host.pieces;
    }

    // 자주 쓰는 단어. 묶음의 크기가 달라 구간이 다른 때에 돌아와도 같다.
    {
        mg_asr_word_list * list   = make_list(joined_pairs(base.get()));
        mg_asr_params      params = on;
        params.word_list          = list;
        Host         whole(cpu);
        const Result listed = run(open_with(env, whole, 100), twice, params, MG_ASR_OK);
        CHECK(check_changes(*mg_asr_result_piece(listed.get(), 0), *mg_asr_result_piece(base.get(), 0)) > 0);
        Host host(cpu);
        check_repeated(run(open_with(env, host, 1), pcm, params, MG_ASR_OK), listed, 0, kPieces);
        mg_asr_word_list_free(list);
    }

    // 다시 들을 구간이 든 묶음에서 실패한다. 받아 적었어도 구간을 기다리던 조각은 결과에 없다.
    {
        Host host(cpu);
        host.fail_at      = 2;  // 앞의 두 묶음에 조각 넷이 있고, 첫 조각의 구간은 셋째에 얹힌다
        const Result some = run(open_with(env, host, kBatch), pcm, on, MG_ASR_ENCODER_FAILED);
#ifndef MG_ASR_SEQUENCE_CAP
        CHECK(mg_asr_result_piece_count(some.get()) == 0);
#endif
        check_repeated(some, base, 0, mg_asr_result_piece_count(some.get()));
    }

    // 마지막 구간이 든 부름에서 실패하거나 취소한다. 그때는 모든 조각을 한 번씩 풀었고, 첫 조각의 구간은
    // 돌아와 있다. 구간까지 끝난 조각만 있고, 거기서 이어 가면 나머지가 처음부터 한 것과 같다.
    for (const bool cancel : { false, true }) {
        Host          host(cpu);
        const Engine  engine = open_with(env, host, kBatch);
        Seen          seen(host);
        mg_asr_params params = on;
        params.user_data     = &seen;
        params.on_piece      = see_piece;
        (cancel ? host.hold_at_piece : host.fail_at_piece) = all - 1;
        std::thread canceller;
        if (cancel) {
            params.cancel = mg_asr_cancel_token_new();
            canceller     = std::thread([&] {
                while (!host.held || seen.pieces < 2) {
                    std::this_thread::sleep_for(std::chrono::milliseconds(1));
                }
                mg_asr_cancel(params.cancel);
            });
        }
        const Result  some = run(engine, pcm, params, cancel ? MG_ASR_CANCELLED : MG_ASR_ENCODER_FAILED);
        const int32_t kept = mg_asr_result_piece_count(some.get());
        if (cancel) {
            canceller.join();
            mg_asr_cancel_token_free(params.cancel);
        }
        std::printf("%s 뒤 남은 조각 %d개\n", cancel ? "취소" : "실패", kept);
        CHECK(kept == seen.pieces && kept >= 2 && kept < kPieces);
        check_repeated(some, base, 0, kept);

        host.fail_at_piece    = -1;
        host.hold_at_piece    = -1;
        mg_asr_params rest    = on;
        rest.start_sample     = mg_asr_result_piece(some.get(), kept - 1)->end_sample;
        const Result finished = run(engine, pcm, rest, MG_ASR_OK);
        check_repeated(finished, base, kept, kPieces - kept);
    }

    std::puts("ok");
    return 0;
}
