#include "malgyeol_asr.h"

#include "gguf.h"
#include "pcm_source.h"
#include "transcribe.h"
#include "utf8.h"
#include "word_list.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <climits>
#include <cstring>
#include <deque>
#include <functional>
#include <memory>
#include <mutex>
#include <new>
#include <optional>
#include <string>
#include <vector>

#if defined(__ANDROID__) && defined(__aarch64__)
#    include <asm/hwcap.h>
#    include <sys/auxv.h>
#endif

struct mg_asr_cancel_token {
    std::atomic<bool> cancelled{ false };
};

struct mg_asr_word_list {
    mg::WordList words;
};

// 밖의 encoder 와 한 번 돌리는 동안의 기록. 기록은 encode 를 부르는 스레드가 적고, 전사가
// 돌아온 뒤에(그 스레드가 끝난 뒤에) 읽는다.
struct HostEncoder {
    mg_asr_encoder        host = {};
    std::string           device;
    mg_asr_encoder_report report = {};
    std::string           error;

    void clear() {
        report = {};
        error.clear();
    }
};

struct mg_asr_engine {
    transcribe_model *   model   = nullptr;
    transcribe_session * session = nullptr;
    HostEncoder          encoder;  // encode 가 NULL 이면 모델의 encoder 를 쓴다
    std::atomic_flag     running = ATOMIC_FLAG_INIT;
    std::string          runtime;
    const char *         precision = "";

    ~mg_asr_engine() {
        transcribe_session_free(session);
        transcribe_model_free(model);
    }
};

struct mg_asr_result {
    // deque 라서 뒤에 더해도 앞의 글과 단어 배열 주소가 그대로다.
    struct Piece {
        std::string              text;
        std::deque<std::string>  word_texts;
        std::vector<mg_asr_word> words;
        std::string              first_text;
        std::deque<std::string>  part_texts;
        std::vector<mg_asr_part> parts;
        std::deque<std::string>  originals;
        std::vector<mg_asr_change> changes;
        std::vector<mg_asr_recovered> recovered;
        mg_asr_piece             view = {};
    };

    std::deque<Piece>                pieces;
    std::vector<const mg_asr_word *> words;
    std::string                      text;
    mg_asr_stats                     stats = {};
    std::string                      encoder_device;
    std::string                      encoder_error;
    mg_asr_encoder_report            encoder = {};
};

