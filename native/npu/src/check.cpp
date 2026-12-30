#include "malgyeol_npu_check.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <stdexcept>
#include <string>
#include <vector>

namespace {

using Half = __fp16;

constexpr char kMagic[8] = {'M', 'G', 'N', 'P', 'U', 'C', 'K', '1'};
constexpr struct {
    const char *name;
    void *mg_asr_encoder_piece::*into;
} kOutputs[] = {{"encoded", &mg_asr_encoder_piece::encoded}, {"block8", &mg_asr_encoder_piece::block8}, {"block24", &mg_asr_encoder_piece::block24}};
constexpr size_t kOutputCount = sizeof kOutputs / sizeof kOutputs[0];

// 걸음마다 구한 상대 오차를 간추린 것. 출력 전체를 한 번에 견주면 값이 유난히 큰 걸음 몇 개가 좌우해 맞는 답도 크게 틀려 보인다.
struct Spread {
    float middle, high;  // 중앙값, 90% 자리
};

// make_check.py 의 <8s5i6f. 이어서 mel [mel, 프레임], 출력 셋 [걸음, 폭] 이 모두 FP16 으로 온다.
struct Header {
    char magic[8];
    int32_t n_mels, n_frames, n_valid, n_rows, d_model;
    Spread limits[kOutputCount];
};
static_assert(sizeof(Header) == 52, "파일의 머리와 크기가 다르다");

struct Reference {
    Header head{};
    std::vector<Half> mel, answers[kOutputCount];
};

Reference read_reference(const void *data, size_t bytes) {
    Reference made;
    if (data == nullptr || bytes < sizeof made.head) throw std::runtime_error("시험 입력이 너무 짧다");
    std::memcpy(&made.head, data, sizeof made.head);
    const Header &head = made.head;
    if (std::memcmp(head.magic, kMagic, sizeof kMagic) != 0) throw std::runtime_error("시험 입력의 꼴이 다르다");
    constexpr int32_t kMost = 1 << 16;
    for (const int32_t size : {head.n_mels, head.n_frames, head.n_valid, head.n_rows, head.d_model}) {
        if (size <= 0 || size > kMost) throw std::runtime_error("시험 입력의 크기가 이상하다");
    }
    const size_t mel = static_cast<size_t>(head.n_mels) * static_cast<size_t>(head.n_frames);
    const size_t answer = static_cast<size_t>(head.n_rows) * static_cast<size_t>(head.d_model);
    if (head.n_valid > head.n_frames || bytes != sizeof head + (mel + kOutputCount * answer) * sizeof(Half)) throw std::runtime_error("시험 입력의 길이가 머리와 다르다");
    const char *at = static_cast<const char *>(data) + sizeof head;
    const auto take = [&at](std::vector<Half> &into, size_t count) {
        into.resize(count);
        std::memcpy(into.data(), at, count * sizeof(Half));
        at += count * sizeof(Half);
    };
    take(made.mel, mel);
    for (auto &values : made.answers) take(values, answer);
    return made;
}

float at_share(std::vector<float> values, float share) {
    const auto spot = values.begin() + static_cast<std::ptrdiff_t>(share * static_cast<float>(values.size() - 1) + 0.5f);
    std::nth_element(values.begin(), spot, values.end());
    return *spot;
}

Spread compare(const std::vector<float> &made, const std::vector<Half> &answer, size_t width) {
    std::vector<float> errors(answer.size() / width);
    for (size_t row = 0; row < errors.size(); ++row) {
        double off = 0, size = 0;
        for (size_t i = row * width; i < (row + 1) * width; ++i) {
            const double want = answer[i], gap = made[i] - want;
            off += gap * gap;
            size += want * want;
        }
        errors[row] = size > 0 ? static_cast<float>(std::sqrt(off / size)) : INFINITY;
    }
    return {at_share(errors, 0.5f), at_share(errors, 0.9f)};
}

bool never(void *) { return false; }

// 돌린 출력을 float 로 편다. 채우지 않은 자리가 답으로 보이지 않게 NaN 으로 시작한다.
template <typename Value>
void run(const mg_asr_encoder &encoder, mg_asr_encoder_piece piece, std::vector<float> (&made)[kOutputCount]) {
    const size_t count = static_cast<size_t>(piece.n_rows) * static_cast<size_t>(piece.d_model);
    std::vector<Value> raw[kOutputCount];
    for (size_t i = 0; i < kOutputCount; ++i) {
        raw[i].assign(count, static_cast<Value>(NAN));
        piece.*kOutputs[i].into = raw[i].data();
    }
    mg_asr_encoder_call call{};
    if (!encoder.encode(&piece, 1, never, nullptr, &call, encoder.user_data)) throw std::runtime_error(call.error[0] != '\0' ? call.error : "까닭을 알 수 없다");
    for (size_t i = 0; i < kOutputCount; ++i) made[i].assign(raw[i].begin(), raw[i].end());
}

mg_npu_check_result check(const mg_asr_encoder &encoder, const Reference &reference, std::string &detail) {
    const Header &head = reference.head;
    const std::vector<float> mel(reference.mel.begin(), reference.mel.end());
    const mg_asr_encoder_piece piece{mel.data(), head.n_mels, head.n_frames, head.n_valid, head.n_rows, head.d_model, nullptr, nullptr, nullptr};
    std::vector<float> made[kOutputCount];
    encoder.half ? run<Half>(encoder, piece, made) : run<float>(encoder, piece, made);

    bool is_right = true;
    for (size_t i = 0; i < kOutputCount; ++i) {
        char line[160];
        const auto broken = std::count_if(made[i].begin(), made[i].end(), [](float value) { return !std::isfinite(value); });
        if (broken > 0) {
            std::snprintf(line, sizeof line, "%s 수가 아닌 값 %zu개", kOutputs[i].name, static_cast<size_t>(broken));
            is_right = false;
        } else {
            const Spread error = compare(made[i], reference.answers[i], static_cast<size_t>(head.d_model)), limit = head.limits[i];
            std::snprintf(line, sizeof line, "%s %.4f/%.4f(한도 %.2f/%.2f)", kOutputs[i].name, error.middle, error.high, limit.middle, limit.high);
            // 견줄 수 없는 값이면 아래가 거짓이 되어 틀린 것으로 본다
            is_right = is_right && error.middle <= limit.middle && error.high <= limit.high;
        }
        detail += (i > 0 ? ", " : "") + std::string(line);
    }
    return is_right ? MG_NPU_CHECK_RIGHT : MG_NPU_CHECK_WRONG;
}

}  // namespace

mg_npu_check_result mg_npu_check(const mg_asr_encoder *encoder, const void *reference, size_t reference_bytes, char *detail, size_t detail_bytes) {
    std::string text;
    mg_npu_check_result result = MG_NPU_CHECK_FAILED;
    try {
        result = check(*encoder, read_reference(reference, reference_bytes), text);
    } catch (const std::exception &error) {
        text = error.what();
    }
    std::snprintf(detail, detail_bytes, "%s", text.c_str());
    return result;
}
