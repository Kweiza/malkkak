// 빠진 말 다시 듣기(mg_asr_params.rehear_missed)를 실제 모델로 본다. 빠지는 말이 있는 녹음이 따로 있어야 한다.
//   MG_ASR_TEST_QUIET_WAV    작은 목소리가 빠지는 16 kHz WAV, 70초 이상. bench/asr/quiet_sets.py 의 tune-faint
// 출력 한도를 작게 잡아 한 번 더 빌드한 것(CMakeLists.txt)은 다시 푼 토막 안에서도 되찾는지 본다.
#include "check.h"
#include "cpu_encoder.h"
#include "malgyeol_asr.h"
#include "pcm_source.h"
#include "test_changes.h"
#include "test_env.h"
#include "test_pieces.h"
#include "test_wav.h"

#include <chrono>
#include <cstring>
#include <memory>
#include <string>
#include <thread>
#include <vector>

namespace {

using Engine = std::unique_ptr<mg_asr_engine, decltype(&mg_asr_close)>;
using Result = std::unique_ptr<mg_asr_result, decltype(&mg_asr_result_free)>;

Engine opened(const TestEnv & env, mg_asr_backend backend) {
    mg_asr_engine * engine = nullptr;
    CHECK(mg_asr_open(env.model, backend, env.threads, &engine) == MG_ASR_OK);
    return Engine(engine, mg_asr_close);
}

Result ended(mg_asr_status status, mg_asr_result * result) {
    CHECK(status == MG_ASR_OK || status == MG_ASR_TRUNCATED || status == MG_ASR_CANCELLED);
    return Result(result, mg_asr_result_free);
}

Result run(const Engine & engine, const std::vector<float> & pcm, const mg_asr_params & params) {
    mg_asr_result *     result = nullptr;
    const mg_asr_status status = mg_asr_transcribe_pcm(engine.get(), pcm.data(), static_cast<int64_t>(pcm.size()), &params, &result);
    return ended(status, result);
}

Result run(const Engine & engine, const WavFile & file, const mg_asr_params & params) {
    mg_asr_result *     result = nullptr;
    const mg_asr_status status = mg_asr_transcribe_file(engine.get(), file.path().c_str(), &params, &result);
    return ended(status, result);
}

// 되찾은 말을 빼면 끄고 돌린 조각과 글, 단어, 시각이 같고, 되찾은 말은 3초 이상 비었던 자리를 넘지 않는다.
// 되찾은 단어 수를 돌려준다.
int check_recovered(const mg_asr_piece & piece, const mg_asr_piece & plain) {
    CHECK(piece.begin_sample == plain.begin_sample && piece.end_sample == plain.end_sample);
    CHECK(plain.recovered == nullptr && plain.recovered_count == 0);
    CHECK(plain.reheard_count == 0 && plain.reheard_samples == 0);
    CHECK((piece.recovered_count == 0) == (piece.recovered == nullptr));
    CHECK(piece.reheard_samples >= piece.reheard_count * 3 * mg::kSampleRate);
    CHECK(piece.recovered_count <= piece.reheard_count);

    std::string rest  = piece.text;
    int32_t     words = 0;
    for (int32_t i = piece.recovered_count - 1; i >= 0; --i) {
        const mg_asr_recovered & r = piece.recovered[i];
        CHECK(0 <= r.text_begin && r.text_begin < r.text_end && static_cast<size_t>(r.text_end) <= rest.size());
        const auto  begin = static_cast<size_t>(r.text_begin);
        const auto  size  = static_cast<size_t>(r.text_end) - begin;
        std::string joined;
        for (int32_t w = r.first_word; w < r.first_word + r.word_count; ++w) {
            joined += (joined.empty() ? "" : " ") + std::string(piece.words[w].text);
        }
        CHECK(rest.compare(begin, size, joined) == 0);
        rest.erase(begin, size);
        rest.erase(begin < rest.size() ? begin : begin - (begin > 0), 1);  // 함께 들어온 빈칸
        CHECK(r.start_ms == piece.words[r.first_word].start_ms);
        CHECK(r.end_ms == piece.words[r.first_word + r.word_count - 1].end_ms);
        words += r.word_count;
    }
    CHECK(rest == plain.text);
    for (int32_t w = 1; w < piece.word_count; ++w) {
        CHECK(piece.words[w - 1].start_ms <= piece.words[w].start_ms);
    }
    CHECK(piece.word_count == plain.word_count + words);

    int32_t k = 0;  // plain 의 단어
    int32_t i = 0;
    for (int32_t w = 0; w < piece.word_count; ++w) {
        if (i < piece.recovered_count && w == piece.recovered[i].first_word) {
            const int64_t from = k > 0 ? plain.words[k - 1].end_ms : plain.begin_sample * 1000 / mg::kSampleRate;
            const int64_t to   = k < plain.word_count ? plain.words[k].start_ms : plain.end_sample * 1000 / mg::kSampleRate;
            CHECK(to - from >= 3000);
            CHECK(from <= piece.recovered[i].start_ms && piece.recovered[i].end_ms <= to);
            w += piece.recovered[i++].word_count - 1;
            continue;
        }
        CHECK(std::strcmp(piece.words[w].text, plain.words[k].text) == 0);
        CHECK(piece.words[w].start_ms == plain.words[k].start_ms && piece.words[w].end_ms == plain.words[k].end_ms);
        ++k;
    }
    CHECK(k == plain.word_count && i == piece.recovered_count);
    return words;
}

void check_pieces(const Result & got, const Result & all, int32_t first) {
    CHECK(mg_asr_result_piece_count(got.get()) + first <= mg_asr_result_piece_count(all.get()));
    for (int32_t i = 0; i < mg_asr_result_piece_count(got.get()); ++i) {
        check_same(*mg_asr_result_piece(got.get(), i), *mg_asr_result_piece(all.get(), first + i));
    }
}

// 하는 동안 여러 때에 취소한다. 하던 조각은 버리고 끝난 조각만 그대로 남는다.
void check_cancel(const Engine & engine, const std::vector<float> & pcm, mg_asr_params params, const Result & full) {
    int stopped_early = 0;
    for (const double when : { 0.15, 0.3, 0.45, 0.6 }) {
        params.cancel = mg_asr_cancel_token_new();
        std::thread canceller([&] {
            std::this_thread::sleep_for(
                std::chrono::duration<double, std::milli>(mg_asr_result_stats(full.get()).total_ms * when));
            mg_asr_cancel(params.cancel);
        });
        const Result stopped = run(engine, pcm, params);
        canceller.join();
        mg_asr_cancel_token_free(params.cancel);
        check_pieces(stopped, full, 0);
        stopped_early += mg_asr_result_piece_count(stopped.get()) < mg_asr_result_piece_count(full.get());
    }
    CHECK(stopped_early > 0);
}

}  // namespace

