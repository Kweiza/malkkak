// 앱에 담은 시험 입력으로 틀린 encoder 를 걸러 내는지(src/check.cpp). 앱의 파일(check.bin)을 그대로 읽는다.
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <functional>
#include <iterator>
#include <random>
#include <string>
#include <vector>

#include "../../asr/tests/check.h"
#include "malgyeol_npu_check.h"

namespace {

using Values = std::vector<float>;

struct Answers {
    Values encoded, block8, block24;
    size_t rows, width;
};

// 정한 답을 그대로 내는 encoder
struct Fake {
    Answers answers;
    std::string failure;
    size_t written = SIZE_MAX;  // 여기까지만 채운다
    bool half = true;
    mg_asr_encoder_piece seen{};
    Values mel;
};

template <typename Value>
void put(const Values &from, size_t count, void *into) {
    for (size_t i = 0; i < from.size() && i < count; ++i) static_cast<Value *>(into)[i] = static_cast<Value>(from[i]);
}

bool encode(const mg_asr_encoder_piece *pieces, int32_t n_pieces, bool (*should_stop)(void *), void *stop_data, mg_asr_encoder_call *call, void *user_data) {
    auto &fake = *static_cast<Fake *>(user_data);
    CHECK(n_pieces == 1 && !should_stop(stop_data));
    if (!fake.failure.empty()) {
        std::snprintf(call->error, sizeof call->error, "%s", fake.failure.c_str());
        return false;
    }
    fake.seen = pieces[0];
    fake.mel.assign(pieces[0].mel, pieces[0].mel + pieces[0].n_mels * pieces[0].n_frames);
    const auto fill = fake.half ? put<__fp16> : put<float>;
    fill(fake.answers.encoded, fake.written, pieces[0].encoded);
    fill(fake.answers.block8, fake.written, pieces[0].block8);
    fill(fake.answers.block24, fake.written, pieces[0].block24);
    return true;
}

std::vector<char> file;
Answers official;
std::string detail;

mg_npu_check_result check(Fake &fake, const std::vector<char> &reference = file) {
    const mg_asr_encoder encoder{"npu", 8, fake.half, encode, &fake};
    char text[512] = "";
    const mg_npu_check_result result = mg_npu_check(&encoder, reference.data(), reference.size(), text, sizeof text);
    detail = text;
    CHECK(!detail.empty());
    return result;
}

mg_npu_check_result check_with(const std::function<void(Answers &)> &spoil) {
    Fake fake{official, {}, SIZE_MAX, true, {}, {}};
    spoil(fake.answers);
    return check(fake);
}

// 걸음마다 상대 오차가 share 인 답
void blur(Values &values, size_t width, double share) {
    std::mt19937 random(7);
    std::normal_distribution<double> noise;
    for (size_t row = 0; row < values.size() / width; ++row) {
        double size = 0;
        for (size_t i = 0; i < width; ++i) size += static_cast<double>(values[row * width + i]) * values[row * width + i];
        const double step = share * std::sqrt(size / static_cast<double>(width));
        for (size_t i = 0; i < width; ++i) values[row * width + i] += static_cast<float>(step * noise(random));
    }
}

}  // namespace

