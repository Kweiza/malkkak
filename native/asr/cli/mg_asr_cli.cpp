// mg-asr: 전사 엔진의 PC 명령줄 도구. C ABI 만 쓴다.
//
// 파일마다 JSON 한 줄을 표준 출력에 쓴다. reference/asr/transcribe_official.py 와
// 같은 칸을 쓰므로 bench/asr 가 둘을 똑같이 읽는다.
#include "malgyeol_asr.h"
#include "malgyeol_npu_encoder.h"

#include <dlfcn.h>
#include <unistd.h>

#include <algorithm>
#include <chrono>
#include <csignal>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <fstream>
#include <memory>
#include <sstream>
#include <string>
#include <thread>
#include <vector>

namespace {

constexpr const char * kUsage =
    "쓰는 법: mg-asr --model <gguf> [옵션] <16kHz wav>...\n"
    "  --backend cpu|metal|vulkan   기본 cpu\n"
    "  --threads N                  기본 0(런타임이 정함)\n"
    "  --language ko|...|auto       기본 ko\n"
    "  --style verbatim|clean       기본 verbatim\n"
    "  --list <파일>                한 줄에 WAV 경로 하나\n"
    "  --start-sample N             이 샘플부터 이어서 전사\n"
    "  --scratch <폴더>             임시 PCM 을 둘 곳\n"
    "  --words 파일                 자주 쓰는 단어. 한 줄에 하나, 발음 별칭은 탭으로 나눠 뒤에 쓴다\n"
    "  --rehear                     글이 3초 이상 비었는데 말소리가 있는 곳을 다시 듣는다\n"
    "  --npu <폴더>                 encoder 를 NPU 에서. part0_ctx.onnx ... 이 있는 폴더. Android 만\n"
    "  --npu-lib <폴더>             libmalgyeol_npu.so 와 그것이 쓰는 라이브러리가 있는 폴더\n"
    "  --npu-batch N                한 번에 NPU 로 보낼 조각 수. 기본 0(라이브러리가 정함)\n"
    "  --npu-options <이름=값,...>  QNN EP 옵션. 기본은 라이브러리가 정함\n"
    "  --npu-or-cpu                 NPU 가 실패하면 까닭을 알리고 거기서부터 CPU 로 잇는다\n"
    "  --rest-file <파일>           이 파일이 있는 동안 조각 사이에서 쉰다(기기가 뜨거울 때)\n"
    "  --pieces                     조각별 구간, 글, 끝난 시각도 쓴다. 다시 푼 조각은 처음 글과 토막까지\n"
    "  --verbose                    런타임 로그를 표준 오류로\n";

struct Options {
    std::string              model;
    std::string              language = "ko";
    std::string              scratch;
    mg_asr_backend           backend      = MG_ASR_BACKEND_CPU;
    mg_asr_style             style        = MG_ASR_STYLE_VERBATIM;
    int                      threads      = 0;
    long long                start_sample = 0;
    std::string              words;
    bool                     rehear       = false;
    bool                     pieces       = false;
    bool                     verbose      = false;
    std::string              rest_file;
    std::string              npu_model;
    std::string              npu_library = ".";
    std::string              npu_options;
    int                      npu_batch  = 0;
    bool                     npu_or_cpu = false;
    std::vector<std::string> files;
};

[[noreturn]] void usage_error(const std::string & message) {
    std::fprintf(stderr, "%s\n\n%s", message.c_str(), kUsage);
    std::exit(2);
}

void append_list(const std::string & path, std::vector<std::string> & files) {
    std::ifstream in(path);
    if (!in) {
        usage_error("목록 파일을 못 연다: " + path);
    }
    for (std::string line; std::getline(in, line);) {
        if (!line.empty()) {
            files.push_back(line);
        }
    }
}

Options parse(int argc, char ** argv) {
    Options options;
    for (int i = 1; i < argc; ++i) {
        const std::string arg   = argv[i];
        const auto        value = [&]() -> std::string {
            if (i + 1 >= argc) {
                usage_error(arg + " 에 값이 없다");
            }
            return argv[++i];
        };
        if (arg == "--model") {
            options.model = value();
        } else if (arg == "--backend") {
            const std::string name = value();
            if (name == "cpu") {
                options.backend = MG_ASR_BACKEND_CPU;
            } else if (name == "metal") {
                options.backend = MG_ASR_BACKEND_METAL;
            } else if (name == "vulkan") {
                options.backend = MG_ASR_BACKEND_VULKAN;
            } else {
                usage_error("모르는 backend: " + name);
            }
        } else if (arg == "--threads") {
            options.threads = std::atoi(value().c_str());
        } else if (arg == "--language") {
            options.language = value();
        } else if (arg == "--style") {
            const std::string name = value();
            if (name != "verbatim" && name != "clean") {
                usage_error("모르는 style: " + name);
            }
            options.style = name == "clean" ? MG_ASR_STYLE_CLEAN : MG_ASR_STYLE_VERBATIM;
        } else if (arg == "--list") {
            append_list(value(), options.files);
        } else if (arg == "--start-sample") {
            options.start_sample = std::atoll(value().c_str());
        } else if (arg == "--scratch") {
            options.scratch = value();
        } else if (arg == "--words") {
            options.words = value();
        } else if (arg == "--rehear") {
            options.rehear = true;
        } else if (arg == "--npu") {
            options.npu_model = value();
        } else if (arg == "--npu-lib") {
            options.npu_library = value();
        } else if (arg == "--npu-batch") {
            options.npu_batch = std::atoi(value().c_str());
        } else if (arg == "--npu-options") {
            options.npu_options = value();
            std::replace(options.npu_options.begin(), options.npu_options.end(), ',', '\n');
        } else if (arg == "--npu-or-cpu") {
            options.npu_or_cpu = true;
        } else if (arg == "--rest-file") {
            options.rest_file = value();
        } else if (arg == "--pieces") {
            options.pieces = true;
        } else if (arg == "--verbose") {
            options.verbose = true;
        } else if (arg.rfind("--", 0) == 0) {
            usage_error("모르는 옵션: " + arg);
        } else {
            options.files.push_back(arg);
        }
    }
    if (options.model.empty() || options.files.empty()) {
        usage_error("모델과 WAV 가 있어야 한다");
    }
    if (!options.npu_model.empty() && options.backend != MG_ASR_BACKEND_CPU) {
        usage_error("--npu 면 나머지는 CPU 에서 돈다. --backend 를 함께 쓸 수 없다");
    }
    return options;
}

// 단어 파일을 읽어 목록을 만든다. 쓸 수 없는 줄이 있으면 그 줄을 알리고 멈춘다.
mg_asr_word_list * read_word_list(const std::string & path) {
    std::ifstream in(path);
    if (!in) {
        usage_error("단어 파일을 못 읽었다: " + path);
    }
    std::vector<std::vector<std::string>> rows;
    for (std::string line; std::getline(in, line);) {
        std::istringstream       fields(line);
        std::vector<std::string> row;
        for (std::string field; std::getline(fields, field, '\t');) {
            row.push_back(field);
        }
        if (!row.empty()) {
            rows.push_back(row);
        }
    }
    std::vector<std::vector<const char *>> readings;
    std::vector<mg_asr_list_word>          words;
    readings.reserve(rows.size());
    for (const auto & row : rows) {
        std::vector<const char *> & own = readings.emplace_back();
        for (size_t i = 1; i < row.size(); ++i) {
            own.push_back(row[i].c_str());
        }
        words.push_back({ row[0].c_str(), own.data(), static_cast<int32_t>(own.size()) });
        if (!mg_asr_list_word_valid(&words.back())) {
            usage_error("쓸 수 없는 단어: " + row[0]);
        }
    }
    mg_asr_word_list * list = nullptr;
    if (mg_asr_word_list_new(words.data(), static_cast<int32_t>(words.size()), &list) != MG_ASR_OK) {
        usage_error("단어가 너무 많다: " + path);
    }
    return list;
}

// 기기를 켠 뒤로 흐른 초. Android 의 /proc/uptime 과 같은 시계라 온도 기록과 맞춰 볼 수 있다.
double uptime_seconds() {
#if defined(__linux__)
    constexpr clockid_t kClock = CLOCK_BOOTTIME;
#else
    constexpr clockid_t kClock = CLOCK_MONOTONIC;
#endif
    timespec now = {};
    clock_gettime(kClock, &now);
    return static_cast<double>(now.tv_sec) + static_cast<double>(now.tv_nsec) * 1e-9;
}

// 파일 하나가 도는 동안의 시각.
struct Progress {
    bool                show    = false;
    double              started = 0;
    std::vector<double> finished;  // 조각마다
    std::string         rest_file;
    double              rested = 0;
};

// SIGTERM 을 받으면 하던 조각을 버리고 끝난 조각까지의 결과를 쓴 뒤 멈춘다.
mg_asr_cancel_token *      g_stop    = nullptr;
volatile std::sig_atomic_t g_stopped = 0;

void on_terminate(int) {
    g_stopped = 1;
    mg_asr_cancel(g_stop);
}

// 부르는 쪽이 쉬는 길은 on_piece 에서 돌아가지 않는 것이다. 앞서 돌던 묶음까지만 끝나고 새로 시작하지 않는다.
void rest(Progress & progress) {
    const double began = uptime_seconds();
    bool         any   = false;
    while (!progress.rest_file.empty() && g_stopped == 0 && access(progress.rest_file.c_str(), F_OK) == 0) {
        any = true;
        std::this_thread::sleep_for(std::chrono::milliseconds(200));
    }
    progress.rested += any ? uptime_seconds() - began : 0;
}

std::string quoted(const char * text) {
    std::string out = "\"";
    for (const char * p = text != nullptr ? text : ""; *p != '\0'; ++p) {
        const auto c = static_cast<unsigned char>(*p);
        if (c == '"' || c == '\\') {
            out += '\\';
            out += *p;
        } else if (c < 0x20) {
            char escaped[8];
            std::snprintf(escaped, sizeof escaped, "\\u%04x", c);
            out += escaped;
        } else {
            out += *p;
        }
    }
    return out + "\"";
}

// 다시 푼 조각에만 붙는 칸. 처음 글과 토막을 그대로 보인다.
void print_redo(const mg_asr_piece & piece) {
    if (piece.parts == nullptr) {
        return;
    }
    std::printf(", \"first_text\": %s, \"parts\": [", quoted(piece.first_text).c_str());
    for (int32_t i = 0; i < piece.part_count; ++i) {
        const mg_asr_part & part = piece.parts[i];
        std::printf("%s{\"begin_sample\": %lld, \"end_sample\": %lld, \"word_count\": %d, \"failed\": %s, \"text\": %s}",
                    i > 0 ? ", " : "", static_cast<long long>(part.begin_sample),
                    static_cast<long long>(part.end_sample), part.word_count, part.failed ? "true" : "false", quoted(part.text).c_str());
    }
    std::printf("]");
}

// 다시 푼 조각 수와 끝내 못 푼 구간. --pieces 없이도 늘 쓴다.
void print_redo_summary(const mg_asr_result * result) {
    int         redone = 0;
    std::string failed;
    for (int32_t i = 0; i < mg_asr_result_piece_count(result); ++i) {
        const mg_asr_piece * piece = mg_asr_result_piece(result, i);
        redone += piece->parts != nullptr;
        for (int32_t k = 0; k < piece->part_count; ++k) {
            if (const mg_asr_part & part = piece->parts[k]; part.failed) {
                failed += (failed.empty() ? "[" : ", [") + std::to_string(part.begin_sample) + ", " +
                          std::to_string(part.end_sample) + "]";
            }
        }
    }
    std::printf("\"redone_pieces\": %d, \"failed_samples\": [%s], ", redone, failed.c_str());
}

// 자주 쓰는 단어로 달라진 자리. --pieces 없이도 늘 쓴다. first_word 는 이 파일의 words 에서의
// 자리라, words 의 그 낱말들을 original 로 바꾸면 단어를 등록하지 않은 글이 된다.
void print_changes(const mg_asr_result * result) {
    std::printf("\"changes\": [");
    const char * separator = "";
    int32_t      before    = 0;
    for (int32_t i = 0; i < mg_asr_result_piece_count(result); ++i) {
        const mg_asr_piece * piece = mg_asr_result_piece(result, i);
        for (int32_t k = 0; k < piece->change_count; ++k) {
            const mg_asr_change & change = piece->changes[k];
            const std::string     text(piece->text + change.text_begin, piece->text + change.text_end);
            const int32_t         first = change.first_word >= 0 ? before + change.first_word : -1;
            std::printf("%s{\"list_index\": %d, \"first_word\": %d, \"word_count\": %d, \"original\": %s, "
                        "\"text\": %s, \"start_ms\": %lld, \"end_ms\": %lld, \"score_gap\": %.3f}",
                        separator, change.list_index, first, change.word_count, quoted(change.original).c_str(),
                        quoted(text.c_str()).c_str(),
                        static_cast<long long>(change.start_ms), static_cast<long long>(change.end_ms),
                        static_cast<double>(change.score_gap));
            separator = ", ";
        }
        before += piece->word_count;
    }
    std::printf("], ");
}

// 다시 들어 되찾은 말과 다시 들은 길이. --pieces 없이도 늘 쓴다. first_word 는 이 파일의 words 에서다.
void print_recovered(const mg_asr_result * result) {
    std::printf("\"recovered\": [");
    const char * separator = "";
    int32_t      before    = 0;
    int32_t      spans     = 0;
    int64_t      samples   = 0;
    for (int32_t i = 0; i < mg_asr_result_piece_count(result); ++i) {
        const mg_asr_piece * piece = mg_asr_result_piece(result, i);
        for (int32_t k = 0; k < piece->recovered_count; ++k) {
            const mg_asr_recovered & r = piece->recovered[k];
            const std::string        text(piece->text + r.text_begin, piece->text + r.text_end);
            std::printf("%s{\"first_word\": %d, \"word_count\": %d, \"text\": %s, \"start_ms\": %lld, \"end_ms\": %lld}",
                        separator, before + r.first_word, r.word_count, quoted(text.c_str()).c_str(),
                        static_cast<long long>(r.start_ms), static_cast<long long>(r.end_ms));
            separator = ", ";
        }
        before += piece->word_count;
        spans += piece->reheard_count;
        samples += piece->reheard_samples;
    }
    std::printf("], \"reheard_count\": %d, \"reheard_samples\": %lld, ", spans, static_cast<long long>(samples));
}

const char * state_name(mg_asr_status status) {
    switch (status) {
        case MG_ASR_OK: return "ok";
        case MG_ASR_CANCELLED: return "cancelled";
        case MG_ASR_ENCODER_FAILED: return "encoder_failed";
        default: return "truncated";
    }
}

void print_result(const std::string &         file,
                  mg_asr_status               status,
                  const mg_asr_result *       result,
                  const mg_asr_backend_info & info,
                  const Options &             options,
                  const Progress &            progress) {
    const int32_t        pieces   = mg_asr_result_piece_count(result);
    const mg_asr_piece * last     = mg_asr_result_piece(result, pieces - 1);
    const mg_asr_stats   stats    = mg_asr_result_stats(result);
    const long long      duration = last != nullptr ? last->total_samples * 1000 / 16000 : 0;

    std::printf("{\"file\": %s, \"status\": \"%s\", \"duration_ms\": %lld, \"text\": %s, \"words\": [",
                quoted(file.c_str()).c_str(), state_name(status), duration, quoted(mg_asr_result_text(result)).c_str());
    for (int32_t i = 0; i < mg_asr_result_word_count(result); ++i) {
        const mg_asr_word * word = mg_asr_result_word(result, i);
        std::printf("%s[%s, %lld, %lld]", i > 0 ? ", " : "", quoted(word->text).c_str(),
                    static_cast<long long>(word->start_ms), static_cast<long long>(word->end_ms));
    }
    std::printf("], \"piece_count\": %d, ", pieces);
    print_redo_summary(result);
    print_changes(result);
    print_recovered(result);
    if (options.pieces) {
        std::printf("\"started_s\": %.3f, \"pieces\": [", progress.started);
        for (int32_t i = 0; i < pieces; ++i) {
            const mg_asr_piece * piece = mg_asr_result_piece(result, i);
            std::printf("%s{\"begin_sample\": %lld, \"end_sample\": %lld, \"finished_s\": %.3f, \"word_count\": %d, \"text\": %s",
                        i > 0 ? ", " : "", static_cast<long long>(piece->begin_sample),
                        static_cast<long long>(piece->end_sample), progress.finished[static_cast<size_t>(i)],
                        piece->word_count, quoted(piece->text).c_str());
            print_redo(*piece);
            std::printf("}");
        }
        std::printf("], ");
    }
    const mg_asr_encoder_report encoder = mg_asr_result_encoder(result);
    std::printf("\"encoder\": {\"device\": %s, \"batches\": %d, \"pieces\": %d, \"encode_ms\": %.1f, "
                "\"nodes_cpu\": %lld, \"nodes_accelerator\": %lld, \"error\": %s}, ",
                quoted(encoder.device).c_str(), encoder.batches, encoder.pieces, encoder.encode_ms,
                static_cast<long long>(encoder.nodes_cpu), static_cast<long long>(encoder.nodes_accelerator),
                encoder.error != nullptr ? quoted(encoder.error).c_str() : "null");
    std::printf(
        "\"rested_s\": %.1f, \"elapsed_ms\": %.0f, \"mel_ms\": %.1f, \"encode_ms\": %.1f, \"decode_ms\": %.1f, "
        "\"nodes_cpu\": %lld, \"nodes_accelerator\": %lld, \"matmul_accelerator_ratio\": %.6f, "
        "\"engine\": {\"engine\": \"native\", \"runtime\": %s, \"model\": %s, \"precision\": %s, \"backend\": %s, \"device\": %s}}\n",
        progress.rested, stats.total_ms, stats.mel_ms, stats.encode_ms, stats.decode_ms, static_cast<long long>(stats.nodes_cpu),
        static_cast<long long>(stats.nodes_accelerator), stats.matmul_accelerator_ratio, quoted(info.runtime).c_str(),
        quoted(options.model.substr(options.model.find_last_of('/') + 1).c_str()).c_str(), quoted(info.model_precision).c_str(),
        quoted(info.backend).c_str(),
        quoted(info.device_description).c_str());
    std::fflush(stdout);
}

void print_log(mg_asr_log_level, const char * message, void *) {
    std::fprintf(stderr, "%s", message);
    if (message[0] != '\0' && message[std::strlen(message) - 1] != '\n') {
        std::fputc('\n', stderr);
    }
}

void on_piece(const mg_asr_piece * piece, void * user_data) {
    Progress & progress = *static_cast<Progress *>(user_data);
    progress.finished.push_back(uptime_seconds());
    if (progress.show) {
        std::fprintf(stderr, "\r%d/%d 조각, %.0f%%", piece->index + 1, piece->count,
                     100.0 * static_cast<double>(piece->end_sample) / static_cast<double>(piece->total_samples));
        if (piece->index + 1 == piece->count) {
            std::fputc('\n', stderr);
        }
    }
    if (piece->index + 1 < piece->count) {
        rest(progress);
    }
}

// libmalgyeol_npu.so 는 있을 때만 연다. 전사 라이브러리와 이 도구는 그것 없이도 돈다.
class Npu {
  public:
    explicit Npu(const Options & options) {
        const std::string library = options.npu_library + "/libmalgyeol_npu.so";
        void * const      handle  = dlopen(library.c_str(), RTLD_NOW | RTLD_LOCAL);
        if (handle == nullptr) {
            error_ = dlerror();
            return;
        }
        find(handle, "mg_npu_encoder_open", open_);
        find(handle, "mg_npu_encoder_close", close_);
        find(handle, "mg_npu_encoder_for_asr", for_asr_);
        find(handle, "mg_npu_last_error", last_error_);
        if (!error_.empty()) {
            return;
        }
        const mg_npu_encoder_options wanted = { options.npu_library.c_str(), options.npu_model.c_str(),
                                                options.npu_options.empty() ? nullptr : options.npu_options.c_str(),
                                                options.npu_batch };
        encoder_ = open_(&wanted);
        if (encoder_ == nullptr) {
            error_ = last_error_();
        }
    }

