// 녹음 하나의 화자 분리. PCM -> 멜 -> [cache | fifo | chunk | right context] 추론 -> 확률.
#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <vector>

#include "encoder.h"
#include "malgyeol_diar.h"
#include "mel_frontend.h"
#include "speaker_cache.h"

namespace mg::diar {

class Session {
public:
    // 설정이 틀리면 Error(MG_DIAR_INVALID_ARGUMENT).
    Session(std::shared_ptr<const EncoderModel> model, const mg_diar_config& config);

    // 둘 다 취소되면 false. 받아들인 표본 수는 consumed 에 남는다.
    bool push(const float* pcm, size_t n, size_t& consumed);
    bool flush();

    int64_t samples_accepted() const { return frontend_.state().samples_seen; }
    int64_t frames_available() const;
    size_t read(float* probs, size_t capacity_frames, int64_t& first_frame);

    std::vector<uint8_t> save() const;
    void load(const uint8_t* data, size_t n);

    void set_cancelled(bool value) { cancel_.store(value, std::memory_order_relaxed); }
    int n_speakers() const { return model_->config().n_speakers; }

private:
    // 녹음이 끝나지 않았으면 조각이 다 찼을 때만, 끝났으면 남은 것을 모두 추론한다.
    bool run_ready_steps();
    bool run_step(int chunk_mel, int context_mel);
    int mel_available() const {
        return static_cast<int>(mel_.size() / static_cast<size_t>(model_->config().n_mels));
    }
    void check_usable() const;

    std::shared_ptr<const EncoderModel> model_;
    mg_diar_config config_;
    std::atomic<bool> cancel_{false};
    EncoderRunner runner_;
    MelFrontend frontend_;
    SpeakerCache cache_;
    std::vector<float> mel_;    // 다음 조각의 첫 프레임부터
    std::vector<float> probs_;  // 아직 꺼내지 않은 확률
    int64_t probs_first_ = 0;
    bool ended_ = false;   // flush 가 불렸다
    bool broken_ = false;  // 예외로 상태가 어중간해졌다
};

}  // namespace mg::diar
