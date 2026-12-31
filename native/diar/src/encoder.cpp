#include "encoder.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <stdexcept>

#include "errors.h"
#include "ggml-cpu.h"
#include "gguf.h"

namespace mg::diar {
namespace {

constexpr const char* kArch = "malgyeol-nemotron3-diar";
constexpr size_t kMaxGraphNodes = 4096;

[[noreturn]] void bad_model(const std::string& message) {
    throw Error(MG_DIAR_IO_ERROR, "model: " + message);
}

// GGUF 머리글과 파일을 함께 들고 있다가 텐서를 하나씩 읽는다.
class GgufReader {
public:
    explicit GgufReader(const std::string& path) {
        file_ = std::fopen(path.c_str(), "rb");
        if (!file_) bad_model("cannot open " + path);
        gguf_init_params params{/*no_alloc=*/true, /*ctx=*/&meta_};
        gguf_ = gguf_init_from_file(path.c_str(), params);
        if (!gguf_) {
            std::fclose(file_);
            bad_model("not a GGUF file: " + path);
        }
    }
    ~GgufReader() {
        gguf_free(gguf_);
        ggml_free(meta_);
        std::fclose(file_);
    }
    GgufReader(const GgufReader&) = delete;
    GgufReader& operator=(const GgufReader&) = delete;

    std::string text(const std::string& key) const {
        return gguf_get_val_str(gguf_, find(key, GGUF_TYPE_STRING));
    }
    int integer(const std::string& key) const {
        const uint32_t value = gguf_get_val_u32(gguf_, find(key, GGUF_TYPE_UINT32));
        if (value > 1u << 20) bad_model("value out of range: " + key);
        return static_cast<int>(value);
    }
    float real(const std::string& key) const {
        return gguf_get_val_f32(gguf_, find(key, GGUF_TYPE_FLOAT32));
    }

    ggml_type type(const std::string& name) const { return meta(name)->type; }

    // 저장 형식과 상관없이 FP32 로 읽는다(양자화 텐서는 받지 않는다).
    std::vector<float> floats(const std::string& name, size_t count) const {
        const ggml_tensor* t = meta(name);
        if (static_cast<size_t>(ggml_nelements(t)) != count) bad_model("unexpected size: " + name);
        std::vector<float> out(count);
        if (t->type == GGML_TYPE_F32) {
            read(name, out.data(), count * sizeof(float));
        } else if (t->type == GGML_TYPE_BF16) {
            std::vector<ggml_bf16_t> raw(count);
            read(name, raw.data(), count * sizeof(ggml_bf16_t));
            ggml_bf16_to_fp32_row(raw.data(), out.data(), static_cast<int64_t>(count));
        } else {
            bad_model(std::string("unsupported tensor type for ") + name);
        }
        return out;
    }
    std::vector<uint8_t> bytes(const std::string& name) const {
        std::vector<uint8_t> out(ggml_nbytes(meta(name)));
        read(name, out.data(), out.size());
        return out;
    }

private:
    int64_t find(const std::string& key, gguf_type type) const {
        const std::string full = std::string(kArch) + "." + key;
        const int64_t id = gguf_find_key(gguf_, full.c_str());
        if (id < 0 || gguf_get_kv_type(gguf_, id) != type) bad_model("missing key " + full);
        return id;
    }
    const ggml_tensor* meta(const std::string& name) const {
        const ggml_tensor* t = ggml_get_tensor(meta_, name.c_str());
        if (!t) bad_model("missing tensor " + name);
        return t;
    }
    void read(const std::string& name, void* out, size_t n) const {
        const int64_t id = gguf_find_tensor(gguf_, name.c_str());
        const size_t offset = gguf_get_data_offset(gguf_) + gguf_get_tensor_offset(gguf_, id);
        if (fseeko(file_, static_cast<off_t>(offset), SEEK_SET) != 0 ||
            std::fread(out, 1, n, file_) != n) {
            bad_model("truncated file at tensor " + name);
        }
    }

