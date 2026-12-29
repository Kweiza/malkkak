#include "malgyeol_npu_encoder.h"

#include <sys/stat.h>

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <stdexcept>
#include <string>

#include "guard.hpp"
#include "relay.hpp"

namespace {

using mg::Buffer;
using Half = __fp16;  // 텐서는 모두 FP16 이다

// burst 는 18% 빠르지만 80초 만에 Thermal Status 3 에 닿는다(docs/HARDWARE_ACCELERATION.md 「열」).
constexpr const char *kProviderOptions = "htp_performance_mode=balanced";
// 조각 8개를 갈아 끼우는 데 7초 남짓이 들어 모을수록 빠르지만 첫 글이 늦어진다.
constexpr int32_t kBatch = 8;

// 그래프가 받는 이름과 내는 이름. reference/npu/export_encoder.py 가 정한다.
constexpr const char *kMel = "mel";
// 걸음을 반으로 줄이는 층을 몇 번 지났는지에 따라 가림막이 셋이다.
constexpr struct {
    const char *name;
    int halvings;
} kMasks[] = {{"mask2", 1}, {"mask4", 2}, {"mask", 3}};

Buffer make_mel(const mg_asr_encoder_piece &piece, const mg_npu_tensor &want) {
    // [1, 1, 프레임, mel]. 엔진은 [mel, 프레임] 으로 준다.
    if (want.rank != 4 || want.shape[3] != piece.n_mels) throw std::runtime_error("mel 의 shape 이 그래프와 다르다");
    if (piece.n_valid > want.shape[2]) throw std::runtime_error("음성 조각이 그래프의 고정 길이보다 길다");
    Buffer data(want.bytes);  // 남는 자리는 0
    auto *out = reinterpret_cast<Half *>(data.data());
    for (int32_t bin = 0; bin < piece.n_mels; ++bin) {
        const float *row = piece.mel + static_cast<size_t>(bin) * static_cast<size_t>(piece.n_frames);
        for (int32_t t = 0; t < piece.n_valid; ++t) out[static_cast<size_t>(t) * static_cast<size_t>(piece.n_mels) + static_cast<size_t>(bin)] = static_cast<Half>(row[t]);
    }
    return data;
}

Buffer make_mask(int32_t valid, int halvings, const mg_npu_tensor &want) {
    for (int i = 0; i < halvings; ++i) valid = (valid + 1) / 2;
    Buffer data(want.bytes);
    auto *out = reinterpret_cast<Half *>(data.data());
    std::fill_n(out, std::min(static_cast<size_t>(valid), want.bytes / sizeof(Half)), static_cast<Half>(1));
    return data;
}

Buffer make_input(const mg_asr_encoder_piece &piece, const mg_npu_tensor &want) {
    if (std::strcmp(want.name, kMel) == 0) return make_mel(piece, want);
    for (const auto &mask : kMasks) {
        if (std::strcmp(want.name, mask.name) == 0) return make_mask(piece.n_valid, mask.halvings, want);
    }
    throw std::runtime_error(std::string("모르는 입력: ") + want.name);
}

// 엔진이 달라는 출력이면 앞에서부터 쓰는 행만 옮기고 true.
bool take_output(const mg_asr_encoder_piece &piece, const mg_npu_tensor &made, const Buffer &data) {
    void *into = std::strcmp(made.name, "encoded") == 0   ? piece.encoded
                 : std::strcmp(made.name, "block8") == 0  ? piece.block8
                 : std::strcmp(made.name, "block24") == 0 ? piece.block24
                                                          : nullptr;
    if (into == nullptr) return false;
    const size_t bytes = static_cast<size_t>(piece.n_rows) * static_cast<size_t>(piece.d_model) * sizeof(Half);
    if (made.shape[made.rank - 1] != piece.d_model || bytes > data.size()) throw std::runtime_error(std::string(made.name) + " 의 shape 이 엔진과 다르다");
    std::memcpy(into, data.data(), bytes);
    return true;
}

bool exists(const std::string &path) {
    struct stat info {};
    return stat(path.c_str(), &info) == 0;
}

std::vector<std::string> find_parts(const std::string &folder) {
    std::vector<std::string> parts;
    for (;; ) {
        const std::string stem = folder + "/part" + std::to_string(parts.size()) + "_ctx";
        if (!exists(stem + ".onnx")) break;
        if (!exists(stem + "_qnn.bin")) throw std::runtime_error(stem + "_qnn.bin 이 없다");
        parts.push_back(stem + ".onnx");
    }
    if (parts.empty()) throw std::runtime_error(folder + " 에 part0_ctx.onnx 가 없다");
    return parts;
}

}  // namespace

struct mg_npu_encoder {
    mg::Npu npu;
    std::vector<std::string> parts;
    std::string provider_options;
    int32_t batch;
};

namespace {

bool encode(const mg_asr_encoder_piece *pieces, int32_t n_pieces, bool (*should_stop)(void *), void *stop_data, mg_asr_encoder_call *call, void *user_data) {
    const auto &encoder = *static_cast<const mg_npu_encoder *>(user_data);
    try {
        int32_t taken = 0;
        mg::RelayCalls calls;
        calls.input = [&](size_t item, const mg_npu_tensor &want) { return make_input(pieces[item], want); };
        calls.output = [&](size_t item, size_t, const mg_npu_tensor &made, const Buffer &data) { taken += take_output(pieces[item], made, data); };
        calls.should_stop = [&] { return should_stop(stop_data); };
        mg::Relay relay(encoder.npu.get(), encoder.parts, encoder.provider_options, false, calls);
        const bool finished = relay.run(0, static_cast<size_t>(n_pieces));
        call->nodes_accelerator = relay.placement().nodes_npu;
        call->nodes_cpu = relay.placement().nodes_cpu;
        // 끝 조각 파일이 빠져도 앞의 것들은 잘 돈다. 받지 못한 출력을 답으로 넘기지 않는다.
        if (finished && taken != 3 * n_pieces) throw std::runtime_error("encoder 의 출력이 모자란다. 조각 파일이 빠졌는지 본다");
        return finished;
    } catch (const std::exception &error) {
        std::snprintf(call->error, sizeof call->error, "%s", error.what());
        return false;
    }
}

}  // namespace

mg_npu_encoder *mg_npu_encoder_open(const mg_npu_encoder_options *options) {
    return mg::guarded(
        [&] {
            if (options == nullptr || options->library_dir == nullptr || options->model_dir == nullptr || options->batch < 0) {
                throw std::runtime_error("잘못된 인자");
            }
            auto encoder = std::make_unique<mg_npu_encoder>();
            encoder->parts = find_parts(options->model_dir);
            encoder->provider_options = options->provider_options != nullptr ? options->provider_options : kProviderOptions;
            encoder->batch = options->batch > 0 ? options->batch : kBatch;
            encoder->npu.reset(mg_npu_open(options->library_dir));
            if (!encoder->npu) throw std::runtime_error(mg_npu_last_error());
            return encoder.release();
        },
        nullptr);
}

void mg_npu_encoder_close(mg_npu_encoder *encoder) { delete encoder; }

mg_asr_encoder mg_npu_encoder_for_asr(mg_npu_encoder *encoder) { return {"npu", encoder->batch, true, encode, encoder}; }
