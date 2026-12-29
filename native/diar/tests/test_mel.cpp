#include <algorithm>
#include <cmath>

#include "check.h"
#include "encoder.h"

using mg::diar::MelFrontend;

int main(int, char** argv) {
    skip_without(argv[1]);
    const auto tables = mg::diar::EncoderModel::load(argv[1])->mel_tables();
    Fixture f(argv[2]);
    const std::vector<int32_t> h = f.ints(3);
    const std::vector<float> pcm = f.floats(h[0]);
    const std::vector<float> official = f.floats(size_t(h[1]) * h[2]);

    std::vector<float> whole;
    MelFrontend one(tables);
    one.push(pcm.data(), pcm.size(), whole);
    one.finish(whole);
    CHECK(whole.size() == official.size());

    float worst = 0.0f;
    for (size_t i = 0; i < whole.size(); ++i) worst = std::max(worst, std::fabs(whole[i] - official[i]));
    std::printf("log-mel max diff vs NeMo: %.3g\n", worst);
    CHECK(worst < 2e-3f);

    // 조각 크기가 달라도 값이 바이트까지 같다.
    for (const size_t step : {size_t(1), size_t(159), size_t(160), size_t(401), size_t(5000)}) {
        std::vector<float> pieces;
        MelFrontend many(tables);
        for (size_t at = 0; at < pcm.size(); at += step) {
            many.push(pcm.data() + at, std::min(step, pcm.size() - at), pieces);
        }
        many.finish(pieces);
        CHECK(pieces == whole);
    }

    // hop 보다 짧은 소리는 프레임이 없다(공식 규칙: 표본 수 / hop).
    std::vector<float> none;
    MelFrontend shorter(tables);
    shorter.push(pcm.data(), 159, none);
    shorter.finish(none);
    CHECK(none.empty());
    return 0;
}
