// 16 kHz WAV 를 mono float32 로 풀어 메모리 매핑한다.
//
// 런타임은 이어진 float32 배열을 받는다. PCM 전체를 힙에 올리는 대신 파일을
// 매핑해 넘기면 지금 읽는 조각의 페이지만 물리 메모리에 있고, 쓴 페이지는
// 운영체제가 언제든 되가져갈 수 있다.
#pragma once

#include <atomic>
#include <cstdint>
#include <string>

namespace mg {

constexpr int kSampleRate = 16000;

enum class PcmStatus { ok, not_found, io_error, unsupported, cancelled };

class PcmSource {
public:
    PcmSource() = default;
    ~PcmSource();
    PcmSource(const PcmSource &)             = delete;
    PcmSource & operator=(const PcmSource &) = delete;

    // scratch_dir 이 비면 시스템 임시 폴더를 쓴다. 임시 파일은 만들자마자 이름을
    // 지우므로 프로세스가 죽어도 남지 않는다. 이미 mono float32 인 WAV 는 임시
    // 파일 없이 그대로 매핑한다. cancelled 가 참이 되면 푸는 도중에 멈춘다.
    PcmStatus open(const std::string &       wav_path,
                   const std::string &       scratch_dir,
                   const std::atomic<bool> * cancelled = nullptr);

    const float * data() const { return data_; }

    int64_t size() const { return size_; }

private:
    bool map(int fd, int64_t byte_offset, int64_t n_samples);

    void *        mapping_       = nullptr;
    uint64_t      mapping_bytes_ = 0;
    const float * data_          = nullptr;
    int64_t       size_          = 0;
};

}  // namespace mg
