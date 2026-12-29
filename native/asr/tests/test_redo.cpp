// 한도에 걸린 조각을 더 짧게 나눠 다시 푸는 길. 엔진 소스를 함께 빌드하며 출력 한도를
// 아주 작게 잡아(CMakeLists.txt 의 MG_ASR_SEQUENCE_CAP) 다시 풀어 되는 토막과 끝내 안
// 되는 토막이 보통 말에서도 나오게 한다. 환경변수는 test_env.h 에 있다.
#include "check.h"
#include "malgyeol_asr.h"
#include "pcm_source.h"
#include "test_changes.h"
#include "test_env.h"

#include <chrono>
#include <cstring>
#include <string>
#include <thread>
#include <vector>

namespace {

// 토막의 시작이 10 ms 눈금에 안 맞으면 단어 시각이 그만큼 이를 수 있다.
constexpr int64_t kFrame = mg::kSampleRate / 100;

struct Totals {
    int         pieces = 0;
    int         solved = 0;
    int         failed = 0;
    std::string text;
};

void append(std::string & joined, const char * text) {
    if (*text != '\0') {
        joined += joined.empty() ? "" : " ";
        joined += text;
    }
}

int64_t sample_of(int64_t ms) {
    return ms * mg::kSampleRate / 1000;
}

void on_piece(const mg_asr_piece * piece, void * user_data) {
    Totals & totals = *static_cast<Totals *>(user_data);
    ++totals.pieces;
    append(totals.text, piece->text);
    if (piece->parts == nullptr) {  // 한 번에 풀린 조각
        CHECK(piece->part_count == 0 && piece->first_text == nullptr && !piece->truncated);
        return;
    }

    // 처음 결과는 따로 남고, 토막은 조각을 빈틈없이 덮는다. 단어는 저마다 제 토막 안에 있다.
    CHECK(piece->part_count > 0 && std::strlen(piece->first_text) > 0);
    std::string solved;
    int64_t     at     = piece->begin_sample;
    int32_t     word   = 0;
    int         failed = 0;
    for (int32_t i = 0; i < piece->part_count; ++i) {
        const mg_asr_part & part = piece->parts[i];
        CHECK(part.begin_sample == at && part.end_sample > at);
        at = part.end_sample;
        if (part.failed) {
            ++failed;
            CHECK(part.word_count == 0 && std::strlen(part.text) > 0);
            continue;
        }
        append(solved, part.text);
        CHECK(word + part.word_count <= piece->word_count);
        for (const int32_t end = word + part.word_count; word < end; ++word) {
            const mg_asr_word & w = piece->words[word];
            CHECK(sample_of(w.start_ms) >= part.begin_sample - kFrame && w.end_ms >= w.start_ms);
            CHECK(sample_of(w.end_ms) <= part.end_sample);
        }
    }
    CHECK(at == piece->end_sample);
    CHECK(word == piece->word_count);
    CHECK(solved == piece->text);
    CHECK(piece->truncated == (failed > 0));
    totals.failed += failed;
    totals.solved += piece->part_count - failed;
}

void check_same(const mg_asr_piece & a, const mg_asr_piece & b) {
    CHECK(a.begin_sample == b.begin_sample && a.end_sample == b.end_sample && a.truncated == b.truncated);
    CHECK(std::strcmp(a.text, b.text) == 0);
    CHECK(a.word_count == b.word_count && a.part_count == b.part_count);
    for (int32_t i = 0; i < a.word_count; ++i) {
        CHECK(std::strcmp(a.words[i].text, b.words[i].text) == 0);
        CHECK(a.words[i].start_ms == b.words[i].start_ms && a.words[i].end_ms == b.words[i].end_ms);
    }
    if (a.parts != nullptr) {
        CHECK(std::strcmp(a.first_text, b.first_text) == 0);
    }
    for (int32_t i = 0; i < a.part_count; ++i) {
        CHECK(a.parts[i].begin_sample == b.parts[i].begin_sample && a.parts[i].end_sample == b.parts[i].end_sample);
        CHECK(a.parts[i].failed == b.parts[i].failed && std::strcmp(a.parts[i].text, b.parts[i].text) == 0);
    }
}

}  // namespace

