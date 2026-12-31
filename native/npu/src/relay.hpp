// 이어지는 그래프(encoder 를 자른 조각들)에 음성 조각 여러 개를 통과시킨다. 앞 그래프의 출력이 같은 이름의 뒤 그래프 입력이 된다.
// 그래프를 한 번 올려 음성 조각을 모두 돌리고 내린 뒤 다음 그래프로 간다. 엔진(encoder.cpp)과 재는 도구(cli/chain.cpp)가 함께 쓴다.
#pragma once

#include <cstddef>
#include <functional>
#include <memory>
#include <string>
#include <vector>

#include "malgyeol_npu.h"

namespace mg {

using Buffer = std::vector<char>;

struct NpuClose {
    void operator()(mg_npu *npu) const { mg_npu_close(npu); }
    void operator()(mg_npu_graph *graph) const { mg_npu_unload(graph); }
};
using Npu = std::unique_ptr<mg_npu, NpuClose>;
using Graph = std::unique_ptr<mg_npu_graph, NpuClose>;

// 올리기, 돌리기, 내리기가 끝날 때마다 하나.
struct RelayEvent {
    enum Kind { kLoad, kRun, kUnload } kind;
    size_t graph;
    size_t item;  // kRun 에만
    double ms;
};

struct RelayCalls {
    // 앞 그래프가 만들지 않은 입력을 채워 준다. 크기는 want.bytes 여야 한다.
    std::function<Buffer(size_t item, const mg_npu_tensor &want)> input;
    // 그래프가 낸 것마다. 다음 그래프로 넘어갈 것도 온다.
    std::function<void(size_t item, size_t graph, const mg_npu_tensor &made, const Buffer &data)> output;
    std::function<void(const RelayEvent &)> event;  // 비워도 된다
    std::function<bool()> should_stop;              // 비워도 된다
};

class Relay {
public:
    // keep_loaded 면 그래프를 여기서 모두 올려 두고 끝까지 내리지 않는다.
    Relay(mg_npu *npu, std::vector<std::string> graphs, std::string options, bool keep_loaded, const RelayCalls &calls);

    // 음성 조각 [begin, end). should_stop 이 참이면 멈추고 false. 실패하면 std::runtime_error.
    bool run(size_t begin, size_t end);

    // 지금까지 올린 그래프의 연산이 실제로 놓인 자리
    mg_npu_placement placement() const { return placement_; }

private:
    Graph load(size_t graph);
    void step(mg_npu_graph *graph, size_t index, size_t item, std::vector<std::pair<std::string, Buffer>> &tensors);
    bool stopped() const { return calls_.should_stop && calls_.should_stop(); }
    void report(const RelayEvent &event) const {
        if (calls_.event) calls_.event(event);
    }

    mg_npu *npu_;
    const std::vector<std::string> graphs_;
    const std::string options_;
    const RelayCalls calls_;
    std::vector<Graph> loaded_;  // keep_loaded 일 때만
    mg_npu_placement placement_{};
};

}  // namespace mg
