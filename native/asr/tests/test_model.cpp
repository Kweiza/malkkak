// 실제 모델로 C ABI 의 약속을 확인한다. 환경변수는 test_env.h 에 있다.
#include "check.h"
#include "malgyeol_asr.h"
#include "pcm_source.h"
#include "test_changes.h"
#include "test_env.h"
#include "test_pieces.h"
#include "test_wav.h"

#include <algorithm>
#include <chrono>
#include <cmath>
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
    // 말이 없는 조각은 글이 비어 있고, 전체 글은 그런 조각을 건너뛰어 잇는다.
    if (piece->text[0] != '\0') {
        seen.text += seen.text.empty() ? "" : " ";
        seen.text += piece->text;
    }
    if (seen.reenter != nullptr) {
        const float     pcm[2] = {};
        mg_asr_result * result = nullptr;
        seen.reenter_status    = mg_asr_transcribe_pcm(seen.reenter, pcm, 2, nullptr, &result);
        // 파일을 열어 보기도 전에 거절한다.
        seen.reenter_file      = mg_asr_transcribe_file(seen.reenter, "/nonexistent.wav", nullptr, &result);
    }
    mg_asr_cancel(seen.cancel_after_first);
}

// list 를 등록해도 결과가 plain 과 같다. list 는 여기서 놓는다.
void check_unchanged(mg_asr_engine * engine, const std::vector<float> & pcm, mg_asr_word_list * list, const mg_asr_result * plain) {
    mg_asr_params params   = mg_asr_default_params();
    params.word_list       = list;
    mg_asr_result * listed = nullptr;
    CHECK(mg_asr_transcribe_pcm(engine, pcm.data(), static_cast<int64_t>(pcm.size()), &params, &listed) == MG_ASR_OK);
    CHECK(std::strcmp(mg_asr_result_text(listed), mg_asr_result_text(plain)) == 0);
    check_same_words(listed, plain);
    for (int32_t i = 0; i < mg_asr_result_piece_count(listed); ++i) {
        CHECK(mg_asr_result_piece(listed, i)->change_count == 0);
    }
    mg_asr_result_free(listed);
    mg_asr_word_list_free(list);
}

void word_list_changes_only_what_it_reports(mg_asr_engine * engine, const std::vector<float> & pcm, const mg_asr_result * plain) {
    const auto         n    = static_cast<int64_t>(pcm.size());
    mg_asr_word_list * list = make_list(joined_pairs(plain));
    mg_asr_params      params = mg_asr_default_params();
    params.word_list          = list;
    mg_asr_result * listed    = nullptr;
    CHECK(mg_asr_transcribe_pcm(engine, pcm.data(), n, &params, &listed) == MG_ASR_OK);
    int changes = 0;
    for (int32_t i = 0; i < mg_asr_result_piece_count(listed); ++i) {
        changes += check_changes(*mg_asr_result_piece(listed, i), *mg_asr_result_piece(plain, i));
    }
    std::printf("자주 쓰는 단어로 바뀐 자리 %d개\n", changes);
    CHECK(changes > 0);

    // 이어 해도 나머지가 같다.
    params.start_sample     = mg_asr_result_piece(listed, 0)->end_sample;
    mg_asr_result * resumed = nullptr;
    CHECK(mg_asr_transcribe_pcm(engine, pcm.data(), n, &params, &resumed) == MG_ASR_OK);
    check_same_words(resumed, listed, mg_asr_result_piece(listed, 0)->word_count);
    mg_asr_result_free(resumed);
    mg_asr_result_free(listed);
    mg_asr_word_list_free(list);

    // 모델이 적을 수 없는 단어는 쓰이지 않는다: 특수 토큰의 이름이 든 것. 별칭과 비슷하게만 들리면
    // 별칭으로 채점하므로, 적을 꼴은 따로 걸러야 한다. 어휘에 없는 글자는 바이트 토큰으로 적을 수 있다.
    std::vector<std::string> unwritable, readings;
    for (int32_t i = 0; i < mg_asr_result_word_count(plain); ++i) {
        const std::string word = hangul_only(mg_asr_result_word(plain, i)->text);
        for (const std::string & reading : { word, slightly_off(word) }) {
            unwritable.push_back(i % 2 == 0 ? "<unk>" + word : word + "<unk>");
            readings.push_back(reading);
        }
    }
    check_unchanged(engine, pcm, make_list(unwritable, readings), plain);

    // 빈 목록은 없는 것과 같다.
    CHECK(mg_asr_word_list_new(nullptr, 0, &list) == MG_ASR_OK);
    check_unchanged(engine, pcm, list, plain);
}

