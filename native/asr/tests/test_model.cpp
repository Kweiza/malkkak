// 실제 모델로 C ABI 의 약속을 확인한다.
//   MG_ASR_TEST_MODEL    GGUF 경로 (없으면 건너뜀)
//   MG_ASR_TEST_WAV      말이 든 16 kHz WAV, 20초 이상
//   MG_ASR_TEST_BACKEND  cpu(기본) | metal | vulkan
#include "check.h"
#include "malgyeol_asr.h"
#include "pcm_source.h"

#include <chrono>
#include <cstdlib>
#include <cstring>
#include <string>
#include <thread>
#include <vector>

namespace {

struct Seen {
    std::vector<int64_t>     begins;
    std::vector<int64_t>     ends;
    std::string              text;
    mg_asr_cancel_token *    cancel_after_first = nullptr;
    mg_asr_engine *          reenter            = nullptr;
    mg_asr_status            reenter_status     = MG_ASR_OK;
    mg_asr_status            reenter_file       = MG_ASR_OK;
};

void on_piece(const mg_asr_piece * piece, void * user_data) {
    Seen & seen = *static_cast<Seen *>(user_data);
    CHECK(piece->index == static_cast<int32_t>(seen.begins.size()));
    CHECK(piece->begin_sample == (seen.ends.empty() ? piece->begin_sample : seen.ends.back()));
    CHECK(piece->end_sample > piece->begin_sample && piece->end_sample <= piece->total_samples);
    seen.begins.push_back(piece->begin_sample);
    seen.ends.push_back(piece->end_sample);
    seen.text += seen.text.empty() ? "" : " ";
    seen.text += piece->text;
    if (seen.reenter != nullptr) {
        const float     pcm[2] = {};
        mg_asr_result * result = nullptr;
        seen.reenter_status    = mg_asr_transcribe_pcm(seen.reenter, pcm, 2, nullptr, &result);
        // 파일을 열어 보기도 전에 거절한다.
        seen.reenter_file      = mg_asr_transcribe_file(seen.reenter, "/nonexistent.wav", nullptr, &result);
    }
    mg_asr_cancel(seen.cancel_after_first);
}

mg_asr_backend backend_from_env() {
    const char * name = std::getenv("MG_ASR_TEST_BACKEND");
    if (name != nullptr && std::strcmp(name, "metal") == 0) {
        return MG_ASR_BACKEND_METAL;
    }
    if (name != nullptr && std::strcmp(name, "vulkan") == 0) {
        return MG_ASR_BACKEND_VULKAN;
    }
    return MG_ASR_BACKEND_CPU;
}

}  // namespace

