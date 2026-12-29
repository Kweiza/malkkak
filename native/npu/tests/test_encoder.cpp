// 엔진에 넘기는 encoder(src/encoder.cpp, src/relay.cpp): 입력 채우기, 그래프를 하나씩 갈아 끼우는 차례, 출력, 멈춤, 실패.
#include <sys/stat.h>
#include <unistd.h>

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <vector>

#include "../../asr/tests/check.h"
#include "fake_npu.hpp"
#include "malgyeol_npu_encoder.h"

namespace {

struct Piece {
    std::vector<float> mel;
    std::vector<__fp16> encoded, block8, block24;
    mg_asr_encoder_piece view{};

    Piece(int valid, float first) {
        const int frames = valid + 1, rows = (frames + 7) / 8;
        mel.assign(static_cast<size_t>(kFakeBins * frames), 0.0f);
        for (int bin = 0; bin < kFakeBins; ++bin) {
            for (int t = 0; t < valid; ++t) mel[static_cast<size_t>(bin * frames + t)] = first + static_cast<float>(bin * 100 + t);
        }
        for (auto *out : {&encoded, &block8, &block24}) out->assign(static_cast<size_t>(rows * kFakeWidth), -1);
        view = {mel.data(), kFakeBins, frames, valid, rows, kFakeWidth, encoded.data(), block8.data(), block24.data()};
    }
};

std::vector<float> floats(const std::vector<char> &bytes) {
    const auto *values = reinterpret_cast<const __fp16 *>(bytes.data());
    return {values, values + bytes.size() / sizeof(__fp16)};
}

int ones(const std::vector<char> &bytes) {
    int count = 0;
    bool ended = false;
    for (const float value : floats(bytes)) {
        CHECK(value == 0.0f || (value == 1.0f && !ended));  // 앞에서부터 이어진다
        ended = value == 0.0f;
        count += value == 1.0f;
    }
    return count;
}

void write_empty(const std::string &path) { std::ofstream(path).put('x'); }

bool never(void *) { return false; }
// stop_data 가 가리키는 수만큼 물으면 멈추라고 한다.
bool after(void *left) { return --*static_cast<int *>(left) < 0; }

}  // namespace

