// PC 와 adb shell 에서 함께 쓰는 명령줄 도구. C ABI 만 쓴다.
//
//   mg-diar --model M.gguf --wav in.wav --out probs.f32 [--preset offline] [--threads 4]
//           [--push-samples 16000] [--save-restore-every N]
//   mg-diar --print-presets
//
// probs.f32 는 프레임(10 ms) x 화자 8 의 float32 다. 표준 출력에는 JSON 한 줄을 쓴다.
#include <sys/resource.h>

#include <algorithm>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <map>
#include <memory>
#include <string>
#include <vector>

#include "malgyeol_diar.h"

namespace {

[[noreturn]] void die(const std::string& message) {
    std::fprintf(stderr, "mg-diar: %s\n", message.c_str());
    std::exit(1);
}

void check(mg_diar_status status, const char* what) {
    if (status != MG_DIAR_OK) {
        die(std::string(what) + ": " + mg_diar_status_name(status) + ": " + mg_diar_last_error());
    }
}

struct FileCloser {
    void operator()(std::FILE* f) const { std::fclose(f); }
};
using File = std::unique_ptr<std::FILE, FileCloser>;

File open_file(const std::string& path, const char* mode) {
    File f(std::fopen(path.c_str(), mode));
    if (!f) die("cannot open " + path);
    return f;
}

// 16 kHz mono 16 bit WAV 만 읽는다. 통째로 올리지 않고 조각씩 읽는다.
class WavReader {
public:
    explicit WavReader(const std::string& path) : file_(open_file(path, "rb")) {
        char riff[12];
        if (!read(riff, 12) || std::memcmp(riff, "RIFF", 4) || std::memcmp(riff + 8, "WAVE", 4)) {
            die("not a WAV file: " + path);
        }
        bool format_ok = false;
        while (true) {
            char id[4];
            uint32_t size;
            if (!read(id, 4) || !read(&size, 4)) die("no data chunk: " + path);
            if (!std::memcmp(id, "fmt ", 4) && size >= 16) {
                std::vector<char> body(size + (size & 1));
                if (!read(body.data(), body.size())) die("damaged WAV: " + path);
                uint16_t tag, channels, bits;
                uint32_t rate;
                std::memcpy(&tag, body.data(), 2);
                std::memcpy(&channels, body.data() + 2, 2);
                std::memcpy(&rate, body.data() + 4, 4);
                std::memcpy(&bits, body.data() + 14, 2);
                format_ok = (tag == 1 || tag == 0xFFFE) && channels == 1 && rate == 16000 && bits == 16;
            } else if (!std::memcmp(id, "data", 4)) {
                if (!format_ok) die("need 16 kHz mono 16-bit PCM: " + path);
                left_ = size / 2;
                return;
            } else if (std::fseek(file_.get(), static_cast<long>(size + (size & 1)), SEEK_CUR)) {
                die("damaged WAV: " + path);
            }
        }
    }
    size_t next(int16_t* out, size_t n) {
        const size_t got = std::fread(out, 2, std::min(n, left_), file_.get());
        left_ -= got;
        return got;
    }

private:
    bool read(void* out, size_t n) { return std::fread(out, 1, n, file_.get()) == n; }
    File file_;
    size_t left_ = 0;
};

const std::vector<std::pair<const char*, mg_diar_preset>> kPresets = {
    {"offline", MG_DIAR_PRESET_OFFLINE},
    {"low_latency", MG_DIAR_PRESET_LOW_LATENCY},
    {"very_low_latency", MG_DIAR_PRESET_VERY_LOW_LATENCY},
    {"ultra_low_latency", MG_DIAR_PRESET_ULTRA_LOW_LATENCY},
};

mg_diar_config preset_config(const std::string& name) {
    for (const auto& [key, preset] : kPresets) {
        if (name == key) {
            mg_diar_config config;
            check(mg_diar_preset_config(preset, &config), "preset");
            return config;
        }
    }
    die("unknown preset " + name);
}

void print_presets() {
    std::printf("{");
    for (size_t i = 0; i < kPresets.size(); ++i) {
        const mg_diar_config c = preset_config(kPresets[i].first);
        std::printf("%s\"%s\": [%d, %d, %d, %d, %d]", i ? ", " : "", kPresets[i].first,
                    c.speaker_cache_frames, c.fifo_frames, c.chunk_frames, c.right_context_frames,
                    c.cache_update_period);
    }
    std::printf("}\n");
}

double peak_rss_mib() {
    rusage usage{};
    getrusage(RUSAGE_SELF, &usage);
#ifdef __APPLE__
    return static_cast<double>(usage.ru_maxrss) / (1024.0 * 1024.0);
#else
    return static_cast<double>(usage.ru_maxrss) / 1024.0;
#endif
}

using Clock = std::chrono::steady_clock;
double seconds_since(Clock::time_point start) {
    return std::chrono::duration<double>(Clock::now() - start).count();
}

}  // namespace