namespace {

constexpr const char * kSupportedArch = "cohere_v2";

// 프롬프트를 포함한 출력 토큰 한도. 0 이면 모델이 정한 값(512)이다. 시험만 줄여서 빌드한다.
#ifndef MG_ASR_SEQUENCE_CAP
#    define MG_ASR_SEQUENCE_CAP 0
#endif

std::mutex          g_log_mutex;
mg_asr_log_callback g_log_callback = nullptr;
void *              g_log_user     = nullptr;

void forward_log(transcribe_log_level level, const char * message, void *) {
    const std::lock_guard<std::mutex> lock(g_log_mutex);
    if (g_log_callback == nullptr || message == nullptr) {
        return;
    }
    mg_asr_log_level mapped = MG_ASR_LOG_INFO;
    switch (level) {
        case TRANSCRIBE_LOG_LEVEL_ERROR: mapped = MG_ASR_LOG_ERROR; break;
        case TRANSCRIBE_LOG_LEVEL_WARN: mapped = MG_ASR_LOG_WARN; break;
        case TRANSCRIBE_LOG_LEVEL_DEBUG: mapped = MG_ASR_LOG_DEBUG; break;
        default: break;
    }
    g_log_callback(mapped, message, g_log_user);
}

void install_log_once() {
    static std::once_flag once;
    std::call_once(once, [] { transcribe_log_set(forward_log, nullptr); });
}

bool to_runtime(mg_asr_backend backend, transcribe_backend_request & out) {
    switch (backend) {
        case MG_ASR_BACKEND_CPU: out = TRANSCRIBE_BACKEND_CPU; return true;
        case MG_ASR_BACKEND_VULKAN: out = TRANSCRIBE_BACKEND_VULKAN; return true;
        case MG_ASR_BACKEND_METAL: out = TRANSCRIBE_BACKEND_METAL; return true;
    }
    return false;
}

// ggml-cpu 는 CMakeLists.txt 의 GGML_CPU_ARM_ARCH 로 빌드한다. 그 명령이 없는
// 기기에서 SIGILL 로 죽는 대신 못 쓴다고 알린다. GPU 를 골라도 일부 연산은 CPU 를 쓴다.
bool cpu_supported() {
#if defined(__ANDROID__) && defined(__aarch64__)
    constexpr unsigned long kNeeded = HWCAP_ASIMDDP | HWCAP_ASIMDHP | HWCAP_FPHP;
    return (getauxval(AT_HWCAP) & kNeeded) == kNeeded;
#else
    return true;
#endif
}

bool backend_usable(transcribe_backend_request request) {
    install_log_once();
    return cpu_supported() && transcribe_backend_available(request);
}

struct Precision {
    uint32_t     file_type;  // GGUF general.file_type
    const char * name;
    bool         quantized;
};

constexpr Precision kPrecisions[] = {
    { 0, "f32", false },   { 1, "f16", false },     { 32, "bf16", false },   { 7, "q8_0", true },
    { 18, "q6_k", true },  { 17, "q5_k_m", true },  { 15, "q4_k_m", true },
};
// 모르는 형식은 양자화된 것으로 본다.
constexpr Precision kUnknownPrecision = { UINT32_MAX, "unknown", true };

// 가중치를 읽지 않고 GGUF 머리만 본다. GGUF 가 아니면 값이 없다.
std::optional<Precision> read_precision(const char * model_path) {
    const std::unique_ptr<gguf_context, decltype(&gguf_free)> gguf(gguf_init_from_file(model_path, { true, nullptr }),
                                                                   gguf_free);
    if (gguf == nullptr) {
        return std::nullopt;
    }
    const int64_t key = gguf_find_key(gguf.get(), "general.file_type");
    if (key >= 0 && gguf_get_kv_type(gguf.get(), key) == GGUF_TYPE_UINT32) {
        const uint32_t file_type = gguf_get_val_u32(gguf.get(), key);
        for (const Precision & precision : kPrecisions) {
            if (precision.file_type == file_type) {
                return precision;
            }
        }
    }
    return kUnknownPrecision;
}

mg_asr_status from_runtime(transcribe_status status) {
    switch (status) {
        case TRANSCRIBE_OK: return MG_ASR_OK;
        case TRANSCRIBE_ERR_ABORTED: return MG_ASR_CANCELLED;
        case TRANSCRIBE_ERR_OUTPUT_TRUNCATED: return MG_ASR_TRUNCATED;
        case TRANSCRIBE_ERR_FILE_NOT_FOUND: return MG_ASR_FILE_NOT_FOUND;
        case TRANSCRIBE_ERR_GGUF:
        case TRANSCRIBE_ERR_UNSUPPORTED_ARCH:
        case TRANSCRIBE_ERR_UNSUPPORTED_VARIANT: return MG_ASR_BAD_MODEL;
        case TRANSCRIBE_ERR_OOM: return MG_ASR_OUT_OF_MEMORY;
        case TRANSCRIBE_ERR_AUDIO_READ: return MG_ASR_IO_ERROR;
        case TRANSCRIBE_ERR_INVALID_ARG:
        case TRANSCRIBE_ERR_UNSUPPORTED_LANGUAGE:
        case TRANSCRIBE_ERR_INPUT_TOO_SHORT: return MG_ASR_INVALID_ARGUMENT;
        default: return MG_ASR_INFERENCE_FAILED;
    }
}

mg_asr_status from_pcm(mg::PcmStatus status) {
    switch (status) {
        case mg::PcmStatus::ok: return MG_ASR_OK;
        case mg::PcmStatus::not_found: return MG_ASR_FILE_NOT_FOUND;
        case mg::PcmStatus::unsupported: return MG_ASR_UNSUPPORTED_AUDIO;
        case mg::PcmStatus::cancelled: return MG_ASR_CANCELLED;
        case mg::PcmStatus::io_error: break;
    }
    return MG_ASR_IO_ERROR;
}

double elapsed_ms(std::chrono::steady_clock::time_point since) {
    return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - since).count();
}

// 전사 한 번이 도는 동안의 상태. 런타임 콜백의 user_data 로 넘어간다.
struct Run {
    const mg_asr_params & params;
    int64_t               total_samples;
    mg_asr_result &       result;

    // 런타임이 다음에 부를 때까지 들고 있어야 하는 것
    std::vector<mg::WordCandidate>      candidates = {};
    std::vector<transcribe_alternative> offered    = {};
};

