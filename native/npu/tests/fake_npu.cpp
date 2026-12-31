#include "fake_npu.hpp"

#include <algorithm>
#include <cstring>
#include <stdexcept>

#include "guard.hpp"
#include "malgyeol_npu.h"

FakeNpu &fake_npu() {
    static FakeNpu fake;
    return fake;
}

std::string &mg::last_error() {
    thread_local std::string text;
    return text;
}

struct mg_npu {};
struct mg_npu_graph {
    int index;
    std::vector<mg_npu_tensor> inputs, outputs;
};

namespace {

mg_npu_tensor tensor(const char *name, std::initializer_list<int64_t> shape) {
    mg_npu_tensor made{name, {}, static_cast<int32_t>(shape.size()), sizeof(__fp16)};
    std::copy(shape.begin(), shape.end(), made.shape);
    for (int64_t size : shape) made.bytes *= static_cast<size_t>(size);
    return made;
}

}  // namespace

const char *mg_npu_last_error(void) { return mg::last_error().c_str(); }

mg_npu *mg_npu_open(const char *) { return new mg_npu; }
void mg_npu_close(mg_npu *npu) { delete npu; }

mg_npu_graph *mg_npu_load(mg_npu *, const char *path, const char *options) {
    return mg::guarded(
        [&] {
            FakeNpu &fake = fake_npu();
            const std::string name = std::strrchr(path, '/') + 1;
            const int index = name[4] - '0';
            if (index == fake.fail_load_at) throw std::runtime_error(name + " 을 올리지 못했다");
            if (std::strcmp(options, "htp_performance_mode=balanced") != 0) throw std::runtime_error("전원 모드가 balanced 가 아니다");
            auto *graph = new mg_npu_graph{index, {}, {}};
            const mg_npu_tensor hidden = tensor("hidden", {1, kFakeSteps, kFakeWidth}), mask = tensor("mask", {1, kFakeSteps, 1});
            if (index == 0) {
                graph->inputs = {tensor("mel", {1, 1, kFakeFrames, kFakeBins}), tensor("mask2", {1, 1, kFakeFrames / 2, 1}), tensor("mask4", {1, 1, kFakeFrames / 4, 1}), mask};
                graph->outputs = {hidden};
            } else {
                graph->inputs = {hidden, mask};
                if (index == 3) graph->outputs = {tensor("encoded", {1, kFakeSteps, kFakeWidth})};
                else graph->outputs = {hidden, tensor(index == 1 ? "block8" : "block24", {1, kFakeSteps, kFakeWidth})};
            }
            fake.trail.push_back("올림 " + std::to_string(index));
            fake.most_loaded = std::max(fake.most_loaded, ++fake.loaded);
            return graph;
        },
        nullptr);
}

void mg_npu_unload(mg_npu_graph *graph) {
    fake_npu().trail.push_back("내림 " + std::to_string(graph->index));
    --fake_npu().loaded;
    delete graph;
}

mg_npu_placement mg_npu_get_placement(const mg_npu_graph *) { return {1, 0}; }
size_t mg_npu_input_count(const mg_npu_graph *graph) { return graph->inputs.size(); }
size_t mg_npu_output_count(const mg_npu_graph *graph) { return graph->outputs.size(); }
mg_npu_tensor mg_npu_input(const mg_npu_graph *graph, size_t index) { return graph->inputs[index]; }
mg_npu_tensor mg_npu_output(const mg_npu_graph *graph, size_t index) { return graph->outputs[index]; }

int mg_npu_run(mg_npu_graph *graph, const void *const *inputs, void *const *outputs) {
    FakeNpu &fake = fake_npu();
    fake.trail.push_back("돌림 " + std::to_string(graph->index));
    const auto *first = static_cast<const __fp16 *>(inputs[0]);
    const auto *mask = static_cast<const __fp16 *>(inputs[graph->inputs.size() - 1]);
    if (graph->index == 0) {
        for (size_t i = 0; i < graph->inputs.size(); ++i) {
            const auto *bytes = static_cast<const char *>(inputs[i]);
            fake.seen[graph->inputs[i].name].emplace_back(bytes, bytes + graph->inputs[i].bytes);
        }
    }
    float valid = 0;
    for (int step = 0; step < kFakeSteps; ++step) valid += mask[step];
    for (size_t o = 0; o < graph->outputs.size(); ++o) {
        auto *out = static_cast<__fp16 *>(outputs[o]);
        for (int i = 0; i < kFakeSteps * kFakeWidth; ++i) {
            out[i] = graph->index == 0 ? static_cast<__fp16>(first[0] + valid) : static_cast<__fp16>(first[i] + 1 + 100 * static_cast<int>(o));
        }
    }
    return 0;
}