int main() {
    const TestEnv env = test_env("MG_ASR_TEST_QUIET_WAV");
    if (!env.ready) {
        return kTestSkipped;
    }
    constexpr int64_t  kSamples = 70 * mg::kSampleRate;
    std::vector<float> pcm      = read_wav(env.wav, kSamples);
    pcm.resize(static_cast<size_t>(kSamples));
    const WavFile file(pcm);  // 다시 들을 자리도 파일에서 읽는다

    const Engine  engine = opened(env, env.backend);
    mg_asr_params params = mg_asr_default_params();
    CHECK(!params.rehear_missed);
    const Result plain   = run(engine, pcm, params);
    params.rehear_missed = true;
    const Result  full   = run(engine, pcm, params);
    const int32_t pieces = mg_asr_result_piece_count(full.get());
    CHECK(pieces >= 2 && pieces == mg_asr_result_piece_count(plain.get()));
    int     words    = 0;
    int     in_parts = 0;
    int64_t reheard  = 0;
    for (int32_t i = 0; i < pieces; ++i) {
        const mg_asr_piece & piece = *mg_asr_result_piece(full.get(), i);
        const int            found = check_recovered(piece, *mg_asr_result_piece(plain.get(), i));
        int32_t              parts = 0;
        for (int32_t k = 0; k < piece.part_count; ++k) {
            parts += piece.parts[k].word_count;
        }
        CHECK(piece.part_count == 0 || parts == piece.word_count);
        words += found;
        in_parts += piece.part_count > 0 ? found : 0;
        reheard += piece.reheard_samples;
    }
    std::printf("조각 %d개, 다시 들은 %.1f초, 되찾은 단어 %d개, 다시 푼 조각에서 %d개\n", pieces,
                static_cast<double>(reheard) / mg::kSampleRate, words, in_parts);
    CHECK(words > 0);
#ifdef MG_ASR_SEQUENCE_CAP
    CHECK(in_parts > 0);
#endif

    // 끄면 앞서 켰던 엔진에서도 그대로다.
    params.rehear_missed = false;
    check_pieces(run(engine, pcm, params), plain, 0);
    params.rehear_missed = true;

    // 이어하기.
    params.start_sample = mg_asr_result_piece(full.get(), 0)->end_sample;
    const Result tail   = run(engine, file, params);
    CHECK(mg_asr_result_piece_count(tail.get()) == pieces - 1);
    check_pieces(tail, full, 1);
    params.start_sample = 0;

    // 자주 쓰는 단어. 되찾은 말에서도 바뀌고, 모두 되돌리면 등록하지 않은 글이다.
    mg_asr_word_list * list = make_list(joined_pairs(full.get()));
    params.word_list        = list;
    const Result listed     = run(engine, pcm, params);
    params.word_list        = nullptr;
    mg_asr_word_list_free(list);
    int changed = 0;
    for (int32_t i = 0; i < pieces; ++i) {
        const mg_asr_piece & piece = *mg_asr_result_piece(listed.get(), i);
        check_changes(piece, *mg_asr_result_piece(full.get(), i));
        for (int32_t k = 0; k < piece.change_count; ++k) {
            for (int32_t r = 0; r < piece.recovered_count; ++r) {
                const int32_t from = piece.recovered[r].first_word;
                const int32_t at   = piece.changes[k].first_word;
                changed += from <= at && at < from + piece.recovered[r].word_count;
            }
        }
    }
    std::printf("되찾은 말에서 바뀐 자리 %d개\n", changed);
    CHECK(changed > 0);

    check_cancel(engine, pcm, params, full);

    // 밖의 encoder. 다음 조각의 encoder 가 앞서 도는 동안에도 다시 듣는다. 글은 CPU 엔진과 비트까지 같다.
    const Result         own     = run(opened(env, MG_ASR_BACKEND_CPU), pcm, params);
    CpuEncoder           cpu(env.model, env.threads);
    const mg_asr_encoder encoder = { "시험", 1, false,
                                     [](const mg_asr_encoder_piece * in, int32_t n, bool (*)(void *), void *,
                                        mg_asr_encoder_call *, void * user_data) {
                                         for (int32_t i = 0; i < n; ++i) {
                                             static_cast<CpuEncoder *>(user_data)->fill(in[i], false);
                                         }
                                         return true;
                                     },
                                     &cpu };
    mg_asr_engine *      built   = nullptr;
    CHECK(mg_asr_open_with_encoder(env.model, &encoder, env.threads, &built) == MG_ASR_OK);
    const Engine hosted(built, mg_asr_close);
    const Result outside = run(hosted, file, params);
    CHECK(mg_asr_result_piece_count(own.get()) == pieces && mg_asr_result_piece_count(outside.get()) == pieces);
    check_pieces(outside, own, 0);
    int32_t windows = 0;
    int32_t found   = 0;
    for (int32_t i = 0; i < pieces; ++i) {
        windows += mg_asr_result_piece(own.get(), i)->reheard_count;
        found += mg_asr_result_piece(own.get(), i)->recovered_count;
    }
    std::printf("밖의 encoder: 다시 들은 창 %d개, 되찾은 곳 %d개, 받은 조각과 창 %d개\n", windows, found,
                mg_asr_result_encoder(outside.get()).pieces);
    CHECK(found > 0 && mg_asr_result_encoder(outside.get()).pieces >= pieces + windows);
    check_cancel(hosted, pcm, params, outside);

    std::puts("ok");
    return 0;
}