bool should_abort(void * user_data) {
    const mg_asr_cancel_token * token = static_cast<const Run *>(user_data)->params.cancel;
    return token != nullptr && token->cancelled.load(std::memory_order_relaxed);
}

// 받아 적은 글에서 등록한 단어일 만한 자리를 런타임에 내놓는다. tag 는 단어의 번호다.
int32_t offer_words(const char * const * words, int32_t n_words, const transcribe_alternative ** out, void * user_data) {
    Run & run      = *static_cast<Run *>(user_data);
    run.candidates = run.params.word_list->words.find(std::vector<std::string>(words, words + n_words));
    run.offered.clear();
    for (const mg::WordCandidate & c : run.candidates) {
        run.offered.push_back({ c.first_word, c.n_words, c.text.c_str(), c.spoken.empty() ? nullptr : c.spoken.c_str(),
                                c.bonus, c.required, c.entry });
    }
    *out = run.offered.data();
    return static_cast<int32_t>(run.offered.size());
}

// 행렬곱 연산량 가운데 가속기 몫.
double accelerator_ratio(const transcribe_placement & placement) {
    const double flops = placement.matmul_flops_cpu + placement.matmul_flops_accel;
    return flops > 0 ? placement.matmul_flops_accel / flops : 0.0;
}

void collect_piece(const transcribe_piece * in, void * user_data) {
    Run &         run       = *static_cast<Run *>(user_data);
    const int64_t begin     = run.params.start_sample;
    const int64_t offset_ms = begin * 1000 / mg::kSampleRate;

    mg_asr_result::Piece & piece = run.result.pieces.emplace_back();
    piece.text                   = in->text;
    piece.words.reserve(static_cast<size_t>(in->n_words));
    for (int32_t i = 0; i < in->n_words; ++i) {
        const std::string & text = piece.word_texts.emplace_back(in->words[i].text);
        piece.words.push_back({ text.c_str(), in->words[i].t0_ms + offset_ms, in->words[i].t1_ms + offset_ms });
    }
    if (in->n_parts > 0) {
        piece.first_text = in->first_text;
        piece.parts.reserve(static_cast<size_t>(in->n_parts));
        for (int32_t i = 0; i < in->n_parts; ++i) {
            const transcribe_piece_part & part = in->parts[i];
            const std::string &           text = piece.part_texts.emplace_back(part.text);
            piece.parts.push_back({ begin + part.begin_sample, begin + part.end_sample, text.c_str(), part.n_words,
                                    part.truncated });
        }
    }
    piece.changes.reserve(static_cast<size_t>(in->n_changes));
    for (int32_t i = 0; i < in->n_changes; ++i) {
        const transcribe_change & change   = in->changes[i];
        const std::string &       original = piece.originals.emplace_back(change.original);
        const bool                timed    = change.first_word >= 0;
        const size_t              first    = timed ? static_cast<size_t>(change.first_word) : 0;
        const size_t              last     = first + static_cast<size_t>(change.n_words) - 1;
        piece.changes.push_back({ static_cast<int32_t>(change.tag), change.text_begin, change.text_end, change.first_word,
                                  change.n_words, timed ? piece.words[first].start_ms : -1,
                                  timed ? piece.words[last].end_ms : -1, original.c_str(), change.gain });
    }
    piece.recovered.reserve(static_cast<size_t>(in->n_recovered));
    for (int32_t i = 0; i < in->n_recovered; ++i) {
        const transcribe_recovered & r     = in->recovered[i];
        const size_t                 first = static_cast<size_t>(r.first_word);
        const size_t                 last  = first + static_cast<size_t>(r.n_words) - 1;
        piece.recovered.push_back({ r.text_begin, r.text_end, r.first_word, r.n_words, piece.words[first].start_ms,
                                    piece.words[last].end_ms });
    }
    const bool redone  = !piece.parts.empty();
    const bool changed = !piece.changes.empty();
    piece.view = { in->index,
                   in->n_pieces,
                   begin + in->begin_sample,
                   begin + in->end_sample,
                   run.total_samples,
                   piece.text.c_str(),
                   piece.words.data(),
                   in->n_words,
                   in->truncated,
                   redone ? piece.first_text.c_str() : nullptr,
                   redone ? piece.parts.data() : nullptr,
                   in->n_parts,
                   changed ? piece.changes.data() : nullptr,
                   in->n_changes,
                   piece.recovered.empty() ? nullptr : piece.recovered.data(),
                   in->n_recovered,
                   in->n_reheard,
                   in->reheard_samples,
                   in->placement->nodes_cpu,
                   in->placement->nodes_accel,
                   accelerator_ratio(*in->placement) };
    if (run.params.on_piece != nullptr) {
        run.params.on_piece(&piece.view, run.params.user_data);
    }
}