int main() {
    char folder[] = "/tmp/mg-npu-test-XXXXXX";
    CHECK(mkdtemp(folder) != nullptr);
    const std::string at = folder;

    // 여는 단계의 실패는 까닭을 말한다.
    mg_npu_encoder_options options{"/lib", folder, nullptr, 0};
    CHECK(mg_npu_encoder_open(&options) == nullptr && std::strstr(mg_npu_last_error(), "part0_ctx.onnx") != nullptr);
    for (int part = 0; part < 4; ++part) write_empty(at + "/part" + std::to_string(part) + "_ctx.onnx");
    for (int part = 0; part < 3; ++part) write_empty(at + "/part" + std::to_string(part) + "_ctx_qnn.bin");
    CHECK(mg_npu_encoder_open(&options) == nullptr && std::strstr(mg_npu_last_error(), "part3_ctx_qnn.bin") != nullptr);
    write_empty(at + "/part3_ctx_qnn.bin");

    mg_npu_encoder *npu = mg_npu_encoder_open(&options);
    CHECK(npu != nullptr);
    const mg_asr_encoder encoder = mg_npu_encoder_for_asr(npu);
    CHECK(std::strcmp(encoder.device, "npu") == 0 && encoder.half && encoder.batch >= 1);

    // 길이가 다른 둘. 그래프마다 둘을 다 돌리고 갈아 끼우며, 올려 둔 것은 늘 하나다.
    Piece a(kFakeFrames, 0.5f), b(17, 2.0f);
    a.view.n_rows = kFakeSteps;  // 끝 프레임까지 찬 조각. 고정 길이를 넘는 행은 없다
    const mg_asr_encoder_piece pieces[] = {a.view, b.view};
    mg_asr_encoder_call call{};
    CHECK(encoder.encode(pieces, 2, never, nullptr, &call, encoder.user_data));
    FakeNpu &fake = fake_npu();
    std::vector<std::string> want;
    for (const char *part : {"0", "1", "2", "3"}) {
        for (const char *what : {"올림 ", "돌림 ", "돌림 ", "내림 "}) want.push_back(std::string(what) + part);
    }
    CHECK(fake.trail == want && fake.most_loaded == 1);
    CHECK(call.nodes_accelerator == 4 && call.nodes_cpu == 0 && call.error[0] == '\0');

    // mel 은 [프레임, mel] 로 돌리고 남는 자리는 0, 가림막은 반으로 줄 때마다 올림한다.
    const std::vector<float> mel = floats(fake.seen["mel"][1]);
    for (int t = 0; t < kFakeFrames; ++t) {
        for (int bin = 0; bin < kFakeBins; ++bin) {
            CHECK(mel[static_cast<size_t>(t * kFakeBins + bin)] == (t < 17 ? 2.0f + static_cast<float>(bin * 100 + t) : 0.0f));
        }
    }
    CHECK(ones(fake.seen["mask2"][0]) == 32 && ones(fake.seen["mask4"][0]) == 16 && ones(fake.seen["mask"][0]) == 8);
    CHECK(ones(fake.seen["mask2"][1]) == 9 && ones(fake.seen["mask4"][1]) == 5 && ones(fake.seen["mask"][1]) == 3);

    // 출력은 저마다 제 조각으로 간다. 값은 fake_npu.hpp 의 셈이다.
    const auto all = [](std::vector<__fp16> values, float value) {
        for (const __fp16 one : values) {
            if (static_cast<float>(one) != value) return false;
        }
        return true;
    };
    CHECK(a.encoded.back() == -1);  // 아홉째 행은 달라고 하지 않았다
    a.encoded.resize(static_cast<size_t>(kFakeSteps * kFakeWidth));
    CHECK(all(a.encoded, 0.5f + 8 + 3));
    CHECK(all(b.block8, 2 + 3 + 1 + 100) && all(b.block24, 2 + 3 + 2 + 100) && all(b.encoded, 2 + 3 + 3));

    // 멈추라면 도중에 돌아오고, 올려 둔 것을 남기지 않는다. 까닭은 비어 있다.
    fake.trail.clear();
    int left = 3;
    CHECK(!encoder.encode(pieces, 2, after, &left, &call, encoder.user_data));
    CHECK(fake.trail.size() == 3 + 1 && fake.loaded == 0 && call.error[0] == '\0');

    // 도중의 실패는 까닭을 옮긴다. 다음 부름은 다시 된다.
    fake.fail_load_at = 2;
    CHECK(!encoder.encode(pieces, 2, never, nullptr, &call, encoder.user_data));
    CHECK(std::strstr(call.error, "part2_ctx.onnx 을 올리지 못했다") != nullptr && fake.loaded == 0);
    fake.fail_load_at = -1;
    call = {};
    CHECK(encoder.encode(pieces, 1, never, nullptr, &call, encoder.user_data));

    // 고정 길이보다 긴 조각은 자르지 않고 실패한다.
    const Piece longer(kFakeFrames + 1, 0.0f);
    CHECK(!encoder.encode(&longer.view, 1, never, nullptr, &call, encoder.user_data));
    CHECK(std::strstr(call.error, "길다") != nullptr && fake.loaded == 0);

    mg_npu_encoder_close(npu);

    // 끝 조각이 통째로 빠진 폴더는 열리지만, 출력이 모자란 것을 알고 실패한다.
    unlink((at + "/part3_ctx.onnx").c_str());
    npu = mg_npu_encoder_open(&options);
    CHECK(npu != nullptr);
    call = {};
    const mg_asr_encoder shorter = mg_npu_encoder_for_asr(npu);
    CHECK(!shorter.encode(pieces, 2, never, nullptr, &call, shorter.user_data));
    CHECK(std::strstr(call.error, "모자란다") != nullptr);
    mg_npu_encoder_close(npu);

    for (int part = 0; part < 4; ++part) {
        unlink((at + "/part" + std::to_string(part) + "_ctx.onnx").c_str());
        unlink((at + "/part" + std::to_string(part) + "_ctx_qnn.bin").c_str());
    }
    rmdir(folder);
    std::puts("ok");
    return 0;
}
