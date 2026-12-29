#include "mel_frontend.h"

#include <algorithm>
#include <cmath>
#include <limits>
#include <stdexcept>

namespace mg::diar {

MelTables::MelTables(MelConfig config) : config_(std::move(config)) {
    const int n = config_.n_fft;
    const int bins = n / 2 + 1;
    if (n < 2 || (n & (n - 1)) != 0 || config_.win_length > n || config_.hop_length < 1 ||
        config_.hop_length > config_.win_length ||
        config_.window.size() != static_cast<size_t>(config_.win_length) ||
        config_.filterbank.size() != static_cast<size_t>(config_.n_mels) * bins) {
        throw std::invalid_argument("mel: unsupported feature configuration");
    }
    bands_.resize(config_.n_mels);
    for (int m = 0; m < config_.n_mels; ++m) {
        const float* row = config_.filterbank.data() + static_cast<size_t>(m) * bins;
        int first = 0, last = bins;
        while (first < bins && row[first] == 0.0f) ++first;
        while (last > first && row[last - 1] == 0.0f) --last;
        bands_[m] = {first, last};
    }
    cos_.resize(n / 2);
    sin_.resize(n / 2);
    for (int i = 0; i < n / 2; ++i) {
        const double angle = -2.0 * M_PI * i / n;
        cos_[i] = std::cos(angle);
        sin_[i] = std::sin(angle);
    }
    bit_reverse_.resize(n);
    for (int i = 1, j = 0; i < n; ++i) {
        int bit = n >> 1;
        for (; j & bit; bit >>= 1) j ^= bit;
        j ^= bit;
        bit_reverse_[i] = j;
    }
}

void MelTables::frame(const float* samples, float* out) const {
    const int n = config_.n_fft;
    const int offset = (n - config_.win_length) / 2;
    std::vector<double> re(n, 0.0), im(n, 0.0);
    for (int i = 0; i < config_.win_length; ++i) {
        re[bit_reverse_[offset + i]] =
            static_cast<double>(samples[i]) * static_cast<double>(config_.window[i]);
    }
    for (int len = 2; len <= n; len <<= 1) {
        const int half = len / 2;
        const int step = n / len;
        for (int start = 0; start < n; start += len) {
            for (int k = 0; k < half; ++k) {
                const double c = cos_[k * step], s = sin_[k * step];
                const int a = start + k, b = a + half;
                const double tr = re[b] * c - im[b] * s;
                const double ti = re[b] * s + im[b] * c;
                re[b] = re[a] - tr;
                im[b] = im[a] - ti;
                re[a] += tr;
                im[a] += ti;
            }
        }
    }
    const int bins = n / 2 + 1;
    for (int m = 0; m < config_.n_mels; ++m) {
        const float* row = config_.filterbank.data() + static_cast<size_t>(m) * bins;
        double energy = 0.0;
        for (int k = bands_[m].first; k < bands_[m].last; ++k) {
            energy += row[k] * (re[k] * re[k] + im[k] * im[k]);
        }
        out[m] = static_cast<float>(std::log(energy + config_.log_guard));
    }
}

MelFrontend::MelFrontend(std::shared_ptr<const MelTables> tables) : tables_(std::move(tables)) {
    state_.tail.assign(tables_->config().win_length / 2, 0.0f);
}

void MelFrontend::set_state(MelState state) {
    const MelConfig& c = tables_->config();
    // tail 의 길이는 표본 수와 프레임 수로 정해진다. finish 가 끝에 붙인 0 만큼만 더 길 수 있다.
    constexpr int64_t kLimit = int64_t(1) << 40;
    bool ok = state.samples_seen >= 0 && state.samples_seen < kLimit && state.frames_done >= 0 &&
              state.frames_done <= state.samples_seen;
    if (ok) {
        const int64_t half = c.win_length / 2;
        const int64_t extra = static_cast<int64_t>(state.tail.size()) -
                              (half + state.samples_seen - state.frames_done * c.hop_length);
        ok = extra >= 0 && extra <= half;
    }
    if (!ok) throw std::invalid_argument("mel: inconsistent sample position");
    state_ = std::move(state);
}

void MelFrontend::push(const float* pcm, size_t n, std::vector<float>& out) {
    if (n == 0) return;
    const float k = tables_->config().preemphasis;
    state_.tail.reserve(state_.tail.size() + n);
    for (size_t i = 0; i < n; ++i) {
        // 첫 표본은 앞 표본이 없으므로 그대로 둔다. previous_sample 의 처음 값 0 이 그 뜻이다.
        state_.tail.push_back(pcm[i] - k * state_.previous_sample);
        state_.previous_sample = pcm[i];
    }
    state_.samples_seen += static_cast<int64_t>(n);
    emit_ready(out, std::numeric_limits<int64_t>::max());
}

void MelFrontend::finish(std::vector<float>& out) {
    const MelConfig& c = tables_->config();
    const int64_t total = state_.samples_seen / c.hop_length;
    if (total > state_.frames_done) {
        const size_t need = static_cast<size_t>(total - 1 - state_.frames_done) * c.hop_length +
                            c.win_length;
        if (state_.tail.size() < need) state_.tail.resize(need, 0.0f);
    }
    emit_ready(out, total);
}

void MelFrontend::emit_ready(std::vector<float>& out, int64_t frame_limit) {
    const MelConfig& c = tables_->config();
    size_t start = 0;
    while (state_.frames_done < frame_limit && start + c.win_length <= state_.tail.size()) {
        const size_t at = out.size();
        out.resize(at + c.n_mels);
        tables_->frame(state_.tail.data() + start, out.data() + at);
        start += c.hop_length;
        ++state_.frames_done;
    }
    state_.tail.erase(state_.tail.begin(), state_.tail.begin() + static_cast<std::ptrdiff_t>(start));
}

}  // namespace mg::diar