// 정해진 크기의 버퍼에 담기며 글자 가운데서 잘렸으면 그 글자를 뗀다.
std::string whole_characters(std::string text) {
    const std::vector<mg::CodePoint> points = mg::decode_utf8(text);
    for (auto last = points.rbegin(); last != points.rend() && last->value == 0xFFFD; ++last) {
        text.resize(last->byte);
    }
    return text;
}

// 런타임이 묶음마다 부른다.
bool encode_batch(const transcribe_encoder_piece * in,
                  int32_t                          n_pieces,
                  bool (*should_stop)(void *),
                  void * stop_data,
                  void * user_data) {
    HostEncoder &                     encoder = *static_cast<HostEncoder *>(user_data);
    std::vector<mg_asr_encoder_piece> pieces;
    for (int32_t i = 0; i < n_pieces; ++i) {
        const transcribe_encoder_piece & piece = in[i];
        pieces.push_back({ piece.mel, piece.n_mels, piece.n_frames, piece.n_valid, piece.n_rows, piece.d_model,
                           piece.encoded, piece.ctc_tap, piece.boundary_tap });
    }
    mg_asr_encoder_call call = {};
    const auto          started = std::chrono::steady_clock::now();
    const bool ok = encoder.host.encode(pieces.data(), n_pieces, should_stop, stop_data, &call, encoder.host.user_data);
    encoder.report.encode_ms += elapsed_ms(started);
    encoder.report.nodes_cpu += call.nodes_cpu;
    encoder.report.nodes_accelerator += call.nodes_accelerator;
    if (ok) {
        ++encoder.report.batches;
        encoder.report.pieces += n_pieces;
    } else if (!should_stop(stop_data)) {
        call.error[sizeof call.error - 1] = '\0';
        encoder.error                     = call.error[0] != '\0' ? whole_characters(call.error) : "까닭을 알리지 않았다";
    }
    return ok;
}

void finish_encoder(const mg_asr_engine & engine, mg_asr_result & result) {
    result.encoder         = engine.encoder.report;
    result.encoder.is_host = engine.encoder.host.encode != nullptr;
    result.encoder_error   = engine.encoder.error;
    result.encoder.error   = result.encoder_error.empty() ? nullptr : result.encoder_error.c_str();
    if (result.encoder.is_host) {
        result.encoder_device = engine.encoder.device;
    } else {
        mg_asr_backend_info info = {};
        mg_asr_get_backend_info(&engine, &info);
        result.encoder_device = info.backend != nullptr ? info.backend : "";
    }
    result.encoder.device = result.encoder_device.c_str();
}

void pass_step(int32_t n_decoded, int32_t n_pieces, void * user_data) {
    const mg_asr_params & params = static_cast<const Run *>(user_data)->params;
    params.on_step(n_decoded, n_pieces, params.user_data);
}

// 끝난 조각이 없는 결과.
mg_asr_result * empty_result(mg_asr_engine & engine) {
    auto result = std::make_unique<mg_asr_result>();
    engine.encoder.clear();
    finish_encoder(engine, *result);
    return result.release();
}

void finish_result(const transcribe_session * session, double total_ms, mg_asr_result & result) {
    // 조각 사이를 잇는 규칙(언어에 따라 빈칸 유무)은 런타임의 것을 그대로 쓴다.
    const char * text = transcribe_full_text(session);
    result.text       = text != nullptr ? text : "";
    for (const auto & piece : result.pieces) {
        for (const auto & word : piece.words) {
            result.words.push_back(&word);
        }
    }

    transcribe_timings timings;
    transcribe_timings_init(&timings);
    transcribe_get_timings(session, &timings);
    transcribe_placement placement = {};
    transcribe_get_placement(session, &placement);

    result.stats.mel_ms                   = timings.mel_ms;
    result.stats.encode_ms                = timings.encode_ms;
    result.stats.decode_ms                = timings.decode_ms;
    result.stats.total_ms                 = total_ms;
    result.stats.nodes_cpu                = placement.nodes_cpu;
    result.stats.nodes_accelerator        = placement.nodes_accel;
    result.stats.matmul_accelerator_ratio = accelerator_ratio(placement);
}