int main() {
    const TestEnv env = test_env();
    if (!env.ready) {
        return kTestSkipped;
    }
    mg_asr_engine * engine = nullptr;
    CHECK(mg_asr_open(env.model, env.backend, env.threads, &engine) == MG_ASR_OK);

    // 같은 녹음을 세 번 이어 두 조각 이상이 되게 한다. 뒤 조각의 시각까지 보려는 것이다.
    mg::PcmSource source;
    CHECK(source.open(env.wav, "") == mg::PcmStatus::ok);
    CHECK(source.size() >= 20 * mg::kSampleRate);
    std::vector<float> pcm;
    for (int i = 0; i < 3; ++i) {
        pcm.insert(pcm.end(), source.data(), source.data() + source.size());
    }
    const auto n = static_cast<int64_t>(pcm.size());

    Totals        totals;
    mg_asr_params params = mg_asr_default_params();
    params.on_piece      = on_piece;
    params.user_data     = &totals;
    mg_asr_result * all  = nullptr;
    CHECK(mg_asr_transcribe_pcm(engine, pcm.data(), n, &params, &all) == MG_ASR_TRUNCATED);
    std::printf("조각 %d개, 다시 풀린 토막 %d개, 못 푼 토막 %d개\n", totals.pieces, totals.solved, totals.failed);
    CHECK(totals.pieces >= 2 && totals.solved > 0 && totals.failed > 0);
    CHECK(totals.text == mg_asr_result_text(all));

    // 결과에 남은 조각은 콜백으로 받은 것과 같다.
    Totals kept;
    for (int32_t i = 0; i < mg_asr_result_piece_count(all); ++i) {
        on_piece(mg_asr_result_piece(all, i), &kept);
    }
    CHECK(kept.text == totals.text && kept.solved == totals.solved && kept.failed == totals.failed);

    // 첫 조각의 끝에서 이어 해도 나머지 조각이 토막까지 같다.
    Totals rest;
    params.user_data        = &rest;
    params.start_sample     = mg_asr_result_piece(all, 0)->end_sample;
    mg_asr_result * resumed = nullptr;
    const mg_asr_status status = mg_asr_transcribe_pcm(engine, pcm.data(), n, &params, &resumed);
    CHECK(status == MG_ASR_OK || status == MG_ASR_TRUNCATED);
    CHECK(mg_asr_result_piece_count(resumed) == mg_asr_result_piece_count(all) - 1);
    for (int32_t i = 0; i < mg_asr_result_piece_count(resumed); ++i) {
        check_same(*mg_asr_result_piece(resumed, i), *mg_asr_result_piece(all, i + 1));
    }
    mg_asr_result_free(resumed);

    // 다시 푼 토막에도 자주 쓰는 단어가 쓰이고, 바뀐 자리는 조각의 글과 단어에서 센다.
    mg_asr_word_list * list   = make_list(joined_pairs(all));
    Totals             changed;
    params                    = mg_asr_default_params();
    params.on_piece           = on_piece;
    params.user_data          = &changed;
    params.word_list          = list;
    mg_asr_result * listed    = nullptr;
    CHECK(mg_asr_transcribe_pcm(engine, pcm.data(), n, &params, &listed) == MG_ASR_TRUNCATED);
    int in_redone = 0;
    for (int32_t i = 0; i < mg_asr_result_piece_count(listed); ++i) {
        const mg_asr_piece & piece = *mg_asr_result_piece(listed, i);
        const int            count = check_changes(piece, *mg_asr_result_piece(all, i));
        in_redone += piece.parts != nullptr ? count : 0;
    }
    std::printf("다시 푼 조각에서 바뀐 자리 %d개\n", in_redone);
    CHECK(in_redone > 0 && changed.solved == totals.solved && changed.failed == totals.failed);
    mg_asr_result_free(listed);
    mg_asr_word_list_free(list);

    // 다시 푸는 도중에 취소하면 하던 조각은 버리고 끝난 조각만 남는다. 거의 모든 시간이 다시
    // 푸는 데 들어가므로 여러 때에 취소하면 그 한가운데가 걸린다.
    const double total_ms      = mg_asr_result_stats(all).total_ms;
    int          stopped_early = 0;
    for (const double when : { 0.15, 0.3, 0.45, 0.6 }) {
        Totals stopped;
        params           = mg_asr_default_params();
        params.on_piece  = on_piece;
        params.user_data = &stopped;
        params.cancel    = mg_asr_cancel_token_new();
        std::thread canceller([&] {
            std::this_thread::sleep_for(std::chrono::duration<double, std::milli>(total_ms * when));
            mg_asr_cancel(params.cancel);
        });
        mg_asr_result *     cancelled = nullptr;
        const mg_asr_status ended     = mg_asr_transcribe_pcm(engine, pcm.data(), n, &params, &cancelled);
        canceller.join();
        CHECK(ended == MG_ASR_CANCELLED || ended == MG_ASR_TRUNCATED);
        CHECK(stopped.text == mg_asr_result_text(cancelled));
        for (int32_t i = 0; i < mg_asr_result_piece_count(cancelled); ++i) {
            check_same(*mg_asr_result_piece(cancelled, i), *mg_asr_result_piece(all, i));
        }
        stopped_early += ended == MG_ASR_CANCELLED && stopped.pieces < totals.pieces;
        mg_asr_result_free(cancelled);
        mg_asr_cancel_token_free(params.cancel);
    }
    CHECK(stopped_early > 0);

    mg_asr_result_free(all);
    mg_asr_close(engine);
    std::puts("ok");
    return 0;
}