    std::FILE* file_ = nullptr;
    gguf_context* gguf_ = nullptr;
    ggml_context* meta_ = nullptr;
};

// 가중치 텐서를 먼저 선언하고, 버퍼를 잡은 뒤 한꺼번에 채운다.
class WeightLoader {
public:
    WeightLoader(const GgufReader& reader, ggml_context* context)
        : reader_(reader), context_(context) {}

    Linear linear(const std::string& prefix, int64_t in, int64_t out, bool bias = true) {
        Linear l;
        l.weight = matrix(prefix + ".weight", in, out);
        if (bias) l.bias = vector(prefix + ".bias", out);
        return l;
    }
    Linear norm(const std::string& prefix, int64_t dim) {
        return {vector(prefix + ".weight", dim), vector(prefix + ".bias", dim)};
    }
    void fill() const {
        for (ggml_tensor* t : declared_) {
            const std::string name = t->name;
            if (t->type == GGML_TYPE_F32) {
                const std::vector<float> data = reader_.floats(name, ggml_nelements(t));
                ggml_backend_tensor_set(t, data.data(), 0, ggml_nbytes(t));
            } else {
                const std::vector<uint8_t> data = reader_.bytes(name);
                if (data.size() != ggml_nbytes(t)) bad_model("unexpected size: " + name);
                ggml_backend_tensor_set(t, data.data(), 0, data.size());
            }
        }
    }

private:
    // bf16 은 공식 체크포인트의 형식이라 FP32 로 펼쳐도 값이 같다. 계산은 FP32 로 한다.
    // 양자화는 행렬곱의 가중치에만 받는다.
    ggml_tensor* matrix(const std::string& name, int64_t ne0, int64_t ne1) {
        const bool quantized = reader_.type(name) == GGML_TYPE_Q8_0;
        const ggml_type type = quantized ? GGML_TYPE_Q8_0 : GGML_TYPE_F32;
        if (ne0 % ggml_blck_size(type) != 0) bad_model("unexpected shape: " + name);
        return declare(name, ggml_new_tensor_2d(context_, type, ne0, ne1));
    }
    ggml_tensor* vector(const std::string& name, int64_t dim) {
        return declare(name, ggml_new_tensor_1d(context_, GGML_TYPE_F32, dim));
    }
    ggml_tensor* declare(const std::string& name, ggml_tensor* t) {
        ggml_set_name(t, name.c_str());
        declared_.push_back(t);
        return t;
    }

