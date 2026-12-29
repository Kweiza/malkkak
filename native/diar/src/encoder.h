// Nemotron 3 Diarization 신경망. 가중치(EncoderModel)는 바뀌지 않아 세션끼리 나눠 쓰고,
// 계산 버퍼와 스레드(EncoderRunner)는 세션마다 따로 둔다.
#pragma once

#include <atomic>
#include <memory>
#include <string>
#include <vector>

#include "ggml-alloc.h"
#include "ggml-backend.h"
#include "ggml.h"
#include "mel_frontend.h"
#include "speaker_cache.h"

namespace mg::diar {

struct NetworkConfig {
    int sample_rate = 0;
    int n_layers = 0;
    int n_heads = 0;
    int d_model = 0;
    int d_ff = 0;
    int d_head = 0;
    int subsampling = 0;  // 인코더 한 프레임의 멜 프레임 수
    int max_positions = 0;
    int n_speakers = 0;
    int n_mels = 0;
    float rope_base = 0.0f;
    float norm_eps = 0.0f;
};

struct Linear {
    ggml_tensor* weight = nullptr;
    ggml_tensor* bias = nullptr;
};

struct Layer {
    Linear norm1, qkv, attn_out, norm2, ffn_up, ffn_down;
};

struct Weights {
    Linear embed, embed_norm, final_norm, proj, upsample, dense, out;
    std::vector<Layer> layers;
};

class EncoderModel {
public:
    // 실패하면 Error(MG_DIAR_IO_ERROR).
    static std::shared_ptr<const EncoderModel> load(const std::string& path);
    ~EncoderModel();
    EncoderModel(const EncoderModel&) = delete;
    EncoderModel& operator=(const EncoderModel&) = delete;

    const NetworkConfig& config() const { return config_; }
    const Weights& weights() const { return weights_; }
    std::shared_ptr<const MelTables> mel_tables() const { return mel_tables_; }
    // 길이 설정(cache, fifo, period)은 비워 둔, 모델이 정하는 캐시 규칙.
    const SpeakerCacheConfig& cache_rules() const { return cache_rules_; }
    const std::string& revision() const { return revision_; }
    const std::string& weight_type() const { return weight_type_; }
    // 저장된 상태가 같은 모델의 것인지 확인하는 이름표.
    std::string fingerprint() const { return source_sha256_ + ":" + weight_type_; }

private:
    EncoderModel() = default;

    NetworkConfig config_;
    SpeakerCacheConfig cache_rules_;
    Weights weights_;
    std::shared_ptr<const MelTables> mel_tables_;
    std::string revision_, source_sha256_, weight_type_;
    ggml_context* context_ = nullptr;
    ggml_backend_buffer_t buffer_ = nullptr;
};

struct EncoderOutput {
    std::vector<float> embeddings;  // 새 인코더 프레임(right context 포함) x d_model
    std::vector<float> probs;       // (context + chunk) * subsampling x n_speakers, 10 ms
};

class EncoderRunner {
public:
    EncoderRunner(std::shared_ptr<const EncoderModel> model, int n_threads,
                  const std::atomic<bool>* cancel);

    // context: 캐시와 FIFO 를 이은 context_frames x d_model.
    // mel: mel_frames x n_mels. 8 의 배수가 아니면 공식 FeatureStacking 처럼 0 으로 채운다.
    // 취소되면 false 이고 out 은 쓰지 않는다. 메모리가 모자라 예외가 나도 다시 부를 수 있다.
    bool run(const std::vector<float>& context, const float* mel, int mel_frames,
             EncoderOutput& out);

private:
    std::shared_ptr<const EncoderModel> model_;
    int n_threads_;
    const std::atomic<bool>* cancel_;
    std::unique_ptr<ggml_gallocr, decltype(&ggml_gallocr_free)> allocator_{nullptr, ggml_gallocr_free};
    std::vector<uint8_t> graph_memory_;
    std::vector<uint8_t> work_;
};

}  // namespace mg::diar