    ~Npu() {
        if (encoder_ != nullptr) {
            close_(encoder_);
        }
    }

    Npu(const Npu &)             = delete;
    Npu & operator=(const Npu &) = delete;

    const std::string & error() const { return error_; }  // 비어 있으면 열렸다
    mg_asr_encoder      encoder() const { return for_asr_(encoder_); }

  private:
    template <typename Function>
    void find(void * handle, const char * name, Function *& into) {
        into = reinterpret_cast<Function *>(dlsym(handle, name));
        if (into == nullptr) {
            error_ = std::string(name) + " 이 없다";
        }
    }

    decltype(mg_npu_encoder_open) *    open_       = nullptr;
    decltype(mg_npu_encoder_close) *   close_      = nullptr;
    decltype(mg_npu_encoder_for_asr) * for_asr_    = nullptr;
    decltype(mg_npu_last_error) *      last_error_ = nullptr;
    mg_npu_encoder *                   encoder_    = nullptr;
    std::string                        error_;
};

// 엔진과, 있으면 그것이 쓰는 NPU encoder. NPU 가 실패하면 use_own_encoder 로 바꾼다.
class Engine {
  public:
    explicit Engine(const Options & options) : options_(options) {
        if (options.npu_model.empty()) {
            use_own_encoder();
            return;
        }
        npu_ = std::make_unique<Npu>(options);
        if (npu_->error().empty()) {
            const mg_asr_encoder encoder = npu_->encoder();
            opened([&] { return mg_asr_open_with_encoder(options.model.c_str(), &encoder, options.threads, &engine_); });
            return;
        }
        std::fprintf(stderr, "NPU 를 못 열었다: %s\n", npu_->error().c_str());
        if (options.npu_or_cpu) {
            use_own_encoder();
        }
    }