    const GgufReader& reader_;
    ggml_context* context_;
    std::vector<ggml_tensor*> declared_;
};

ggml_tensor* apply(ggml_context* g, const Linear& l, ggml_tensor* x) {
    x = ggml_mul_mat(g, l.weight, x);
    return l.bias ? ggml_add(g, x, l.bias) : x;
}

ggml_tensor* normalize(ggml_context* g, const Linear& l, ggml_tensor* x, float eps) {
    return ggml_add(g, ggml_mul(g, ggml_norm(g, x, eps), l.weight), l.bias);
}

ggml_tensor* attention(ggml_context* g, const NetworkConfig& c, const Layer& layer, ggml_tensor* x,
                       ggml_tensor* positions) {
    const int64_t frames = x->ne[1];
    const int64_t head = c.d_model / c.n_heads;
    ggml_tensor* qkv = ggml_mul_mat(g, layer.qkv.weight, x);
    const auto part = [&](int i) {
        return ggml_view_3d(g, qkv, head, c.n_heads, frames, ggml_row_size(qkv->type, head),
                            qkv->nb[1], ggml_row_size(qkv->type, c.d_model) * i);
    };
    const auto rotate = [&](ggml_tensor* t) {
        return ggml_rope_ext(g, t, positions, nullptr, static_cast<int>(head), GGML_ROPE_TYPE_NEOX,
                             c.max_positions, c.rope_base, 1.0f, 0.0f, 1.0f, 0.0f, 0.0f);
    };
    // 연속 메모리로 펴 둬야 ggml 이 빠른 행렬곱(tinyBLAS)을 쓴다.
    ggml_tensor* q = ggml_cont(g, ggml_permute(g, rotate(part(0)), 0, 2, 1, 3));
    ggml_tensor* k = ggml_cont(g, ggml_permute(g, rotate(part(1)), 0, 2, 1, 3));
    ggml_tensor* v = ggml_cont(g, ggml_permute(g, part(2), 1, 2, 0, 3));
    ggml_tensor* scores = ggml_mul_mat(g, k, q);
    scores = ggml_soft_max_ext(g, scores, nullptr, 1.0f / std::sqrt(static_cast<float>(head)), 0.0f);
    ggml_tensor* mixed = ggml_permute(g, ggml_mul_mat(g, v, scores), 0, 2, 1, 3);
    return apply(g, layer.attn_out, ggml_cont_2d(g, mixed, c.d_model, frames));
}

ggml_tensor* feed_forward(ggml_context* g, const Layer& layer, ggml_tensor* x) {
    // 공식 코드는 근사하지 않은 GELU 다. ggml_gelu(FP16 표)는 쓰지 않는다.
    return apply(g, layer.ffn_down, ggml_gelu_erf(g, apply(g, layer.ffn_up, x)));
}

ggml_tensor* speaker_head(ggml_context* g, const NetworkConfig& c, const Weights& w,
                          ggml_tensor* x) {
    const int64_t frames = x->ne[1];
    x = apply(g, w.proj, x);
    // Conv1d(k=3, padding=1): 앞뒤에 0 프레임을 붙이고 이웃한 세 프레임을 한 줄로 이어 곱한다.
    ggml_tensor* padded = ggml_pad_ext(g, x, 0, 0, 1, 1, 0, 0, 0, 0);
    ggml_tensor* windows = ggml_cont(
        g, ggml_view_2d(g, padded, 3 * static_cast<int64_t>(c.d_head), frames, padded->nb[1], 0));
    x = apply(g, w.upsample, windows);
    x = ggml_reshape_2d(g, x, c.d_head, frames * c.subsampling);
    x = apply(g, w.dense, ggml_relu(g, x));
    x = apply(g, w.out, ggml_relu(g, x));
    return ggml_sigmoid(g, x);
}

}  // namespace

std::shared_ptr<const EncoderModel> EncoderModel::load(const std::string& path) {
    const GgufReader r(path);
    std::shared_ptr<EncoderModel> m(new EncoderModel());

    NetworkConfig& c = m->config_;
    c.sample_rate = r.integer("sample_rate");
    c.n_layers = r.integer("n_layers");
    c.n_heads = r.integer("n_heads");
    c.d_model = r.integer("d_model");
    c.d_ff = r.integer("d_ff");
    c.d_head = r.integer("d_head");
    c.subsampling = r.integer("subsampling");
    c.max_positions = r.integer("max_positions");
    c.n_speakers = r.integer("n_speakers");
    c.n_mels = r.integer("n_mels");
    c.rope_base = r.real("rope_base");
    c.norm_eps = r.real("norm_eps");
    if (c.sample_rate != 16000 || c.n_layers < 1 || c.n_heads < 1 || c.d_model < 1 || c.d_ff < 1 ||
        c.d_head < 1 || c.d_model % c.n_heads != 0 || c.d_model / c.n_heads % 2 != 0 ||
        c.subsampling < 1 || c.n_speakers < 1 || c.n_mels < 1 || !(c.rope_base > 0.0f) ||
        !(c.norm_eps > 0.0f) || !std::isfinite(c.rope_base) || !std::isfinite(c.norm_eps)) {
        bad_model("unsupported network configuration");
    }

    MelConfig mel;
    mel.n_fft = r.integer("n_fft");
    mel.win_length = r.integer("win_length");
    mel.hop_length = r.integer("hop_length");
    mel.n_mels = c.n_mels;
    mel.preemphasis = r.real("preemphasis");
    mel.log_guard = r.real("log_guard");
    mel.window = r.floats("mel.window", mel.win_length);
    mel.filterbank = r.floats("mel.filterbank", static_cast<size_t>(c.n_mels) * (mel.n_fft / 2 + 1));
    try {
        m->mel_tables_ = std::make_shared<MelTables>(std::move(mel));
    } catch (const std::invalid_argument& e) {
        bad_model(e.what());
    }

    SpeakerCacheConfig& rules = m->cache_rules_;
    rules.n_speakers = c.n_speakers;
    rules.embedding_dim = c.d_model;
    rules.silence_frames_per_speaker = r.integer("cache.silence_frames_per_speaker");
    rules.score_threshold = r.real("cache.score_threshold");
    rules.latest_boost = r.real("cache.latest_boost");
    rules.strong_boost_rate = r.real("cache.strong_boost_rate");
    rules.weak_boost_rate = r.real("cache.weak_boost_rate");
    rules.min_positive_rate = r.real("cache.min_positive_rate");
    rules.silence_embedding = r.floats("silence_embedding", c.d_model);

    m->revision_ = r.text("source.revision");
    m->source_sha256_ = r.text("source.nemo_sha256");
    m->weight_type_ = r.text("weight_type");

    const size_t max_tensors = static_cast<size_t>(c.n_layers) * 12 + 16;
    m->context_ = ggml_init({ggml_tensor_overhead() * max_tensors, nullptr, /*no_alloc=*/true});
    if (!m->context_) throw std::bad_alloc();
    WeightLoader loader(r, m->context_);
    Weights& w = m->weights_;
    w.embed = loader.linear("embed", static_cast<int64_t>(c.n_mels) * c.subsampling, c.d_model, false);
    w.embed_norm = loader.norm("embed_norm", c.d_model);
    for (int i = 0; i < c.n_layers; ++i) {
        const std::string p = "blk." + std::to_string(i) + ".";
        Layer l;
        l.norm1 = loader.norm(p + "norm1", c.d_model);
        l.qkv = loader.linear(p + "qkv", c.d_model, 3 * static_cast<int64_t>(c.d_model), false);
        l.attn_out = loader.linear(p + "attn_out", c.d_model, c.d_model);
        l.norm2 = loader.norm(p + "norm2", c.d_model);
        l.ffn_up = loader.linear(p + "ffn_up", c.d_model, c.d_ff);
        l.ffn_down = loader.linear(p + "ffn_down", c.d_ff, c.d_model);
        w.layers.push_back(l);
    }
    w.final_norm = loader.norm("final_norm", c.d_model);
    w.proj = loader.linear("head.proj", c.d_model, c.d_head);
    w.upsample = loader.linear("head.upsample", 3 * static_cast<int64_t>(c.d_head),
                               static_cast<int64_t>(c.d_head) * c.subsampling);
    w.dense = loader.linear("head.dense", c.d_head, c.d_head);
    w.out = loader.linear("head.out", c.d_head, c.n_speakers);

    m->buffer_ = ggml_backend_alloc_ctx_tensors_from_buft(m->context_, ggml_backend_cpu_buffer_type());
    if (!m->buffer_) throw std::bad_alloc();
    loader.fill();
    return m;
}

EncoderModel::~EncoderModel() {
    ggml_backend_buffer_free(buffer_);
    ggml_free(context_);
}

EncoderRunner::EncoderRunner(std::shared_ptr<const EncoderModel> model, int n_threads,
                             const std::atomic<bool>* cancel)
    : model_(std::move(model)),
      n_threads_(n_threads),
      cancel_(cancel),
      graph_memory_(ggml_tensor_overhead() * kMaxGraphNodes +
                    ggml_graph_overhead_custom(kMaxGraphNodes, false)) {}

bool EncoderRunner::run(const std::vector<float>& context, const float* mel, int mel_frames,
                        EncoderOutput& out) {
    const NetworkConfig& c = model_->config();
    const Weights& w = model_->weights();
    const int chunk = (mel_frames + c.subsampling - 1) / c.subsampling;
    const int before = static_cast<int>(context.size() / c.d_model);
    const int frames = before + chunk;

    ggml_context* g =
        ggml_init({graph_memory_.size(), graph_memory_.data(), /*no_alloc=*/true});
    if (!g) throw std::bad_alloc();
    const std::unique_ptr<ggml_context, decltype(&ggml_free)> graph_context(g, ggml_free);

    const auto input = [&](ggml_type type, int64_t ne0, int64_t ne1) {
        ggml_tensor* t = ggml_new_tensor_2d(g, type, ne0, ne1);
        ggml_set_input(t);
        return t;
    };
    ggml_tensor* mel_in = input(GGML_TYPE_F32, static_cast<int64_t>(c.n_mels) * c.subsampling, chunk);
    ggml_tensor* positions = ggml_new_tensor_1d(g, GGML_TYPE_I32, frames);
    ggml_set_input(positions);
    ggml_tensor* embeddings = apply(g, w.embed, mel_in);
    ggml_set_output(embeddings);

    ggml_tensor* x = embeddings;
    ggml_tensor* context_in = nullptr;
    if (before > 0) {
        context_in = input(GGML_TYPE_F32, c.d_model, before);
        x = ggml_concat(g, context_in, embeddings, 1);
    }
    x = normalize(g, w.embed_norm, x, c.norm_eps);
    for (const Layer& layer : w.layers) {
        x = ggml_add(g, x, attention(g, c, layer, normalize(g, layer.norm1, x, c.norm_eps), positions));
        x = ggml_add(g, x, feed_forward(g, layer, normalize(g, layer.norm2, x, c.norm_eps)));
    }
    ggml_tensor* probs = speaker_head(g, c, w, normalize(g, w.final_norm, x, c.norm_eps));
    ggml_set_output(probs);

    ggml_cgraph* graph = ggml_new_graph_custom(g, kMaxGraphNodes, false);
    ggml_build_forward_expand(graph, probs);
    if (!allocator_) allocator_.reset(ggml_gallocr_new(ggml_backend_cpu_buffer_type()));
    if (!allocator_) throw std::bad_alloc();
    if (!ggml_gallocr_alloc_graph(allocator_.get(), graph)) {
        // 실패한 할당기는 빈 버퍼를 쥔 채 다음에 성공했다고 답한다. 다음 번에 새로 만든다.
        allocator_.reset();
        throw std::bad_alloc();
    }

    const size_t mel_bytes = static_cast<size_t>(mel_frames) * c.n_mels * sizeof(float);
    ggml_backend_tensor_set(mel_in, mel, 0, mel_bytes);
    ggml_backend_tensor_memset(mel_in, 0, mel_bytes, ggml_nbytes(mel_in) - mel_bytes);
    if (context_in) ggml_backend_tensor_set(context_in, context.data(), 0, ggml_nbytes(context_in));
    std::vector<int32_t> index(frames);
    for (int i = 0; i < frames; ++i) index[i] = i;
    ggml_backend_tensor_set(positions, index.data(), 0, ggml_nbytes(positions));

    // 작업 버퍼를 직접 쥔다. ggml 의 CPU backend 는 이 할당이 실패하면 지운 포인터를 남긴다.
    ggml_cplan plan = ggml_graph_plan(graph, n_threads_, nullptr);
    if (work_.size() < plan.work_size) work_.resize(plan.work_size);
    plan.work_data = work_.data();
    plan.abort_callback = [](void* flag) {
        return static_cast<const std::atomic<bool>*>(flag)->load(std::memory_order_relaxed);
    };
    plan.abort_callback_data = const_cast<std::atomic<bool>*>(cancel_);
    const ggml_status status = ggml_graph_compute(graph, &plan);
    if (status == GGML_STATUS_ABORTED) return false;
    if (status == GGML_STATUS_ALLOC_FAILED) throw std::bad_alloc();
    if (status != GGML_STATUS_SUCCESS) {
        throw Error(MG_DIAR_INTERNAL_ERROR, "encoder: graph compute failed");
    }

    out.embeddings.resize(ggml_nelements(embeddings));
    out.probs.resize(ggml_nelements(probs));
    ggml_backend_tensor_get(embeddings, out.embeddings.data(), 0, ggml_nbytes(embeddings));
    ggml_backend_tensor_get(probs, out.probs.data(), 0, ggml_nbytes(probs));
    return true;
}

}  // namespace mg::diar
