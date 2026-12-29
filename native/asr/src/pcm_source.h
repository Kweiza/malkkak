// 16 kHz WAV 를 mono float32 로 읽는다.
//
// 런타임은 조각을 풀 때마다 그 조각의 표본만 달라고 한다. 음성 전체를 float32 로 풀어 두면
// 한 시간에 230 MB 이고, 힙이든 임시 파일이든 그만큼의 메모리나 페이지 캐시가 든다. 그래서
// 원본에서 그때그때 읽는다. 이어 하기, 한도에 걸린 조각 다시 풀기, 빠진 말 다시 듣기는
// 아무 자리나 다시 읽으면 된다.
#pragma once

#include <atomic>
#include <cstdint>
#include <string>

namespace mg {

constexpr int kSampleRate = 16000;

enum class PcmStatus { ok, not_found, io_error, unsupported, cancelled };

struct WavFormat {
    enum class Encoding { pcm16, pcm24, pcm32, float32 };

    Encoding encoding    = Encoding::pcm16;
    int      channels    = 1;
    int      frame_bytes = 0;
    int64_t  data_offset = 0;
    int64_t  frames      = 0;
};

class PcmSource {
public:
    PcmSource() = default;
    ~PcmSource();
    PcmSource(const PcmSource &)             = delete;
    PcmSource & operator=(const PcmSource &) = delete;

    // 정수 PCM 은 머리말만 읽는다. float32 는 유한하지 않은 값이 있으면 unsupported 로
    // 거절하느라 한 번 훑는다. cancelled 가 참이 되면 훑다가 멈춘다.
    //
    // 열어 둔 동안 파일의 이름을 지우는 것은 괜찮다. 내용을 바꾸거나 줄이면 안 된다.
    PcmStatus open(const std::string & wav_path, const std::atomic<bool> * cancelled = nullptr);

    // 표본 [begin, begin + n) 을 out 에 쓴다. 0 <= begin, begin + n <= size() 여야 한다.
    // 여러 스레드가 함께 불러도 된다. 읽지 못하면 false.
    bool read(int64_t begin, int64_t n, float * out) const;

    int64_t size() const { return wav_.frames; }

private:
    void      close();
    PcmStatus parse();
    PcmStatus check_finite(const std::atomic<bool> * cancelled) const;

    int       fd_ = -1;
    WavFormat wav_;
};

}  // namespace mg