struct FileSamples {
    const mg::PcmSource & source;
    int64_t               first;  // 런타임이 0 으로 부르는 표본
};

bool read_samples(void * user_data, int64_t begin, int64_t n, float * out) {
    const auto & samples = *static_cast<const FileSamples *>(user_data);
    return samples.source.read(samples.first + begin, n, out);
}

// 입력의 `first` 부터 `count` 표본을 런타임에 넘겨 돌린다. 음성이 메모리에 있는지 파일에 있는지는 여기서만 안다.
using Start = std::function<transcribe_status(int64_t first, int count, const transcribe_run_params & params)>;

mg_asr_status run_locked(mg_asr_engine &       engine,
                         int64_t               n_samples,
                         const Start &         start,
                         const mg_asr_params & params,
                         mg_asr_result **      out) {
    // 런타임이 샘플 수를 int 로 받는다. 16 kHz 로 약 37시간이다.
    if (n_samples <= 0 || n_samples > INT_MAX || params.start_sample > n_samples) {
        return MG_ASR_INVALID_ARGUMENT;
    }
    if (params.start_sample == n_samples) {  // 마지막 조각까지 끝난 뒤의 이어하기. 남은 것이 없다
        *out = empty_result(engine);
        return MG_ASR_OK;
    }
    auto result = std::make_unique<mg_asr_result>();
    Run  run{ params, n_samples, *result };

    transcribe_run_params run_params;
    transcribe_run_params_init(&run_params);
    run_params.timestamps = TRANSCRIBE_TIMESTAMPS_WORD;
    run_params.language   = std::strcmp(params.language, "auto") == 0 ? nullptr : params.language;
    run_params.transcript_style =
        params.style == MG_ASR_STYLE_CLEAN ? TRANSCRIBE_TRANSCRIPT_STYLE_CLEAN : TRANSCRIBE_TRANSCRIPT_STYLE_VERBATIM;

    engine.encoder.clear();
    transcribe_set_abort_callback(engine.session, should_abort, &run);
    transcribe_set_piece_callback(engine.session, collect_piece, &run);
    if (params.word_list != nullptr && !params.word_list->words.empty()) {
        transcribe_set_alternatives_callback(engine.session, offer_words, &run);
    }
    transcribe_set_rehear_missed(engine.session, params.rehear_missed);
    transcribe_set_step_callback(engine.session, params.on_step != nullptr ? pass_step : nullptr, &run);
    const auto              started = std::chrono::steady_clock::now();
    const transcribe_status status =
        start(params.start_sample, static_cast<int>(n_samples - params.start_sample), run_params);
    const double            total   = elapsed_ms(started);
    transcribe_set_abort_callback(engine.session, nullptr, nullptr);
    transcribe_set_piece_callback(engine.session, nullptr, nullptr);
    transcribe_set_alternatives_callback(engine.session, nullptr, nullptr);
    transcribe_set_step_callback(engine.session, nullptr, nullptr);

    const bool          failed = status == TRANSCRIBE_ERR_BACKEND && !engine.encoder.error.empty();
    const mg_asr_status mapped = failed ? MG_ASR_ENCODER_FAILED : from_runtime(status);
    if (failed || mapped == MG_ASR_OK || mapped == MG_ASR_CANCELLED || mapped == MG_ASR_TRUNCATED) {
        if (!failed) {
            engine.encoder.error.clear();  // 미리 돌던 묶음이 실패했어도 그것을 쓰기 전에 끝났다(취소)
        }
        finish_result(engine.session, total, *result);
        finish_encoder(engine, *result);
        *out = result.release();
    }
    return mapped;
}

bool valid_list_text(const char * text) {
    if (text == nullptr) {
        return false;
    }
    const std::string all = text;
    if (all.empty() || all.size() > MG_ASR_LIST_MAX_BYTES || all.front() == ' ' || all.back() == ' ' ||
        all.find("  ") != std::string::npos) {
        return false;
    }
    for (const mg::CodePoint & c : mg::decode_utf8(all)) {
        if (c.value < 0x20 || c.value == 0x7F || c.value == 0xFFFD) {
            return false;
        }
    }
    return mg::WordList::usable(all);
}

