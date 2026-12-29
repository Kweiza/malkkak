// C ABI 로만 부르는 시험. 실제 모델과 실제 회의 음성을 쓴다.
// 조각이 여러 번 돌고 캐시 압축도 일어나게 작은 설정으로 짧은 음성을 넣는다. 공식 설정에서의
// 정확도는 bench/diar/evaluate.py 가 잰다.
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <limits>
#include <thread>

#include "check.h"
#include "malgyeol_diar.h"

namespace {

constexpr mg_diar_config kSmall = {32, 8, 16, 4, 16, 1};
constexpr size_t kRate = 16000;

struct Engine {
    mg_diar_model* model = nullptr;
    explicit Engine(const char* path) { CHECK(mg_diar_model_open(path, &model) == MG_DIAR_OK); }
    ~Engine() { mg_diar_model_close(model); }
    mg_diar_session* open(const mg_diar_config& config = kSmall) const {
        mg_diar_session* s = nullptr;
        CHECK(mg_diar_session_open(model, &config, &s) == MG_DIAR_OK);
        return s;
    }
};

// 44 바이트 머리 뒤의 16 비트 PCM 에서 80 초 지점부터 읽는다(두 사람이 주고받는 자리).
std::vector<int16_t> speech(const char* path, double seconds) {
    std::ifstream f(path, std::ios::binary);
    f.seekg(44 + 80 * kRate * 2);
    std::vector<int16_t> pcm(static_cast<size_t>(seconds * kRate));
    f.read(reinterpret_cast<char*>(pcm.data()), static_cast<std::streamsize>(pcm.size() * 2));
    CHECK(f.good());
    return pcm;
}

void drain(mg_diar_session* s, std::vector<float>& out) {
    float block[8 * 100];
    size_t n = 0;
    int64_t first = 0;
    do {
        CHECK(mg_diar_read_frames(s, block, 100, &first, &n) == MG_DIAR_OK);
        CHECK(n == 0 || first == static_cast<int64_t>(out.size() / 8));
        out.insert(out.end(), block, block + n * 8);
    } while (n);
}

std::vector<float> run(const Engine& e, const std::vector<int16_t>& pcm, size_t step,
                       const mg_diar_config& config = kSmall) {
    mg_diar_session* s = e.open(config);
    std::vector<float> out;
    for (size_t at = 0; at < pcm.size(); at += step) {
        size_t consumed = 0;
        const size_t n = std::min(step, pcm.size() - at);
        CHECK(mg_diar_push_i16(s, pcm.data() + at, n, &consumed) == MG_DIAR_OK);
        CHECK(consumed == n);
        drain(s, out);
    }
    CHECK(mg_diar_flush(s) == MG_DIAR_OK);
    drain(s, out);
    mg_diar_session_close(s);
    return out;
}

// 공식 NeMo 로 같은 음성, 같은 설정을 돌린 확률과 견준다. 다른 시험은 엔진끼리만 견주므로
// 신경망 계산이 틀리면 여기서 걸린다.
void reference(const Engine& e, const char* wav, const char* expected_path) {
    Fixture f(expected_path);
    const std::vector<int32_t> head = f.ints(6);  // 초, 설정 다섯 값
    const mg_diar_config config = {head[1], head[2], head[3], head[4], head[5], 2};
    const std::vector<float> got = run(e, speech(wav, head[0]), 1600, config);
    const std::vector<float> expected = f.floats(got.size());
    CHECK(f.at_end());
    CHECK(std::count_if(expected.begin(), expected.end(), [](float p) { return p > 0.5f; }) > 100);
    float worst = 0.0f;
    for (size_t i = 0; i < got.size(); ++i) worst = std::max(worst, std::fabs(got[i] - expected[i]));
    std::printf("공식과 최대 차이 %.2e\n", worst);
    CHECK(worst < 1e-4f);
}

void chunk_sizes(const Engine& e, const char* wav) {
    const std::vector<int16_t> pcm = speech(wav, 8.0);
    const std::vector<float> whole = run(e, pcm, pcm.size());
    CHECK(whole.size() == pcm.size() / 160 * 8);
    for (const size_t step : {size_t(137), size_t(1600), size_t(20480), size_t(48000)}) {
        CHECK(run(e, pcm, step) == whole);
    }
    // 스레드 수도 결과를 바꾸지 않는다.
    mg_diar_config three = kSmall;
    three.n_threads = 3;
    CHECK(run(e, pcm, 1600, three) == whole);

    // f32 입력도 같은 값이면 같은 결과다.
    std::vector<float> f32(pcm.size());
    std::transform(pcm.begin(), pcm.end(), f32.begin(), [](int16_t v) { return float(v) / 32768.0f; });
    mg_diar_session* s = e.open();
    std::vector<float> out;
    CHECK(mg_diar_push_f32(s, f32.data(), f32.size(), nullptr) == MG_DIAR_OK);
    CHECK(mg_diar_flush(s) == MG_DIAR_OK);
    drain(s, out);
    CHECK(out == whole);
    mg_diar_session_close(s);
}

// 마지막 불완전 조각: 어떤 길이에서 끊겨도 프레임이 빠지거나 남지 않는다.
void flush(const Engine& e, const char* wav) {
    const std::vector<int16_t> pcm = speech(wav, 4.0);
    // 조각 1.28 초, right context 0.32 초. 경계 바로 앞뒤와 hop 으로 안 나눠지는 길이.
    for (const size_t n : {size_t(0), size_t(159), size_t(160), size_t(1000), size_t(20480),
                           size_t(20480 + 160), size_t(25600), size_t(25600 + 199), size_t(41007)}) {
        const std::vector<int16_t> cut(pcm.begin(), pcm.begin() + static_cast<std::ptrdiff_t>(n));
        CHECK(run(e, cut, 1600).size() == n / 160 * 8);
    }
    mg_diar_session* s = e.open();
    CHECK(mg_diar_push_i16(s, pcm.data(), 8000, nullptr) == MG_DIAR_OK);
    CHECK(mg_diar_frames_available(s) == 0);  // 아직 조각이 안 찼다
    CHECK(mg_diar_flush(s) == MG_DIAR_OK);
    CHECK(mg_diar_frames_available(s) == 50);
    CHECK(mg_diar_flush(s) == MG_DIAR_OK);  // 두 번 불러도 더 나오지 않는다
    CHECK(mg_diar_frames_available(s) == 50);
    CHECK(mg_diar_push_i16(s, pcm.data(), 1, nullptr) == MG_DIAR_FINISHED);
    mg_diar_session_close(s);
}

std::vector<uint8_t> save(const mg_diar_session* s) {
    size_t size = 0;
    CHECK(mg_diar_state_size(s, &size) == MG_DIAR_OK);
    std::vector<uint8_t> state(size);
    CHECK(mg_diar_state_save(s, state.data(), size - 1, &size) == MG_DIAR_BUFFER_TOO_SMALL);
    CHECK(mg_diar_state_save(s, state.data(), state.size(), &size) == MG_DIAR_OK);
    CHECK(size == state.size());
    return state;
}

void save_restore(const Engine& e, const char* wav) {
    const std::vector<int16_t> pcm = speech(wav, 8.0);
    const std::vector<float> whole = run(e, pcm, 1600);

    // 0.7 초마다 저장하고 새 세션에서 되살린다. 확률은 일부러 늦게 꺼내 상태에 실리게 한다.
    mg_diar_session* s = e.open();
    std::vector<float> out;
    const size_t step = 11200;
    int round = 0;
    for (size_t at = 0; at < pcm.size(); at += step, ++round) {
        CHECK(mg_diar_push_i16(s, pcm.data() + at, std::min(step, pcm.size() - at), nullptr) == MG_DIAR_OK);
        const std::vector<uint8_t> state = save(s);
        mg_diar_session_close(s);
        s = e.open();
        CHECK(mg_diar_state_load(s, state.data(), state.size()) == MG_DIAR_OK);
        CHECK(save(s) == state);
        CHECK(mg_diar_samples_accepted(s) == static_cast<int64_t>(std::min(at + step, pcm.size())));
        if (round % 3 == 2) drain(s, out);
    }
    CHECK(mg_diar_flush(s) == MG_DIAR_OK);
    const std::vector<uint8_t> finished = save(s);
    drain(s, out);
    CHECK(out == whole);

    // flush 뒤에 저장한 상태는 되살려도 끝난 녹음이다.
    CHECK(mg_diar_state_load(s, finished.data(), finished.size()) == MG_DIAR_OK);
    CHECK(mg_diar_push_i16(s, pcm.data(), 1, nullptr) == MG_DIAR_FINISHED);
    mg_diar_session_close(s);

    // 깨진 상태, 잘린 상태, 설정이 다른 상태는 받지 않고 세션도 바꾸지 않는다.
    s = e.open();
    CHECK(mg_diar_push_i16(s, pcm.data(), 40000, nullptr) == MG_DIAR_OK);
    const std::vector<uint8_t> good = save(s);
    std::vector<uint8_t> bad = good;
    bad[bad.size() / 2] ^= 1;
    CHECK(mg_diar_state_load(s, bad.data(), bad.size()) == MG_DIAR_BAD_STATE);
    CHECK(mg_diar_state_load(s, good.data(), good.size() - 5) == MG_DIAR_BAD_STATE);
    CHECK(mg_diar_state_load(s, good.data(), 3) == MG_DIAR_BAD_STATE);
    CHECK(save(s) == good);
    mg_diar_config other = kSmall;
    other.fifo_frames = 16;
    mg_diar_session* t = e.open(other);
    CHECK(mg_diar_state_load(t, good.data(), good.size()) == MG_DIAR_BAD_STATE);
    mg_diar_session_close(t);
    mg_diar_session_close(s);
}

void cancel(const Engine& e, const char* wav) {
    const std::vector<int16_t> pcm = speech(wav, 8.0);
    const std::vector<float> whole = run(e, pcm, 1600);

    mg_diar_session* s = e.open();
    size_t consumed = 1;
    mg_diar_cancel(s);
    CHECK(mg_diar_push_i16(s, pcm.data(), pcm.size(), &consumed) == MG_DIAR_CANCELLED);
    mg_diar_cancel_clear(s);

    // 추론 한가운데서 여러 번 끊고, 받아들인 다음 표본부터 이어도 결과가 같다.
    size_t at = consumed;
    int cancelled = 0;
    std::vector<float> out;
    mg_diar_status status = MG_DIAR_OK;
    do {
        std::thread stopper([&] {
            std::this_thread::sleep_for(std::chrono::milliseconds(40 + 30 * cancelled));
            mg_diar_cancel(s);
        });
        status = mg_diar_push_i16(s, pcm.data() + at, pcm.size() - at, &consumed);
        stopper.join();
        mg_diar_cancel_clear(s);
        CHECK(status == MG_DIAR_OK || status == MG_DIAR_CANCELLED);
        at += consumed;
        cancelled += status == MG_DIAR_CANCELLED;
    } while (status == MG_DIAR_CANCELLED);
    CHECK(at == pcm.size());
    CHECK(cancelled > 0);

    mg_diar_cancel(s);
    CHECK(mg_diar_flush(s) == MG_DIAR_CANCELLED);
    mg_diar_cancel_clear(s);
    CHECK(mg_diar_flush(s) == MG_DIAR_OK);
    drain(s, out);
    CHECK(out == whole);
    mg_diar_session_close(s);
}

void errors(const Engine& e, const char* wav) {
    mg_diar_model* none = nullptr;
    CHECK(mg_diar_model_open("/nonexistent.gguf", &none) == MG_DIAR_IO_ERROR && !none);
    CHECK(std::strlen(mg_diar_last_error()) > 0);
    CHECK(mg_diar_model_open(wav, &none) == MG_DIAR_IO_ERROR && !none);
    CHECK(mg_diar_model_open(nullptr, &none) == MG_DIAR_INVALID_ARGUMENT);

    mg_diar_model_info info;
    CHECK(mg_diar_model_get_info(e.model, &info) == MG_DIAR_OK);
    CHECK(info.sample_rate == 16000 && info.n_speakers == 8 && info.samples_per_frame == 160);
    CHECK(std::strcmp(info.source_revision, "52a432672732425e4c19765b9fec9b5810e6f4ba") == 0);

    mg_diar_session* s = nullptr;
    for (const mg_diar_config bad : {mg_diar_config{8, 8, 16, 4, 16, 1}, mg_diar_config{32, -1, 16, 4, 16, 1},
                                     mg_diar_config{32, 8, 0, 4, 16, 1}, mg_diar_config{32, 8, 16, 4, 0, 1},
                                     mg_diar_config{264, 40, 4900, 40, 300, 1},
                                     mg_diar_config{32, 8, 16, 4, 16, 1000}}) {
        CHECK(mg_diar_session_open(e.model, &bad, &s) == MG_DIAR_INVALID_ARGUMENT && !s);
    }

    // NaN 은 받지 않고, 그 뒤에도 세션은 쓸 수 있다.
    s = e.open();
    std::vector<float> pcm(32000, 0.01f);
    pcm[100] = std::numeric_limits<float>::quiet_NaN();
    size_t consumed = 9;
    CHECK(mg_diar_push_f32(s, pcm.data(), pcm.size(), &consumed) == MG_DIAR_INVALID_ARGUMENT);
    CHECK(consumed == 0);
    pcm[100] = 0.0f;
    CHECK(mg_diar_push_f32(s, pcm.data(), pcm.size(), nullptr) == MG_DIAR_OK);
    CHECK(mg_diar_frames_available(s) == 128);
    mg_diar_session_close(s);
}

}  // namespace

int main(int, char** argv) {
    const std::string name = argv[1];
    skip_without(argv[2]);
    skip_without(argv[3]);
    const Engine engine(argv[2]);
    if (name == "reference") reference(engine, argv[3], argv[4]);
    else if (name == "chunk_sizes") chunk_sizes(engine, argv[3]);
    else if (name == "flush") flush(engine, argv[3]);
    else if (name == "save_restore") save_restore(engine, argv[3]);
    else if (name == "cancel") cancel(engine, argv[3]);
    else if (name == "errors") errors(engine, argv[3]);
    else return 1;
    return 0;
}
