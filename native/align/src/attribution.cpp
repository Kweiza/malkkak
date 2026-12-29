// 화자를 숨은 상태로 둔 사슬(은닉 마르코프 모형)이다.
//   근거: 단어 동안의 화자별 평균 확률에 activity_floor 를 더해 합이 1 이 되게 나눈 값
//         짧은 응답은 앞뒤로도 이어 말하던 사람의 몫을 줄인다. 그 순간에만 말한 사람이 응답한 사람이다
//   전환: 문장 가운데서 화자가 바뀌면 exp(-switch_cost) 를 곱한다. 문장이 끝났거나 오래 쉬었으면 값을 치르지
//         않는다. 아무도 말하지 않는다고 본 단어에서는 바뀔 근거도 없으므로 거의 바뀌지 않는다
// 앞에서 뒤로, 뒤에서 앞으로 한 번씩 훑어 단어마다 화자의 사후 확률을 얻는다. 가장 큰 쪽이 화자이고 그
// 확률이 확신 정도다. 한 단어의 근거가 뚜렷하면 앞뒤가 모두 다른 사람이어도 그 단어만 갈라진다.
#include "attribution.h"

#include <algorithm>
#include <cmath>
#include <numeric>

namespace mg::align {
namespace {

// 짧은 응답은 남의 문장 사이에 끼는 말이므로 그 앞뒤에서는 화자가 바뀌는 값을 이만큼만 치른다.
constexpr double kReplySwitchShare = 0.5;
// 가장 큰 평균 확률이 이보다 작으면 단어 자체에는 근거가 없다.
constexpr float kFaintestActivity = 0.1f;

using Row = std::vector<double>;

void normalize(Row& row) {
    const double sum = std::accumulate(row.begin(), row.end(), 0.0);
    for (double& v : row) v /= sum;
}

float strongest_activity(const Evidence& evidence) {
    return *std::max_element(evidence.activity.begin(), evidence.activity.end());
}

Row likelihood(const Evidence& evidence, const mg_align_config& config) {
    Row row(evidence.activity.begin(), evidence.activity.end());
    if (!evidence.surrounding.empty()) {
        for (size_t k = 0; k < row.size(); ++k) row[k] *= 1.0 - config.reply_focus * evidence.surrounding[k];
    }
    for (double& v : row) v += config.activity_floor;
    normalize(row);
    return row;
}

double switch_cost(const WordTiming& previous, const WordTiming& word, const mg_align_config& config) {
    if (previous.ends_sentence) return 0.0;
    return config.switch_cost * (previous.short_reply || word.short_reply ? kReplySwitchShare : 1.0);
}

// 앞 단어에서 이 단어로 넘어올 때 화자가 바뀌는 쪽에 곱하는 값.
double switch_factor(const WordTiming& previous, const Evidence& previous_evidence,
                     const WordTiming& word, const Evidence& evidence, const mg_align_config& config) {
    const double silence = static_cast<double>(std::max<int64_t>(0, word.start_ms - previous_evidence.end_ms));
    const double near = std::exp(-silence / config.context_ms);
    const double cost = switch_cost(previous, word, config);
    const double someone_speaks = strongest_activity(evidence);
    // 가까운 단어: exp(-cost) 에 누군가 말할 확률을 곱한 것. 멀어질수록 1(앞 단어를 보지 않음)로 간다.
    return 1.0 - near * (1.0 - someone_speaks * std::exp(-cost));
}

// row[k] <- row[k] + factor * (나머지의 합)
void transition(Row& row, double factor) {
    const double sum = std::accumulate(row.begin(), row.end(), 0.0);
    for (double& v : row) v = v + factor * (sum - v);
}

std::vector<Row> posteriors(const std::vector<Row>& likelihoods, const std::vector<double>& factors) {
    const size_t n = likelihoods.size();
    std::vector<Row> out(n);
    const auto multiply = [](Row& a, const Row& b) {
        for (size_t k = 0; k < a.size(); ++k) a[k] *= b[k];
        normalize(a);
    };
    for (size_t i = 0; i < n; ++i) {
        out[i] = likelihoods[i];
        if (i == 0) continue;
        Row from_left = out[i - 1];
        transition(from_left, factors[i]);
        multiply(out[i], from_left);
    }
    Row from_right(n ? likelihoods[0].size() : 0, 1.0);
    for (size_t i = n; i-- > 1;) {
        multiply(from_right, likelihoods[i]);
        transition(from_right, factors[i]);
        multiply(out[i - 1], from_right);
    }
    return out;
}

mg_align_word_speaker decide(const Row& posterior, const Evidence& evidence, const mg_align_config& config) {
    const auto best = std::max_element(posterior.begin(), posterior.end());
    mg_align_word_speaker out{};
    out.speaker = static_cast<int32_t>(best - posterior.begin());
    out.confidence = static_cast<float>(*best);
    out.uncertain = !evidence.speech || out.confidence < config.uncertain_below;
    out.other_speaker = MG_ALIGN_SPEAKER_UNKNOWN;
    if (strongest_activity(evidence) < kFaintestActivity && out.confidence < config.uncertain_below) {
        out.speaker = MG_ALIGN_SPEAKER_UNKNOWN;
        out.confidence = 0;
    }
    out.overlapped = evidence.overlap > config.overlap_share;
    if (out.overlapped) {
        float loudest = 0;
        for (int32_t k = 0; k < config.n_speakers; ++k) {
            const float activity = evidence.activity[static_cast<size_t>(k)];
            if (k != out.speaker && activity > loudest) {
                loudest = activity;
                out.other_speaker = k;
            }
        }
    }
    return out;
}

}  // namespace

std::vector<mg_align_word_speaker> attribute(const std::vector<WordTiming>& words,
                                             const std::vector<Evidence>& evidence,
                                             const mg_align_config& config) {
    std::vector<Row> likelihoods;
    std::vector<double> factors(words.size(), 1.0);
    likelihoods.reserve(words.size());
    for (size_t i = 0; i < words.size(); ++i) {
        likelihoods.push_back(likelihood(evidence[i], config));
        if (i > 0) factors[i] = switch_factor(words[i - 1], evidence[i - 1], words[i], evidence[i], config);
    }
    const std::vector<Row> rows = posteriors(likelihoods, factors);
    std::vector<mg_align_word_speaker> out;
    out.reserve(words.size());
    for (size_t i = 0; i < words.size(); ++i) out.push_back(decide(rows[i], evidence[i], config));
    return out;
}

}  // namespace mg::align