bool valid_list_word(const mg_asr_list_word & word) {
    if (!valid_list_text(word.text) || word.reading_count < 0 || word.reading_count > MG_ASR_LIST_MAX_READINGS ||
        (word.reading_count > 0 && word.readings == nullptr)) {
        return false;
    }
    return std::all_of(word.readings, word.readings + word.reading_count, valid_list_text);
}

// C 경계 밖으로 예외가 나가지 않게 한다.
template <typename Fn>
mg_asr_status guarded(Fn && fn) noexcept {
    try {
        return fn();
    } catch (const std::bad_alloc &) {
        return MG_ASR_OUT_OF_MEMORY;
    } catch (...) {
        return MG_ASR_INFERENCE_FAILED;
    }
}

// 엔진을 차지하고 fn(고른 params) 을 돌린다. 파일을 여는 일도 이 안에서 해야 겹쳐 부른
// 쪽이 파일을 다 훑은 뒤가 아니라 바로 BUSY 를 받는다.
template <typename Fn>
mg_asr_status with_engine(mg_asr_engine * engine, const mg_asr_params * params, mg_asr_result ** out, Fn && fn) noexcept {
    if (out == nullptr) {
        return MG_ASR_INVALID_ARGUMENT;
    }
    *out                       = nullptr;
    const mg_asr_params chosen = params != nullptr ? *params : mg_asr_default_params();
    if (engine == nullptr || chosen.language == nullptr || chosen.start_sample < 0) {
        return MG_ASR_INVALID_ARGUMENT;
    }
    if (engine->running.test_and_set(std::memory_order_acquire)) {
        return MG_ASR_BUSY;
    }
    const mg_asr_status status = guarded([&] { return fn(chosen); });
    engine->running.clear(std::memory_order_release);
    return status;
}

// encoder 가 NULL 이면 모델의 encoder 를 backend 에서 돌린다.
mg_asr_status open_engine(const char *           model_path,
                          mg_asr_backend         backend,
                          const mg_asr_encoder * encoder,
                          int32_t                n_threads,
                          mg_asr_engine **       out) {
    if (out == nullptr) {
        return MG_ASR_INVALID_ARGUMENT;
    }
    *out = nullptr;
    transcribe_backend_request request;
    if (model_path == nullptr || n_threads < 0 || !to_runtime(backend, request)) {
        return MG_ASR_INVALID_ARGUMENT;
    }
    return guarded([&]() -> mg_asr_status {
        install_log_once();
        const std::optional<Precision> precision = read_precision(model_path);
#ifndef MG_ASR_ALLOW_UNSAFE_PRECISION
        if (backend == MG_ASR_BACKEND_VULKAN && precision && precision->quantized) {
            return MG_ASR_UNSAFE_PRECISION;
        }
#endif
        if (!backend_usable(request)) {
            return MG_ASR_BACKEND_UNAVAILABLE;
        }
        auto engine       = std::make_unique<mg_asr_engine>();
        engine->precision = precision.value_or(kUnknownPrecision).name;

        transcribe_model_load_params load;
        transcribe_model_load_params_init(&load);
        load.backend    = request;
        load.no_encoder = encoder != nullptr;
        if (const auto status = transcribe_model_load_file(model_path, &load, &engine->model);
            status != TRANSCRIBE_OK) {
            return status == TRANSCRIBE_ERR_BACKEND ? MG_ASR_BACKEND_UNAVAILABLE : from_runtime(status);
        }
        if (std::strcmp(transcribe_model_arch_string(engine->model), kSupportedArch) != 0) {
            return MG_ASR_BAD_MODEL;
        }

        transcribe_session_params session;
        transcribe_session_params_init(&session);
        session.n_threads = n_threads;
        session.n_ctx     = MG_ASR_SEQUENCE_CAP;
        if (const auto status = transcribe_session_init(engine->model, &session, &engine->session);
            status != TRANSCRIBE_OK) {
            return from_runtime(status);
        }
        if (encoder != nullptr) {
            engine->encoder.host   = *encoder;
            engine->encoder.device = encoder->device;
            transcribe_set_encoder(engine->session, { encode_batch, &engine->encoder, encoder->batch, encoder->half });
        }
        engine->runtime = std::string("transcribe.cpp ") + transcribe_version() + " (" MG_RUNTIME_COMMIT ")";
        *out = engine.release();
        return MG_ASR_OK;
    });
}

}  // namespace

