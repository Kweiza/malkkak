// 공식 전처리(NeMo AudioToMelSpectrogramPreprocessor, normalize=NA)를 스트리밍으로 옮긴 것.
// 프레임 t 는 pre-emphasis 를 거친 표본 [hop*t - win/2, hop*t + win/2) 만 본다. 그래서 표본이
// 어떤 크기로 나뉘어 들어와도 값이 같다.
#pragma once

#include <cstddef>
#include <cstdint>
#include <memory>
#include <vector>

namespace mg::diar {

struct MelConfig {
    int n_fft = 512;
    int win_length = 400;
    int hop_length = 160;
    int n_mels = 128;
    float preemphasis = 0.97f;
    float log_guard = 0.0f;
    std::vector<float> window;      // win_length
    std::vector<float> filterbank;  // n_mels x (n_fft/2 + 1)
};

// 계산표. 바뀌지 않으므로 여러 세션이 나눠 쓴다.
class MelTables {
public:
    explicit MelTables(MelConfig config);
    const MelConfig& config() const { return config_; }
    // win_length 개의 pre-emphasis 표본에서 로그 멜 한 프레임(n_mels 개)을 만든다.
    void frame(const float* samples, float* out) const;

private:
    struct Band {
        int first = 0;
        int last = 0;  // [first, last)
    };
    MelConfig config_;
    std::vector<Band> bands_;
    std::vector<double> cos_, sin_;
    std::vector<int> bit_reverse_;
};

struct MelState {
    int64_t samples_seen = 0;
    int64_t frames_done = 0;
    float previous_sample = 0.0f;
    std::vector<float> tail;  // 다음 프레임의 창이 시작하는 곳부터의 표본
};

class MelFrontend {
public:
    explicit MelFrontend(std::shared_ptr<const MelTables> tables);
    // 표본을 받고, 창이 다 찬 프레임을 out 뒤에 붙인다.
    void push(const float* pcm, size_t n, std::vector<float>& out);
    // 녹음 끝. 끝을 0 으로 채워 남은 프레임을 낸다. 전체 프레임 수는 표본 수 / hop.
    void finish(std::vector<float>& out);

    const MelState& state() const { return state_; }
    // 앞뒤가 안 맞으면 std::invalid_argument.
    void set_state(MelState state);

private:
    void emit_ready(std::vector<float>& out, int64_t frame_limit);

    std::shared_ptr<const MelTables> tables_;
    MelState state_;
};

}  // namespace mg::diar