// 발음 칸에 적은 말이 그대로 받아 적혔으면, 모델이 아무리 원래 글을 믿어도 모두 바뀐다. 되돌릴 수도 있다.
void word_list_replaces_what_an_alias_spells_out(mg_asr_engine * engine, const std::vector<float> & pcm, const mg_asr_result * plain) {
    constexpr size_t         four_syllables = 12;  // 바이트. 이보다 짧은 말은 점수로 정한다
    const std::string        written        = "뒤바뀐 낱말";
    std::vector<std::string> spelled;
    for (int32_t i = 0; i < mg_asr_result_word_count(plain); ++i) {
        const std::string word = hangul_only(mg_asr_result_word(plain, i)->text);
        if (word.size() >= four_syllables) {
            spelled.push_back(word);
        }
    }
    CHECK(!spelled.empty());
    mg_asr_word_list * list   = make_list(std::vector<std::string>(spelled.size(), written), spelled);
    mg_asr_params      params = mg_asr_default_params();
    params.word_list          = list;
    mg_asr_result * listed    = nullptr;
    CHECK(mg_asr_transcribe_pcm(engine, pcm.data(), static_cast<int64_t>(pcm.size()), &params, &listed) == MG_ASR_OK);
    int   changes = 0;
    float worst   = 0.0f;
    for (int32_t i = 0; i < mg_asr_result_piece_count(listed); ++i) {
        const mg_asr_piece & piece = *mg_asr_result_piece(listed, i);
        changes += check_changes(piece, *mg_asr_result_piece(plain, i), -INFINITY);
        for (int32_t c = 0; c < piece.change_count; ++c) {
            worst = std::min(worst, piece.changes[c].score_gap);
        }
    }
    std::printf("발음 칸 그대로라 바뀐 자리 %d개, 가장 큰 점수 차이 %.1f\n", changes, static_cast<double>(worst));
    CHECK(changes >= static_cast<int>(spelled.size()) && worst < -20.0f);
    const auto none_left = [&](const mg_asr_result * result) {
        for (int32_t i = 0; i < mg_asr_result_word_count(result); ++i) {
            CHECK(std::count(spelled.begin(), spelled.end(), hangul_only(mg_asr_result_word(result, i)->text)) == 0);
        }
    };
    none_left(listed);
    mg_asr_result_free(listed);
    mg_asr_word_list_free(list);

    // 그 자리를 덮는 더 긴 말이 함께 걸려도, 긴 말이 점수로 이기거나 적어 준 대로 바뀐다. 원래 글로 남지는 않는다.
    std::vector<std::string> texts(spelled.size(), written);
    for (const std::string & pair : joined_pairs(plain)) {
        texts.push_back(pair);
        texts.push_back(slightly_off(pair));
    }
    params.word_list = list = make_list(texts, spelled);
    CHECK(mg_asr_transcribe_pcm(engine, pcm.data(), static_cast<int64_t>(pcm.size()), &params, &listed) == MG_ASR_OK);
    none_left(listed);
    mg_asr_result_free(listed);
    mg_asr_word_list_free(list);
}

// 파일로 주면 조각마다 그 자리만 읽는다. 답은 음성을 통째로 준 `full` 과 같다. 둘째 조각부터 이어 해도 같다.
void file_equals_memory(mg_asr_engine * engine, const std::vector<float> & pcm, const mg_asr_result * full) {
    const WavFile file(pcm);
    const int32_t pieces = mg_asr_result_piece_count(full);
    for (const int32_t first : { 0, 1 }) {
        mg_asr_params params   = mg_asr_default_params();
        params.start_sample    = mg_asr_result_piece(full, first)->begin_sample;
        mg_asr_result * result = nullptr;
        CHECK(mg_asr_transcribe_file(engine, file.path().c_str(), &params, &result) == MG_ASR_OK);
        CHECK(mg_asr_result_piece_count(result) == pieces - first);
        for (int32_t i = first; i < pieces; ++i) {
            check_same(*mg_asr_result_piece(result, i - first), *mg_asr_result_piece(full, i));
        }
        mg_asr_result_free(result);
    }
}

