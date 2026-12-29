#include "session.h"

#include <algorithm>
#include <cmath>

#include "errors.h"
#include "state_io.h"

namespace mg::diar {
namespace {

// 한 번에 멜로 바꾸는 표본 수. 큰 PCM 을 통째로 받아도 멜 버퍼가 한 조각 남짓을 넘지 않는다.
constexpr size_t kPushBlock = 16000;
constexpr int kMaxThreads = 64;

SpeakerCacheConfig cache_config(const EncoderModel& model, const mg_diar_config& c) {
    SpeakerCacheConfig out = model.cache_rules();
    out.cache_frames = c.speaker_cache_frames;
    out.fifo_frames = c.fifo_frames;
    out.update_period = c.cache_update_period;
    return out;
}

mg_diar_config checked(const EncoderModel& model, mg_diar_config c) {
    const int limit = model.config().max_positions;
    const int min_cache =
        (1 + model.cache_rules().silence_frames_per_speaker) * model.config().n_speakers;
    const auto within = [limit](int32_t v, int low) { return v >= low && v <= limit; };
    if (!within(c.speaker_cache_frames, min_cache) || !within(c.fifo_frames, 0) ||
        !within(c.chunk_frames, 1) || !within(c.right_context_frames, 0) ||
        !within(c.cache_update_period, 1) || c.n_threads > kMaxThreads ||
        c.speaker_cache_frames + c.fifo_frames + c.chunk_frames + c.right_context_frames > limit) {
        throw Error(MG_DIAR_INVALID_ARGUMENT, "session: invalid streaming configuration");
    }
    if (c.n_threads < 1) c.n_threads = 4;
    return c;
}

// 10 ms 확률을 인코더 프레임(80 ms) 평균으로 줄인다. 캐시 규칙은 이 값을 본다.
std::vector<float> average_frames(const std::vector<float>& probs, int factor, int speakers) {
    std::vector<float> out(probs.size() / factor, 0.0f);
    const size_t frames = out.size() / speakers;
    for (size_t t = 0; t < frames; ++t) {
        for (int s = 0; s < speakers; ++s) {
            float sum = 0.0f;
            for (int i = 0; i < factor; ++i) sum += probs[(t * factor + i) * speakers + s];
            out[t * speakers + s] = sum / static_cast<float>(factor);
        }
    }
    return out;
}

}  // namespace

Session::Session(std::shared_ptr<const EncoderModel> model, const mg_diar_config& config)
    : model_(std::move(model)),
      config_(checked(*model_, config)),
      runner_(model_, config_.n_threads, &cancel_),
      frontend_(model_->mel_tables()),
      cache_(cache_config(*model_, config_)) {}

void Session::check_usable() const {
    if (broken_) {
        throw Error(MG_DIAR_INTERNAL_ERROR,
                    "session: a previous call failed; load a saved state or open a new session");
    }
}

bool Session::push(const float* pcm, size_t n, size_t& consumed) {
    consumed = 0;
    check_usable();
    if (ended_) throw Error(MG_DIAR_FINISHED, "session: push after flush");
    // NaN 하나가 캐시에 들어가면 녹음이 끝날 때까지 결과를 망친다. 받기 전에 막는다.
    if (!std::all_of(pcm, pcm + n, [](float v) { return std::isfinite(v); })) {
        throw Error(MG_DIAR_INVALID_ARGUMENT, "session: PCM contains a non-finite sample");
    }
    broken_ = true;
    bool done = run_ready_steps();
    while (done && consumed < n) {
        const size_t take = std::min(kPushBlock, n - consumed);
        frontend_.push(pcm + consumed, take, mel_);
        consumed += take;
        done = run_ready_steps();
    }
    broken_ = false;
    return done;
}

bool Session::flush() {
    check_usable();
    broken_ = true;
    if (!ended_) {
        frontend_.finish(mel_);
        ended_ = true;
    }
    const bool done = run_ready_steps();
    broken_ = false;
    return done;
}

bool Session::run_ready_steps() {
    const int factor = model_->config().subsampling;
    const int chunk = config_.chunk_frames * factor;
    const int right = config_.right_context_frames * factor;
    while (true) {
        const int available = mel_available();
        if (available == 0 || (!ended_ && available < chunk + right)) return true;
        const int take = std::min(chunk, available);
        if (!run_step(take, std::min(right, available - take))) return false;
    }
}

bool Session::run_step(int chunk_mel, int context_mel) {
    if (cancel_.load(std::memory_order_relaxed)) return false;
    const NetworkConfig& c = model_->config();

    std::vector<float> context;
    const SpeakerCacheState& past = cache_.state();
    context.reserve(past.cache.size() + past.fifo.size());
    context.insert(context.end(), past.cache.begin(), past.cache.end());
    context.insert(context.end(), past.fifo.begin(), past.fifo.end());

    EncoderOutput result;
    if (!runner_.run(context, mel_.data(), chunk_mel + context_mel, result)) return false;

    // 여기부터 상태를 바꾼다. 취소는 위에서만 일어나므로 조각은 통째로 반영되거나 전혀 안 된다.
    const size_t before = context.size() / c.d_model;
    const auto first =
        result.probs.begin() + static_cast<std::ptrdiff_t>(before * c.subsampling * c.n_speakers);
    probs_.insert(probs_.end(), first, first + static_cast<std::ptrdiff_t>(chunk_mel) * c.n_speakers);

    const int chunk_frames = (chunk_mel + c.subsampling - 1) / c.subsampling;
    cache_.update(result.embeddings.data(), chunk_frames,
                  average_frames(result.probs, c.subsampling, c.n_speakers).data());
    mel_.erase(mel_.begin(), mel_.begin() + static_cast<std::ptrdiff_t>(chunk_mel) * c.n_mels);
    return true;
}

int64_t Session::frames_available() const {
    return static_cast<int64_t>(probs_.size() / static_cast<size_t>(n_speakers()));
}

size_t Session::read(float* probs, size_t capacity_frames, int64_t& first_frame) {
    first_frame = probs_first_;
    const size_t n = std::min(capacity_frames, static_cast<size_t>(frames_available()));
    const auto end = probs_.begin() + static_cast<std::ptrdiff_t>(n * n_speakers());
    std::copy(probs_.begin(), end, probs);
    probs_.erase(probs_.begin(), end);
    probs_first_ += static_cast<int64_t>(n);
    return n;
}

std::vector<uint8_t> Session::save() const {
    check_usable();
    StateWriter w;
    w.text(model_->fingerprint());
    w.value(config_.speaker_cache_frames);
    w.value(config_.fifo_frames);
    w.value(config_.chunk_frames);
    w.value(config_.right_context_frames);
    w.value(config_.cache_update_period);
    const MelState& mel = frontend_.state();
    w.value(mel.samples_seen);
    w.value(mel.frames_done);
    w.value(mel.previous_sample);
    w.floats(mel.tail);
    w.floats(mel_);
    const SpeakerCacheState& cache = cache_.state();
    w.floats(cache.cache);
    w.floats(cache.cache_probs);
    w.floats(cache.fifo);
    w.value<uint8_t>(cache.compressed);
    w.value(probs_first_);
    w.floats(probs_);
    w.value<uint8_t>(ended_);
    return w.finish();
}

void Session::load(const uint8_t* data, size_t n) {
    StateReader r(data, n);
    if (r.text() != model_->fingerprint()) r.fail("saved with a different model");
    for (const int32_t expected :
         {config_.speaker_cache_frames, config_.fifo_frames, config_.chunk_frames,
          config_.right_context_frames, config_.cache_update_period}) {
        if (r.value<int32_t>() != expected) r.fail("saved with a different configuration");
    }
    MelState mel;
    mel.samples_seen = r.value<int64_t>();
    mel.frames_done = r.value<int64_t>();
    mel.previous_sample = r.value<float>();
    mel.tail = r.floats();
    std::vector<float> mel_frames = r.floats();
    SpeakerCacheState cache;
    cache.cache = r.floats();
    cache.cache_probs = r.floats();
    cache.fifo = r.floats();
    cache.compressed = r.value<uint8_t>() != 0;
    const int64_t probs_first = r.value<int64_t>();
    std::vector<float> probs = r.floats();
    const bool ended = r.value<uint8_t>() != 0;
    r.expect_end();
    const size_t mel_dim = model_->config().n_mels, speakers = n_speakers();
    // 멜 한 프레임이 확률 한 프레임이 된다. 어긋나면 화자 시간축이 밀린다.
    if (mel_frames.size() % mel_dim != 0 || probs.size() % speakers != 0 || probs_first < 0 ||
        probs_first != mel.frames_done - static_cast<int64_t>(mel_frames.size() / mel_dim) -
                           static_cast<int64_t>(probs.size() / speakers)) {
        r.fail("inconsistent buffer sizes");
    }

    MelFrontend next_frontend(model_->mel_tables());
    SpeakerCache next_cache(cache_config(*model_, config_));
    try {
        next_frontend.set_state(std::move(mel));
        next_cache.set_state(std::move(cache));
    } catch (const std::invalid_argument& e) {
        r.fail(e.what());
    }
    // 검사를 모두 통과한 뒤에만 바꾼다. 아래 대입은 예외를 내지 않는다.
    frontend_ = std::move(next_frontend);
    cache_ = std::move(next_cache);
    mel_ = std::move(mel_frames);
    probs_ = std::move(probs);
    probs_first_ = probs_first;
    ended_ = ended;
    broken_ = false;
}

}  // namespace mg::diar