    ~Engine() { mg_asr_close(engine_); }

    Engine(const Engine &)             = delete;
    Engine & operator=(const Engine &) = delete;

    // 모델의 encoder 를 쓰는 엔진으로 바꾼다. NPU 를 골랐으면 --backend 는 늘 CPU 다.
    void use_own_encoder() {
        mg_asr_close(engine_);
        engine_ = nullptr;
        npu_.reset();
        opened([&] { return mg_asr_open(options_.model.c_str(), options_.backend, options_.threads, &engine_); });
    }

    mg_asr_engine *             get() const { return engine_; }  // 못 열었으면 NULL
    const mg_asr_backend_info & info() const { return info_; }

  private:
    template <typename Open>
    void opened(Open open) {
        const auto          started = std::chrono::steady_clock::now();
        const mg_asr_status status  = open();
        if (status != MG_ASR_OK) {
            std::fprintf(stderr, "모델을 못 열었다: %s\n", mg_asr_status_message(status));
            return;
        }
        mg_asr_get_backend_info(engine_, &info_);
        const std::chrono::duration<double> took = std::chrono::steady_clock::now() - started;
        std::fprintf(stderr, "backend %s (%s), 가속기 %s, encoder %s, 모델 정밀도 %s, %s, 여는 데 %.1f초\n", info_.backend,
                     info_.device_description, info_.is_accelerator ? "예" : "아니오",
                     npu_ != nullptr ? npu_->encoder().device : info_.backend, info_.model_precision, info_.runtime,
                     took.count());
    }