// 전사하다 파일을 못 읽게 되면 그 앞의 조각까지 알리고 읽기 실패로 끝난다.
void unreadable_audio_ends_the_run(mg_asr_engine * engine, const std::vector<float> & pcm) {
    struct Cut {
        const WavFile file;
        int           pieces = 0;
    } cut{ WavFile(pcm) };
    mg_asr_params params = mg_asr_default_params();
    params.user_data     = &cut;
    params.on_piece      = [](const mg_asr_piece * piece, void * user_data) {
        Cut & c = *static_cast<Cut *>(user_data);
        ++c.pieces;
        c.file.cut(piece->end_sample);
    };
    mg_asr_result * result = nullptr;
    CHECK(mg_asr_transcribe_file(engine, cut.file.path().c_str(), &params, &result) == MG_ASR_IO_ERROR);
    CHECK(cut.pieces == 1 && result == nullptr);
}

}  // namespace

int main() {
    const TestEnv env = test_env();
    if (!env.ready) {
        return kTestSkipped;
    }
    const mg_asr_backend backend = env.backend;
    mg_asr_engine *      engine  = nullptr;
    CHECK(mg_asr_open(env.model, backend, env.threads, &engine) == MG_ASR_OK);

    mg_asr_backend_info info = {};
    CHECK(mg_asr_get_backend_info(engine, &info) == MG_ASR_OK);
    CHECK(info.is_accelerator == (backend != MG_ASR_BACKEND_CPU));
    CHECK(std::strcmp(info.model_precision, "unknown") != 0);
    std::printf("backend %s, 정밀도 %s, %s\n", info.backend, info.model_precision, info.runtime);

    // 같은 녹음을 세 번 이어 두 조각 이상이 되게 한다. 그래서 20초가 넘는 녹음이 있어야 한다.
    const std::vector<float> once = read_wav(env.wav, 20 * mg::kSampleRate);
    std::vector<float>       pcm;
    for (int i = 0; i < 3; ++i) {
        pcm.insert(pcm.end(), once.begin(), once.end());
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

    // 조각마다 알린 것을 모으면 전체와 같다.
    int64_t on_cpu         = 0;
    int64_t on_accelerator = 0;
    for (int32_t i = 0; i < mg_asr_result_piece_count(full); ++i) {
        const mg_asr_piece * piece = mg_asr_result_piece(full, i);
        CHECK(piece->nodes_cpu + piece->nodes_accelerator > 0);
        CHECK(backend == MG_ASR_BACKEND_CPU ? piece->matmul_accelerator_ratio == 0 : piece->matmul_accelerator_ratio > 0.99);
        on_cpu += piece->nodes_cpu;
        on_accelerator += piece->nodes_accelerator;
    }
    CHECK(on_cpu == stats.nodes_cpu && on_accelerator == stats.nodes_accelerator);

    // 첫 조각의 끝에서 이어 하면 나머지가 처음부터 돌린 것과 같다.
    Seen resumed;
    params.user_data          = &resumed;
    params.start_sample       = all.ends.front();
    mg_asr_result * remainder = nullptr;
    CHECK(mg_asr_transcribe_pcm(engine, pcm.data(), n, &params, &remainder) == MG_ASR_OK);
    CHECK(resumed.begins.size() + 1 == all.begins.size());
    check_same_words(remainder, full, mg_asr_result_piece(full, 0)->word_count);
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

    file_equals_memory(engine, pcm, full);
    unreadable_audio_ends_the_run(engine, pcm);
    word_list_changes_only_what_it_reports(engine, pcm, full);
    word_list_replaces_what_an_alias_spells_out(engine, pcm, full);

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
