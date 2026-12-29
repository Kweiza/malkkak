#include "relay.hpp"

#include <algorithm>
#include <chrono>
#include <stdexcept>

namespace mg {
namespace {

using Clock = std::chrono::steady_clock;

double milliseconds_since(Clock::time_point started) {
    return std::chrono::duration<double, std::milli>(Clock::now() - started).count();
}

}  // namespace

Relay::Relay(mg_npu *npu, std::vector<std::string> graphs, std::string options, bool keep_loaded, const RelayCalls &calls)
    : npu_(npu), graphs_(std::move(graphs)), options_(std::move(options)), calls_(calls) {
    for (size_t g = 0; keep_loaded && g < graphs_.size(); ++g) loaded_.push_back(load(g));
}

bool Relay::run(size_t begin, size_t end) {
    // 그래프 사이의 텐서는 메모리에 둔다
    std::vector<std::vector<std::pair<std::string, Buffer>>> between(end - begin);
    for (size_t g = 0; g < graphs_.size(); ++g) {
        if (stopped()) return false;
        Graph once = loaded_.empty() ? load(g) : nullptr;
        for (size_t item = begin; item < end; ++item) {
            if (stopped()) return false;
            step(once ? once.get() : loaded_[g].get(), g, item, between[item - begin]);
        }
        if (once) {
            const auto started = Clock::now();
            once.reset();
            report({RelayEvent::kUnload, g, 0, milliseconds_since(started)});
        }
    }
    return true;
}

Graph Relay::load(size_t graph) {
    const auto started = Clock::now();
    Graph made(mg_npu_load(npu_, graphs_[graph].c_str(), options_.c_str()));
    if (!made) throw std::runtime_error(mg_npu_last_error());
    const mg_npu_placement placed = mg_npu_get_placement(made.get());
    placement_.nodes_npu += placed.nodes_npu;
    placement_.nodes_cpu += placed.nodes_cpu;
    report({RelayEvent::kLoad, graph, 0, milliseconds_since(started)});
    return made;
}

void Relay::step(mg_npu_graph *graph, size_t index, size_t item, std::vector<std::pair<std::string, Buffer>> &tensors) {
    std::vector<Buffer> owned;
    std::vector<const void *> inputs;
    owned.reserve(mg_npu_input_count(graph));
    for (size_t i = 0; i < mg_npu_input_count(graph); ++i) {
        const mg_npu_tensor want = mg_npu_input(graph, i);
        const auto passed = std::find_if(tensors.begin(), tensors.end(), [&](const auto &one) { return one.first == want.name; });
        owned.push_back(passed != tensors.end() ? std::move(passed->second) : calls_.input(item, want));
        if (owned.back().size() != want.bytes) throw std::runtime_error(std::string(want.name) + " 의 크기가 그래프의 입력과 다르다");
        inputs.push_back(owned.back().data());
    }
    std::vector<Buffer> made;
    std::vector<void *> outputs;
    for (size_t i = 0; i < mg_npu_output_count(graph); ++i) made.emplace_back(mg_npu_output(graph, i).bytes);
    for (Buffer &buffer : made) outputs.push_back(buffer.data());

    const auto started = Clock::now();
    if (mg_npu_run(graph, inputs.data(), outputs.data()) != 0) throw std::runtime_error(mg_npu_last_error());
    const double elapsed = milliseconds_since(started);
    // 다음 그래프는 이 그래프의 출력과 밖에서 주는 입력만 쓴다. 긴 음성에서 조각마다 쌓이지 않게 한다
    tensors.clear();
    for (size_t i = 0; i < made.size(); ++i) {
        const mg_npu_tensor tensor = mg_npu_output(graph, i);
        calls_.output(item, index, tensor, made[i]);
        if (index + 1 < graphs_.size()) tensors.emplace_back(tensor.name, std::move(made[i]));
    }
    report({RelayEvent::kRun, index, item, elapsed});
}

}  // namespace mg