int main(int argc, char** argv) {
    std::map<std::string, std::string> options{{"preset", "offline"}, {"threads", "4"},
                                               {"push-samples", "16000"},
                                               {"save-restore-every", "0"}};
    for (int i = 1; i < argc; ++i) {
        const std::string arg = argv[i];
        if (arg == "--print-presets") {
            print_presets();
            return 0;
        }
        if (arg.rfind("--", 0) != 0 || i + 1 >= argc) die("unexpected argument " + arg);
        options[arg.substr(2)] = argv[++i];
    }
    for (const char* required : {"model", "wav", "out"}) {
        if (!options.count(required)) die(std::string("missing --") + required);
    }
    const size_t push_samples = std::strtoul(options["push-samples"].c_str(), nullptr, 10);
    const long restore_every = std::strtol(options["save-restore-every"].c_str(), nullptr, 10);
    if (push_samples == 0) die("--push-samples must be positive");

    const Clock::time_point load_start = Clock::now();
    mg_diar_model* model = nullptr;
    check(mg_diar_model_open(options["model"].c_str(), &model), "open model");
    const double load_seconds = seconds_since(load_start);
    mg_diar_model_info info;
    check(mg_diar_model_get_info(model, &info), "model info");
    mg_diar_config config = preset_config(options["preset"]);
    config.n_threads = std::atoi(options["threads"].c_str());
    mg_diar_session* session = nullptr;
    check(mg_diar_session_open(model, &config, &session), "open session");

    WavReader wav(options["wav"]);
    const File out = open_file(options["out"], "wb");
    std::vector<int16_t> pcm(push_samples);
    std::vector<float> probs(static_cast<size_t>(info.n_speakers) * 4096);
    int64_t frames = 0;
    size_t samples = 0, state_bytes = 0;

    const auto drain = [&] {
        size_t n = 0;
        int64_t first = 0;
        do {
            check(mg_diar_read_frames(session, probs.data(), 4096, &first, &n), "read");
            if (n && first != frames) die("frame numbers are not contiguous");
            const size_t values = n * static_cast<size_t>(info.n_speakers);
            if (std::fwrite(probs.data(), sizeof(float), values, out.get()) != values) die("write failed");
            frames += static_cast<int64_t>(n);
        } while (n);
    };
    const auto save_and_restore = [&] {
        size_t size = 0;
        check(mg_diar_state_size(session, &size), "state size");
        std::vector<uint8_t> state(size);
        check(mg_diar_state_save(session, state.data(), state.size(), &size), "state save");
        state_bytes = std::max(state_bytes, size);
        mg_diar_session_close(session);
        check(mg_diar_session_open(model, &config, &session), "reopen session");
        check(mg_diar_state_load(session, state.data(), size), "state load");
    };

    const Clock::time_point run_start = Clock::now();
    long pushes = 0;
    while (const size_t n = wav.next(pcm.data(), pcm.size())) {
        check(mg_diar_push_i16(session, pcm.data(), n, nullptr), "push");
        samples += n;
        if (restore_every > 0 && ++pushes % restore_every == 0) save_and_restore();
        drain();
    }
    check(mg_diar_flush(session), "flush");
    drain();
    const double run_seconds = seconds_since(run_start);
    const double audio_seconds = static_cast<double>(samples) / info.sample_rate;

    std::printf(
        "{\"frames\": %lld, \"audio_seconds\": %.3f, \"load_seconds\": %.3f, \"seconds\": %.3f, "
        "\"rtf\": %.5f, \"peak_rss_mib\": %.1f, \"state_bytes\": %zu, \"threads\": %d, "
        "\"preset\": \"%s\", \"weight_type\": \"%s\", \"backend\": \"cpu\"}\n",
        static_cast<long long>(frames), audio_seconds, load_seconds, run_seconds,
        audio_seconds > 0 ? run_seconds / audio_seconds : 0.0, peak_rss_mib(), state_bytes,
        config.n_threads, options["preset"].c_str(), info.weight_type);
    mg_diar_session_close(session);
    mg_diar_model_close(model);
    return 0;
}