int main() {
    std::ifstream in(MG_NPU_CHECK_FILE, std::ios::binary);
    file.assign(std::istreambuf_iterator<char>(in), {});
    int32_t sizes[5];
    CHECK(file.size() > 52);
    std::memcpy(sizes, file.data() + 8, sizeof sizes);
    const size_t mel = static_cast<size_t>(sizes[0] * sizes[1]), rows = static_cast<size_t>(sizes[3]), width = static_cast<size_t>(sizes[4]);
    const auto *halves = reinterpret_cast<const __fp16 *>(file.data() + 52);
    const auto part = [&](size_t index) { return Values(halves + mel + index * rows * width, halves + mel + (index + 1) * rows * width); };
    official = {part(0), part(1), part(2), rows, width};

    // 엔진이 주는 꼴 그대로 넣고, 맞는 답은 통과한다. FP16 이 아니어도 된다.
    for (const bool half : {true, false}) {
        Fake fake{official, {}, SIZE_MAX, half, {}, {}};
        CHECK(check(fake) == MG_NPU_CHECK_RIGHT);
        CHECK(fake.seen.n_mels == 128 && fake.seen.n_frames == sizes[1] && fake.seen.n_rows == (sizes[1] + 7) / 8 && fake.seen.d_model == 1280);
        CHECK(fake.mel == Values(halves, halves + mel));
        CHECK(detail.find("encoded 0.0000/0.0000") != std::string::npos);
    }

    // S24 Ultra 의 8비트 encoder 가 낸 오차(걸음의 중앙값 가운데 가장 큰 것)는 통과한다.
    CHECK(check_with([](Answers &made) {
              blur(made.encoded, made.width, 0.0228);
              blur(made.block8, made.width, 0.0025);
              blur(made.block24, made.width, 0.0044);
          }) == MG_NPU_CHECK_RIGHT);

    // 출력 하나만 틀려도 걸린다. 모두 끝까지 돌았고 값도 멀쩡해 보이는 것들이다.
    Values Answers::*const outputs[] = {&Answers::encoded, &Answers::block8, &Answers::block24};
    for (const auto output : outputs) {
        const std::vector<std::function<void(Values &)>> wrongs = {
            [](Values &values) { std::fill(values.begin(), values.end(), 0.0f); },
            [](Values &values) { for (float &value : values) value = -value; },
            [](Values &values) { for (float &value : values) value *= 1.2f; },
            [](Values &values) { std::rotate(values.begin(), values.begin() + static_cast<std::ptrdiff_t>(official.width), values.end()); },  // 한 걸음 밀림
            [](Values &values) { std::rotate(values.begin(), values.begin() + 1, values.end()); },                                            // 한 칸 밀림
            [](Values &values) { blur(values, official.width, 0.15); },
            [](Values &values) { std::fill(values.end() - static_cast<std::ptrdiff_t>(values.size() / 5), values.end(), 0.0f); },  // 끝 다섯에 하나가 빔
        };
        for (const auto &spoil : wrongs) CHECK(check_with([&](Answers &made) { spoil(made.*output); }) == MG_NPU_CHECK_WRONG);

        // 수가 아닌 값은 하나만 있어도 걸린다. 걸음 하나라 중앙값으로는 보이지 않는다.
        for (const float broken : {NAN, INFINITY, -INFINITY}) {
            CHECK(check_with([&](Answers &made) { (made.*output)[width + 3] = broken; }) == MG_NPU_CHECK_WRONG);
            CHECK(detail.find("수가 아닌 값 1개") != std::string::npos);
        }
    }
    CHECK(check_with([](Answers &made) { std::swap(made.block8, made.block24); }) == MG_NPU_CHECK_WRONG);

    // 채우지 않고 성공했다고 하면 걸린다.
    Fake lazy{official, {}, 10 * width, true, {}, {}};
    CHECK(check(lazy) == MG_NPU_CHECK_WRONG);

    // 돌리지 못한 것은 틀린 것과 가른다. 까닭을 옮긴다.
    Fake failing{official, "part2 를 올리지 못했다", SIZE_MAX, true, {}, {}};
    CHECK(check(failing) == MG_NPU_CHECK_FAILED && detail == "part2 를 올리지 못했다");

    // 시험 입력이 상했으면 encoder 를 부르지 않는다.
    Fake unused{official, {}, SIZE_MAX, true, {}, {}};
    std::vector<char> cut(file.begin(), file.end() - 2), renamed = file, huge = file;
    renamed[7] = '2';
    std::memset(huge.data() + 8, 0x7f, 4);
    for (const auto &bad : {std::vector<char>(), cut, renamed, huge}) CHECK(check(unused, bad) == MG_NPU_CHECK_FAILED);
    CHECK(unused.mel.empty());

    std::puts("ok");
    return 0;
}