    const Options &      options_;
    std::unique_ptr<Npu> npu_;  // 엔진보다 오래 산다
    mg_asr_engine *      engine_ = nullptr;
    mg_asr_backend_info  info_   = {};
};

}  // namespace

int main(int argc, char ** argv) {
    const Options options = parse(argc, argv);
    if (options.verbose) {
        mg_asr_set_log_callback(print_log, nullptr);
    }

    mg_asr_word_list * words = options.words.empty() ? nullptr : read_word_list(options.words);
    Engine engine(options);

    mg_asr_params params = mg_asr_default_params();
    params.language      = options.language.c_str();
    params.style         = options.style;
    params.scratch_dir   = options.scratch.empty() ? nullptr : options.scratch.c_str();
    params.word_list     = words;
    params.rehear_missed = options.rehear;
    params.on_piece      = on_piece;
    params.cancel        = g_stop = mg_asr_cancel_token_new();
    std::signal(SIGTERM, on_terminate);

    int  failures = 0;
    bool stopped  = false;
    for (size_t i = 0; i < options.files.size() && !stopped && engine.get() != nullptr; ++i) {
        const std::string & file = options.files[i];
        params.start_sample      = options.start_sample;
        for (bool again = true; again && engine.get() != nullptr;) {
            again = false;
            Progress progress;
            progress.show      = options.files.size() == 1;
            progress.rest_file = options.rest_file;
            progress.started   = uptime_seconds();
            params.user_data   = &progress;
            mg_asr_result *     result = nullptr;
            const mg_asr_status status = mg_asr_transcribe_file(engine.get(), file.c_str(), &params, &result);
            if (result == nullptr) {
                std::fprintf(stderr, "%s: %s\n", file.c_str(), mg_asr_status_message(status));
                ++failures;
                break;
            }
            print_result(file, status, result, engine.info(), options, progress);
            if (status == MG_ASR_ENCODER_FAILED) {
                std::fprintf(stderr, "NPU 가 실패했다: %s\n", mg_asr_result_encoder(result).error);
                if (const int32_t done = mg_asr_result_piece_count(result); done > 0) {
                    params.start_sample = mg_asr_result_piece(result, done - 1)->end_sample;
                }
                again = options.npu_or_cpu;
                failures += !again;
            }
            mg_asr_result_free(result);
            stopped = status == MG_ASR_CANCELLED;
            if (again) {
                std::fprintf(stderr, "샘플 %lld 부터 CPU 로 잇는다\n", static_cast<long long>(params.start_sample));
                engine.use_own_encoder();
            }
        }
    }
    std::signal(SIGTERM, SIG_DFL);
    mg_asr_word_list_free(words);
    mg_asr_cancel_token_free(params.cancel);
    return engine.get() == nullptr ? 1 : stopped ? 128 + SIGTERM : failures == 0 ? 0 : 1;
}
