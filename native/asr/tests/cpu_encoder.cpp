#include "cpu_encoder.h"

#include "check.h"
#include "cohere_v2.h"
#include "encoder.h"
#include "ggml-backend.h"
#include "ggml.h"
#include "transcribe.h"
#include "transcribe-batch-util.h"

#include <cstring>
#include <string>

using namespace transcribe::cohere_v2;

struct CpuEncoder::Model {
    transcribe_model *   model = nullptr;
    ggml_backend_sched_t sched = nullptr;

    const CohereV2Model & get() const { return *reinterpret_cast<const CohereV2Model *>(model); }
};

CpuEncoder::CpuEncoder(const char * model_path, int threads) : model_(std::make_unique<Model>()) {
    transcribe_model_load_params load;
    transcribe_model_load_params_init(&load);
    load.backend = TRANSCRIBE_BACKEND_CPU;
    CHECK(transcribe_model_load_file(model_path, &load, &model_->model) == TRANSCRIBE_OK);
    std::vector<ggml_backend_t> backends = model_->get().plan.scheduler_list;
    model_->sched = ggml_backend_sched_new(backends.data(), nullptr, static_cast<int>(backends.size()), 32768, false, true);
    CHECK(model_->sched != nullptr);
    transcribe::configure_sched_n_threads(model_->sched, threads);
}

CpuEncoder::~CpuEncoder() {
    ggml_backend_sched_free(model_->sched);
    transcribe_model_free(model_->model);
}

const CpuEncoder::Outputs & CpuEncoder::run(const mg_asr_encoder_piece & piece) {
    std::vector<float> mel(piece.mel, piece.mel + static_cast<size_t>(piece.n_mels) * static_cast<size_t>(piece.n_frames));
    const auto         found = done_.find(mel);
    if (found != done_.end()) {
        return found->second;
    }
    const CohereV2Model & m = model_->get();
    const std::unique_ptr<ggml_context, decltype(&ggml_free)> ctx(
        ggml_init({ 65536 * ggml_tensor_overhead() + ggml_graph_overhead_custom(32768, false), nullptr, true }), ggml_free);
    EncoderConfig cfg;
    cfg.n_mel_frames = piece.n_frames;
    cfg.n_mel_valid  = piece.n_valid;
    cfg.dump_level   = DumpLevel::Light;  // 블록의 출력을 그래프에 남긴다
    cfg.dw_direct    = m.quantized_weights;
    const EncoderGraph graph = build_encoder_graph(ctx.get(), m.weights, m.hparams, cfg);
    CHECK(graph.T_full == piece.n_rows && m.hparams.enc_d_model == piece.d_model);

    const auto tensor = [&](const std::string & name) {
        for (const auto & [key, value] : graph.dumps) {
            if (key == name) {
                return value;
            }
        }
        CHECK(false);
        return static_cast<ggml_tensor *>(nullptr);
    };
    const std::array<ggml_tensor *, 3> wanted = {
        tensor("enc.final"),
        tensor("enc.block." + std::to_string(m.hparams.ctc_layer) + ".out"),
        tensor("enc.block." + std::to_string(m.hparams.wbh_layer) + ".out"),
    };
    CHECK(m.hparams.ctc_layer == 8 && m.hparams.wbh_layer == 24);
    for (ggml_tensor * t : wanted) {
        ggml_set_output(t);
    }
    ggml_backend_sched_reset(model_->sched);
    CHECK(ggml_backend_sched_alloc_graph(model_->sched, graph.graph));
    ggml_backend_tensor_set(graph.mel_in, mel.data(), 0, mel.size() * sizeof(float));
    fill_encoder_inputs(graph, m.hparams);
    CHECK(ggml_backend_sched_graph_compute(model_->sched, graph.graph) == GGML_STATUS_SUCCESS);

    Outputs out;
    for (size_t i = 0; i < wanted.size(); ++i) {
        out[i].resize(static_cast<size_t>(piece.n_rows) * static_cast<size_t>(piece.d_model));
        ggml_backend_tensor_get(wanted[i], out[i].data(), 0, out[i].size() * sizeof(float));
    }
    return done_.emplace(std::move(mel), std::move(out)).first->second;
}

void CpuEncoder::fill(const mg_asr_encoder_piece & piece, bool half) {
    const Outputs &             values = run(piece);
    const std::array<void *, 3> into   = { piece.encoded, piece.block8, piece.block24 };
    for (size_t i = 0; i < into.size(); ++i) {
        if (half) {
            ggml_fp32_to_fp16_row(values[i].data(), static_cast<ggml_fp16_t *>(into[i]), static_cast<int64_t>(values[i].size()));
        } else {
            std::memcpy(into[i], values[i].data(), values[i].size() * sizeof(float));
        }
    }
}