extern "C" {

void mg_asr_set_log_callback(mg_asr_log_callback callback, void * user_data) {
    install_log_once();
    const std::lock_guard<std::mutex> lock(g_log_mutex);
    g_log_callback = callback;
    g_log_user     = user_data;
}

const char * mg_asr_status_message(mg_asr_status status) {
    switch (status) {
        case MG_ASR_OK: return "성공";
        case MG_ASR_CANCELLED: return "전사를 취소했습니다";
        case MG_ASR_TRUNCATED: return "일부 구간은 전사하지 못했습니다";
        case MG_ASR_INVALID_ARGUMENT: return "잘못된 인자입니다";
        case MG_ASR_FILE_NOT_FOUND: return "파일이 없습니다";
        case MG_ASR_IO_ERROR: return "파일을 읽지 못했습니다";
        case MG_ASR_BAD_MODEL: return "쓸 수 없는 모델 파일입니다";
        case MG_ASR_BACKEND_UNAVAILABLE: return "이 기기에서 쓸 수 없는 가속 방식입니다";
        case MG_ASR_UNSUPPORTED_AUDIO: return "16 kHz WAV 가 아닙니다";
        case MG_ASR_OUT_OF_MEMORY: return "메모리가 모자랍니다";
        case MG_ASR_INFERENCE_FAILED: return "추론에 실패했습니다";
        case MG_ASR_BUSY: return "다른 전사가 돌고 있습니다";
        case MG_ASR_UNSAFE_PRECISION: return "이 가속 방식에서는 쓸 수 없는 정밀도의 모델입니다";
        case MG_ASR_ENCODER_FAILED: return "가속기에서 전사하지 못했습니다";
    }
    return "알 수 없는 상태입니다";
}

bool mg_asr_cpu_supported(void) {
    return cpu_supported();
}

bool mg_asr_backend_available(mg_asr_backend backend) {
    transcribe_backend_request request;
    return to_runtime(backend, request) && backend_usable(request);
}

mg_asr_status mg_asr_open(const char * model_path, mg_asr_backend backend, int32_t n_threads, mg_asr_engine ** out) {
    return open_engine(model_path, backend, nullptr, n_threads, out);
}

mg_asr_status mg_asr_open_with_encoder(const char *           model_path,
                                       const mg_asr_encoder * encoder,
                                       int32_t                n_threads,
                                       mg_asr_engine **       out) {
    if (out != nullptr) {
        *out = nullptr;
    }
    if (encoder == nullptr || encoder->device == nullptr || encoder->encode == nullptr || encoder->batch < 1) {
        return MG_ASR_INVALID_ARGUMENT;
    }
    return open_engine(model_path, MG_ASR_BACKEND_CPU, encoder, n_threads, out);
}

void mg_asr_close(mg_asr_engine * engine) {
    delete engine;
}

mg_asr_status mg_asr_get_backend_info(const mg_asr_engine * engine, mg_asr_backend_info * out) {
    if (engine == nullptr || out == nullptr) {
        return MG_ASR_INVALID_ARGUMENT;
    }
    transcribe_device_info device;
    transcribe_device_info_init(&device);
    if (transcribe_device_get_info(transcribe_model_device(engine->model), &device) != TRANSCRIBE_OK) {
        return MG_ASR_INFERENCE_FAILED;
    }
    out->backend             = device.kind;
    out->device_name         = device.name;
    out->device_description  = device.description;
    out->is_accelerator      = device.device_type != TRANSCRIBE_DEVICE_TYPE_CPU;
    out->device_memory_bytes = device.memory_total;
    out->model_variant       = transcribe_model_variant_string(engine->model);
    out->model_precision     = engine->precision;
    out->runtime             = engine->runtime.c_str();
    return MG_ASR_OK;
}

mg_asr_params mg_asr_default_params(void) {
    mg_asr_params params = {};
    params.language      = "ko";
    params.style         = MG_ASR_STYLE_VERBATIM;
    return params;
}

mg_asr_status mg_asr_transcribe_pcm(mg_asr_engine *       engine,
                                    const float *         pcm,
                                    int64_t               n_samples,
                                    const mg_asr_params * params,
                                    mg_asr_result **      out) {
    return with_engine(engine, params, out, [&](const mg_asr_params & chosen) {
        if (pcm == nullptr) {
            return MG_ASR_INVALID_ARGUMENT;
        }
        const Start start = [&](int64_t first, int count, const transcribe_run_params & run) {
            return transcribe_run(engine->session, pcm + first, count, &run);
        };
        return run_locked(*engine, n_samples, start, chosen, out);
    });
}

mg_asr_status mg_asr_transcribe_file(mg_asr_engine *       engine,
                                     const char *          wav_path,
                                     const mg_asr_params * params,
                                     mg_asr_result **      out) {
    return with_engine(engine, params, out, [&](const mg_asr_params & chosen) {
        if (wav_path == nullptr) {
            return MG_ASR_INVALID_ARGUMENT;
        }
        mg::PcmSource       source;
        const mg_asr_status opened =
            from_pcm(source.open(wav_path, chosen.cancel != nullptr ? &chosen.cancel->cancelled : nullptr));
        if (opened == MG_ASR_CANCELLED) {
            *out = empty_result(*engine);
        }
        if (opened != MG_ASR_OK) {
            return opened;
        }
        const Start start = [&](int64_t first, int count, const transcribe_run_params & run) {
            FileSamples samples{ source, first };
            return transcribe_run_source(engine->session, read_samples, &samples, count, &run);
        };
        return run_locked(*engine, source.size(), start, chosen, out);
    });
}

bool mg_asr_list_word_valid(const mg_asr_list_word * word) {
    bool valid = false;
    guarded([&] {
        valid = word != nullptr && valid_list_word(*word);
        return MG_ASR_OK;
    });
    return valid;
}

mg_asr_status mg_asr_word_list_new(const mg_asr_list_word * words, int32_t count, mg_asr_word_list ** out) {
    if (out == nullptr) {
        return MG_ASR_INVALID_ARGUMENT;
    }
    *out = nullptr;
    return guarded([&]() -> mg_asr_status {
        if (count < 0 || count > MG_ASR_LIST_MAX_WORDS || (count > 0 && words == nullptr) ||
            !std::all_of(words, words + count, valid_list_word)) {
            return MG_ASR_INVALID_ARGUMENT;
        }
        std::vector<mg::ListedWord> listed;
        for (int32_t i = 0; i < count; ++i) {
            const mg_asr_list_word & word = words[i];
            listed.push_back({ word.text, { word.readings, word.readings + word.reading_count } });
        }
        *out = std::make_unique<mg_asr_word_list>(mg_asr_word_list{ mg::WordList(std::move(listed)) }).release();
        return MG_ASR_OK;
    });
}

void mg_asr_word_list_free(mg_asr_word_list * list) {
    delete list;
}

const char * mg_asr_word_list_fingerprint(const mg_asr_word_list * list) {
    return list != nullptr ? list->words.fingerprint().c_str() : "";
}

mg_asr_cancel_token * mg_asr_cancel_token_new(void) {
    return new (std::nothrow) mg_asr_cancel_token();
}

void mg_asr_cancel(mg_asr_cancel_token * token) {
    if (token != nullptr) {
        token->cancelled.store(true, std::memory_order_relaxed);
    }
}

void mg_asr_cancel_token_free(mg_asr_cancel_token * token) {
    delete token;
}

const char * mg_asr_result_text(const mg_asr_result * result) {
    return result != nullptr ? result->text.c_str() : nullptr;
}

int32_t mg_asr_result_piece_count(const mg_asr_result * result) {
    return result != nullptr ? static_cast<int32_t>(result->pieces.size()) : 0;
}

const mg_asr_piece * mg_asr_result_piece(const mg_asr_result * result, int32_t index) {
    if (index < 0 || index >= mg_asr_result_piece_count(result)) {
        return nullptr;
    }
    return &result->pieces[static_cast<size_t>(index)].view;
}

int32_t mg_asr_result_word_count(const mg_asr_result * result) {
    return result != nullptr ? static_cast<int32_t>(result->words.size()) : 0;
}

const mg_asr_word * mg_asr_result_word(const mg_asr_result * result, int32_t index) {
    if (index < 0 || index >= mg_asr_result_word_count(result)) {
        return nullptr;
    }
    return result->words[static_cast<size_t>(index)];
}

mg_asr_stats mg_asr_result_stats(const mg_asr_result * result) {
    return result != nullptr ? result->stats : mg_asr_stats{};
}

mg_asr_encoder_report mg_asr_result_encoder(const mg_asr_result * result) {
    return result != nullptr ? result->encoder : mg_asr_encoder_report{};
}

void mg_asr_result_free(mg_asr_result * result) {
    delete result;
}

}  // extern "C"
