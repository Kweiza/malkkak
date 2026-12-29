// mg-asr: 전사 엔진의 PC 명령줄 도구. C ABI 만 쓴다.
//
// 파일마다 JSON 한 줄을 표준 출력에 쓴다. reference/asr/transcribe_official.py 와
// 같은 칸을 쓰므로 bench/asr 가 둘을 똑같이 읽는다.
#include "malgyeol_asr.h"

#include <chrono>
#include <csignal>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <fstream>
#include <sstream>
#include <string>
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
    bool                     pieces       = false;
    bool                     verbose      = false;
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
};

// SIGTERM 을 받으면 하던 조각을 버리고 끝난 조각까지의 결과를 쓴 뒤 멈춘다.
mg_asr_cancel_token * g_stop = nullptr;

void on_terminate(int) {
    mg_asr_cancel(g_stop);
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

    const char * state = status == MG_ASR_OK ? "ok" : status == MG_ASR_CANCELLED ? "cancelled" : "truncated";
    std::printf("{\"file\": %s, \"status\": \"%s\", \"duration_ms\": %lld, \"text\": %s, \"words\": [",
                quoted(file.c_str()).c_str(), state, duration, quoted(mg_asr_result_text(result)).c_str());
    for (int32_t i = 0; i < mg_asr_result_word_count(result); ++i) {
        const mg_asr_word * word = mg_asr_result_word(result, i);
        std::printf("%s[%s, %lld, %lld]", i > 0 ? ", " : "", quoted(word->text).c_str(),
                    static_cast<long long>(word->start_ms), static_cast<long long>(word->end_ms));
    }
    std::printf("], \"piece_count\": %d, ", pieces);
    print_redo_summary(result);
    print_changes(result);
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
    std::printf(
        "\"elapsed_ms\": %.0f, \"mel_ms\": %.1f, \"encode_ms\": %.1f, \"decode_ms\": %.1f, "
        "\"nodes_cpu\": %lld, \"nodes_accelerator\": %lld, \"matmul_accelerator_ratio\": %.6f, "
        "\"engine\": {\"engine\": \"native\", \"runtime\": %s, \"model\": %s, \"precision\": %s, \"backend\": %s, \"device\": %s}}\n",
        stats.total_ms, stats.mel_ms, stats.encode_ms, stats.decode_ms, static_cast<long long>(stats.nodes_cpu),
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
    if (!progress.show) {
        return;
    }
    std::fprintf(stderr, "\r%d/%d 조각, %.0f%%", piece->index + 1, piece->count,
                 100.0 * static_cast<double>(piece->end_sample) / static_cast<double>(piece->total_samples));
    if (piece->index + 1 == piece->count) {
        std::fputc('\n', stderr);
    }
}

}  // namespace

int main(int argc, char ** argv) {
    const Options options = parse(argc, argv);
    if (options.verbose) {
        mg_asr_set_log_callback(print_log, nullptr);
    }

    mg_asr_word_list *  words   = options.words.empty() ? nullptr : read_word_list(options.words);
    mg_asr_engine *     engine  = nullptr;
    const auto          started = std::chrono::steady_clock::now();
    const mg_asr_status opened  = mg_asr_open(options.model.c_str(), options.backend, options.threads, &engine);
    if (opened != MG_ASR_OK) {
        std::fprintf(stderr, "모델을 못 열었다: %s\n", mg_asr_status_message(opened));
        return 1;
    }
    mg_asr_backend_info info = {};
    mg_asr_get_backend_info(engine, &info);
    const std::chrono::duration<double> open_time = std::chrono::steady_clock::now() - started;
    std::fprintf(stderr, "backend %s (%s), 가속기 %s, 모델 정밀도 %s, %s, 여는 데 %.1f초\n", info.backend,
                 info.device_description, info.is_accelerator ? "예" : "아니오", info.model_precision, info.runtime,
                 open_time.count());

    mg_asr_params params = mg_asr_default_params();
    params.language      = options.language.c_str();
    params.style         = options.style;
    params.start_sample  = options.start_sample;
    params.scratch_dir   = options.scratch.empty() ? nullptr : options.scratch.c_str();
    params.word_list     = words;
    params.on_piece      = on_piece;
    params.cancel        = g_stop = mg_asr_cancel_token_new();
    std::signal(SIGTERM, on_terminate);

    int  failures = 0;
    bool stopped  = false;
    for (const std::string & file : options.files) {
        Progress progress;
        progress.show    = options.files.size() == 1;
        progress.started = uptime_seconds();
        params.user_data = &progress;
        mg_asr_result *     result = nullptr;
        const mg_asr_status status = mg_asr_transcribe_file(engine, file.c_str(), &params, &result);
        if (result == nullptr) {
            std::fprintf(stderr, "%s: %s\n", file.c_str(), mg_asr_status_message(status));
            ++failures;
            continue;
        }
        print_result(file, status, result, info, options, progress);
        mg_asr_result_free(result);
        if (status == MG_ASR_CANCELLED) {
            stopped = true;
            break;
        }
    }
    std::signal(SIGTERM, SIG_DFL);
    mg_asr_word_list_free(words);
    mg_asr_cancel_token_free(params.cancel);
    mg_asr_close(engine);
    return stopped ? 128 + SIGTERM : failures == 0 ? 0 : 1;
}