int main() {
    const char * model = std::getenv("MG_ASR_TEST_MODEL");
    const char * wav   = std::getenv("MG_ASR_TEST_WAV");
    if (model == nullptr || wav == nullptr) {
        std::puts("MG_ASR_TEST_MODEL, MG_ASR_TEST_WAV 가 없어 건너뛴다");
        return 77;
    }
    const mg_asr_backend backend = backend_from_env();
    mg_asr_engine *      engine  = nullptr;
    CHECK(mg_asr_open(model, backend, 0, &engine) == MG_ASR_OK);

    mg_asr_backend_info info = {};
    CHECK(mg_asr_get_backend_info(engine, &info) == MG_ASR_OK);
    CHECK(info.is_accelerator == (backend != MG_ASR_BACKEND_CPU));
    CHECK(std::strcmp(info.model_precision, "unknown") != 0);
    std::printf("backend %s, 정밀도 %s, %s\n", info.backend, info.model_precision, info.runtime);

    // 같은 녹음을 세 번 이어 두 조각 이상이 되게 한다. 그래서 20초가 넘는 녹음이 있어야 한다.
    mg::PcmSource source;
    CHECK(source.open(wav, "") == mg::PcmStatus::ok);
    CHECK(source.size() >= 20 * mg::kSampleRate);
    std::vector<float> pcm;
    for (int i = 0; i < 3; ++i) {
        pcm.insert(pcm.end(), source.data(), source.data() + source.size());
    }
    const auto n = static_cast<int64_t>(pcm.size());

    // 전체 전사: 조각은 빈틈없이 이어지고 단어 시각은 뒤로 가지 않는다.
    Seen          all;
    mg_asr_params params = mg_asr_default_params();
    params.on_piece      = on_piece;
    params.user_data     = &all;
    all.reenter          = engine;
    mg_asr_result * full = nullptr;
    CHECK(mg_asr_transcribe_pcm(engine, pcm.data(), n, &params, &full) == MG_ASR_OK);
    CHECK(all.reenter_status == MG_ASR_BUSY && all.reenter_file == MG_ASR_BUSY);
    CHECK(all.begins.size() >= 2);
    CHECK(all.begins.front() == 0 && all.ends.back() == n);
    CHECK(all.text == mg_asr_result_text(full));
    CHECK(mg_asr_result_piece_count(full) == static_cast<int32_t>(all.begins.size()));
    CHECK(mg_asr_result_word_count(full) > 0);
    int64_t previous = 0;
    for (int32_t i = 0; i < mg_asr_result_word_count(full); ++i) {
        const mg_asr_word * word = mg_asr_result_word(full, i);
        CHECK(word->start_ms >= previous && word->end_ms >= word->start_ms);
        CHECK(word->end_ms <= n * 1000 / mg::kSampleRate);
        previous = word->start_ms;
    }

    // 고른 장치에서 실제로 돌았는지 스케줄러 기록으로 확인한다.
    const mg_asr_stats stats = mg_asr_result_stats(full);
    CHECK(stats.encode_ms > 0 && stats.decode_ms > 0);
    if (backend == MG_ASR_BACKEND_CPU) {
        CHECK(stats.nodes_accelerator == 0 && stats.nodes_cpu > 0);
    } else {
        CHECK(stats.nodes_accelerator > 0 && stats.matmul_accelerator_ratio > 0.99);
    }

    // 첫 조각의 끝에서 이어 하면 나머지가 처음부터 돌린 것과 같다.
    Seen resumed;
    params.user_data          = &resumed;
    params.start_sample       = all.ends.front();
    mg_asr_result * remainder = nullptr;
    CHECK(mg_asr_transcribe_pcm(engine, pcm.data(), n, &params, &remainder) == MG_ASR_OK);
    CHECK(resumed.begins.size() + 1 == all.begins.size());
    const int32_t skipped = mg_asr_result_piece(full, 0)->word_count;
    CHECK(mg_asr_result_word_count(remainder) + skipped == mg_asr_result_word_count(full));
    for (int32_t i = 0; i < mg_asr_result_word_count(remainder); ++i) {
        const mg_asr_word * a = mg_asr_result_word(remainder, i);
        const mg_asr_word * b = mg_asr_result_word(full, i + skipped);
        CHECK(std::strcmp(a->text, b->text) == 0 && a->start_ms == b->start_ms && a->end_ms == b->end_ms);
    }
    mg_asr_result_free(remainder);
    params.start_sample = 0;

    // 첫 조각 뒤에 취소하면 그 조각까지의 결과가 나온다.
    Seen partial;
    partial.cancel_after_first = mg_asr_cancel_token_new();
    params.user_data           = &partial;
    params.cancel              = partial.cancel_after_first;
    mg_asr_result * cancelled  = nullptr;
    CHECK(mg_asr_transcribe_pcm(engine, pcm.data(), n, &params, &cancelled) == MG_ASR_CANCELLED);
    CHECK(mg_asr_result_piece_count(cancelled) == 1);
    CHECK(std::strcmp(mg_asr_result_piece(cancelled, 0)->text, mg_asr_result_piece(full, 0)->text) == 0);
    mg_asr_result_free(cancelled);

    // 이미 취소된 토큰이면 아무 조각도 돌지 않는다.
    Seen none;
    params.user_data = &none;
    CHECK(mg_asr_transcribe_pcm(engine, pcm.data(), n, &params, &cancelled) == MG_ASR_CANCELLED);
    CHECK(none.begins.empty() && mg_asr_result_piece_count(cancelled) == 0);
    mg_asr_result_free(cancelled);
    mg_asr_cancel_token_free(partial.cancel_after_first);

    // 다른 스레드에서 도중에 취소한다. 하다 만 조각의 글은 결과에 섞이지 않는다. 디코드가
    // 전체의 절반쯤이라 여러 때에 취소하면 디코드 한가운데가 걸린다. 맥이 바쁘면 취소보다
    // 전사가 먼저 끝날 수 있어 그때는 OK 도 맞다. 글이 조각과 같아야 하는 것은 늘 같다.
    int stopped_early = 0;
    for (const double when : { 0.1, 0.2, 0.3, 0.4 }) {
        Seen stopped;
        params           = mg_asr_default_params();
        params.on_piece  = on_piece;
        params.user_data = &stopped;
        params.cancel    = mg_asr_cancel_token_new();
        std::thread canceller([&] {
            std::this_thread::sleep_for(std::chrono::duration<double, std::milli>(stats.total_ms * when));
            mg_asr_cancel(params.cancel);
        });
        const mg_asr_status status = mg_asr_transcribe_pcm(engine, pcm.data(), n, &params, &cancelled);
        canceller.join();
        CHECK(status == MG_ASR_CANCELLED || status == MG_ASR_OK);
        CHECK(stopped.text == mg_asr_result_text(cancelled));
        stopped_early += status == MG_ASR_CANCELLED;
        mg_asr_result_free(cancelled);
        mg_asr_cancel_token_free(params.cancel);
    }
    CHECK(stopped_early > 0);

    // 취소 뒤에도 엔진은 멀쩡하고 결과가 그대로다.
    mg_asr_result * again = nullptr;
    CHECK(mg_asr_transcribe_pcm(engine, pcm.data(), n, nullptr, &again) == MG_ASR_OK);
    CHECK(std::strcmp(mg_asr_result_text(again), mg_asr_result_text(full)) == 0);
    mg_asr_result_free(again);
    mg_asr_result_free(full);

    // 잘못된 입력
    mg_asr_result * rejected = nullptr;
    CHECK(mg_asr_transcribe_pcm(engine, pcm.data(), 100, nullptr, &rejected) == MG_ASR_INVALID_ARGUMENT);
    params          = mg_asr_default_params();
    params.language = "xx";
    CHECK(mg_asr_transcribe_pcm(engine, pcm.data(), n, &params, &rejected) == MG_ASR_INVALID_ARGUMENT);
    params              = mg_asr_default_params();
    params.start_sample = n + 1;
    CHECK(mg_asr_transcribe_pcm(engine, pcm.data(), n, &params, &rejected) == MG_ASR_INVALID_ARGUMENT);
    CHECK(mg_asr_transcribe_file(engine, "/nonexistent.wav", nullptr, &rejected) == MG_ASR_FILE_NOT_FOUND);
    CHECK(rejected == nullptr);

    // 끝까지 간 뒤에 이어 하면 할 일이 없을 뿐 잘못이 아니다.
    mg_asr_result * nothing = nullptr;
    params.start_sample     = n;
    CHECK(mg_asr_transcribe_pcm(engine, pcm.data(), n, &params, &nothing) == MG_ASR_OK);
    CHECK(mg_asr_result_piece_count(nothing) == 0 && std::strcmp(mg_asr_result_text(nothing), "") == 0);
    mg_asr_result_free(nothing);

    mg_asr_close(engine);
    std::puts("ok");
    return 0;
}
