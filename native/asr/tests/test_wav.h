// 시험이 음성을 메모리로도 파일로도 줄 수 있게 한다. 엔진은 둘에서 같은 답을 내야 한다.
#pragma once

#include "check.h"
#include "pcm_source.h"

#include <unistd.h>

#include <cstdint>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <string>
#include <type_traits>
#include <vector>

inline std::vector<float> read_wav(const char * path, int64_t at_least) {
    mg::PcmSource source;
    CHECK(source.open(path) == mg::PcmStatus::ok);
    CHECK(source.size() >= at_least);
    std::vector<float> pcm(static_cast<size_t>(source.size()));
    CHECK(source.read(0, source.size(), pcm.data()));
    return pcm;
}

// 임시 폴더의 mono WAV. float 는 float32 로, int16_t 는 PCM 16bit 로 값이 그대로 담긴다.
class WavFile {
public:
    template <typename Sample>
    explicit WavFile(const std::vector<Sample> & pcm) : sample_bytes_(sizeof(Sample)) {
        static_assert(std::is_same_v<Sample, float> || std::is_same_v<Sample, int16_t>);
        static int count = 0;
        path_ = std::filesystem::temp_directory_path() /
                ("mg-asr-test-" + std::to_string(::getpid()) + "-" + std::to_string(count++) + ".wav");
        const auto    bytes = static_cast<uint32_t>(pcm.size() * sizeof(Sample));
        std::ofstream out(path_, std::ios::binary);
        const auto    put = [&](const auto & value) { out.write(reinterpret_cast<const char *>(&value), sizeof value); };
        out.write("RIFF", 4);
        put(uint32_t{ kHeader - 8 + bytes });
        out.write("WAVEfmt ", 8);
        put(uint32_t{ 16 });
        put(static_cast<uint16_t>(std::is_same_v<Sample, float> ? 3 : 1));
        put(uint16_t{ 1 });
        put(uint32_t{ mg::kSampleRate });
        put(static_cast<uint32_t>(mg::kSampleRate * sizeof(Sample)));
        put(static_cast<uint16_t>(sizeof(Sample)));
        put(static_cast<uint16_t>(8 * sizeof(Sample)));
        out.write("data", 4);
        put(bytes);
        out.write(reinterpret_cast<const char *>(pcm.data()), bytes);
        CHECK(out.good());
    }
    ~WavFile() {
        std::error_code ignored;
        std::filesystem::remove(path_, ignored);
    }
    WavFile(const WavFile &)             = delete;
    WavFile & operator=(const WavFile &) = delete;

    std::string path() const { return path_.string(); }

    // 표본 `n_samples` 뒤를 잘라 그 뒤를 읽지 못하게 한다.
    void cut(int64_t n_samples) const {
        std::filesystem::resize_file(path_, static_cast<uintmax_t>(kHeader + n_samples * sample_bytes_));
    }

private:
    static constexpr uint32_t kHeader = 44;

    std::filesystem::path path_;
    int64_t               sample_bytes_;
};
