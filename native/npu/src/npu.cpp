#include "malgyeol_npu.h"

#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>

#include "guard.hpp"
#include "onnxruntime_cxx_api.h"
#include "onnxruntime_experimental_cxx_api.h"
#include "onnxruntime_session_options_config_keys.h"

namespace {

using mg::guarded;

constexpr const char *kProvider = "QNNExecutionProvider";

struct Tensor {
    std::string name;
    std::vector<int64_t> shape;

    size_t count() const {
        size_t total = 1;
        for (int64_t size : shape) total *= static_cast<size_t>(size);
        return total;
    }
    mg_npu_tensor describe() const {
        mg_npu_tensor out{name.c_str(), {}, static_cast<int32_t>(shape.size()), count() * sizeof(Ort::Float16_t)};
        std::memcpy(out.shape, shape.data(), shape.size() * sizeof(int64_t));
        return out;
    }
};

Tensor describe(const char *name, const Ort::TypeInfo &type) {
    const auto info = type.GetTensorTypeAndShapeInfo();
    Tensor tensor{name, info.GetShape()};
    if (info.GetElementType() != ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT16) throw std::runtime_error(tensor.name + " 이 FP16 이 아니다");
    if (tensor.shape.size() > MG_NPU_MAX_RANK) throw std::runtime_error(tensor.name + " 의 차원이 너무 많다");
    for (int64_t size : tensor.shape) {
        if (size <= 0) throw std::runtime_error(tensor.name + " 의 shape 이 고정돼 있지 않다");
    }
    return tensor;
}

// 파일을 처음부터 끝까지 읽으면서 읽은 만큼 페이지 캐시에서 내보낸다.
void read_uncached(const std::string &path, char *into, size_t size) {
    constexpr size_t kChunk = 8 << 20;
    const int file = open(path.c_str(), O_RDONLY | O_CLOEXEC);
    if (file < 0) throw std::runtime_error(path + " 을 열지 못했다");
    size_t done = 0;
    while (done < size) {
        const ssize_t got = read(file, into + done, std::min(kChunk, size - done));
        if (got <= 0) break;
        posix_fadvise(file, static_cast<off_t>(done), got, POSIX_FADV_DONTNEED);
        done += static_cast<size_t>(got);
    }
    close(file);
    if (done != size) throw std::runtime_error(path + " 을 끝까지 읽지 못했다");
}

// 문맥 바이너리는 한 번 읽어 가속기 메모리로 옮기면 다시 볼 일이 없다. 실행기가 스스로 읽게 두면 같은 내용이 읽는 버퍼, 가속기
// 메모리, 페이지 캐시에 세 벌 생겨 뒤에 있는 앱이 밀려나므로 우리가 읽어 넘긴다. state 는 그래프가 있는 폴더다.
OrtStatus *ORT_API_CALL read_context(void *state, const char *name, OrtAllocator *allocator, void **buffer, size_t *size) noexcept {
    *buffer = nullptr;
    try {
        const std::string path = name[0] == '/' ? name : *static_cast<const std::string *>(state) + name;
        struct stat info {};
        if (stat(path.c_str(), &info) != 0) throw std::runtime_error(path + " 이 없다");
        *size = static_cast<size_t>(info.st_size);
        *buffer = allocator->Alloc(allocator, *size);
        if (*buffer == nullptr) throw std::runtime_error("읽을 메모리가 없다");
        read_uncached(path, static_cast<char *>(*buffer), *size);
        return nullptr;
    } catch (const std::exception &error) {
        if (*buffer != nullptr) allocator->Free(allocator, *buffer);
        *buffer = nullptr;
        return Ort::GetApi().CreateStatus(ORT_FAIL, error.what());
    }
}

}  // namespace

std::string &mg::last_error() {
    thread_local std::string text;
    return text;
}

struct mg_npu {
    std::string library_dir;
    Ort::Env env{ORT_LOGGING_LEVEL_WARNING, "malgyeol-npu"};
    std::vector<Ort::ConstEpDevice> device;
};

struct mg_npu_graph {
    Ort::Session session{nullptr};
    std::vector<Tensor> inputs, outputs;
    mg_npu_placement placement{};
};

const char *mg_npu_last_error(void) { return mg::last_error().c_str(); }

mg_npu *mg_npu_open(const char *library_dir) {
    return guarded(
        [&] {
            // 우리가 싣는 ONNX Runtime 에는 원격 측정이 없다(scripts/npu/build_onnxruntime.sh). 공식 배포본으로 바꿔 넣는
            // 실수를 해도 사용 기록이 나가지 않게, 처음 부르기 전에 끈다.
            setenv("ORT_DISABLE_TELEMETRY", "1", 1);
            // cDSP 는 이 경로에서 Skel 을 찾는다. 첫 DSP 호출보다 앞서야 한다.
            setenv("ADSP_LIBRARY_PATH", library_dir, 1);
            auto npu = std::make_unique<mg_npu>();
            npu->library_dir = library_dir;
            npu->env.RegisterExecutionProviderLibrary(kProvider, npu->library_dir + "/libonnxruntime_providers_qnn.so");
            for (Ort::ConstEpDevice device : npu->env.GetEpDevices()) {
                if (std::strcmp(device.EpName(), kProvider) == 0 && npu->device.empty()) npu->device.push_back(device);
            }
            if (npu->device.empty()) throw std::runtime_error("QNN 장치가 없다");
            return npu.release();
        },
        nullptr);
}

void mg_npu_close(mg_npu *npu) { delete npu; }

mg_npu_graph *mg_npu_load(mg_npu *npu, const char *path, const char *options) {
    return guarded(
        [&] {
            Ort::KeyValuePairs provider;
            provider.Add("backend_path", (npu->library_dir + "/libQnnHtp.so").c_str());
            std::istringstream lines(options ? options : "");
            for (std::string line; std::getline(lines, line);) {
                const size_t equals = line.find('=');
                if (equals == std::string::npos) continue;
                provider.Add(line.substr(0, equals).c_str(), line.substr(equals + 1).c_str());
            }
            Ort::SessionOptions session;
            session.AddConfigEntry(kOrtSessionOptionsDisableCPUEPFallback, "1");
            session.AddConfigEntry(kOrtSessionOptionsRecordEpGraphAssignmentInfo, "1");
            session.AppendExecutionProvider_V2(npu->env, npu->device, provider);

            const std::string graph_path = path;
            std::string folder = graph_path.substr(0, graph_path.rfind('/') + 1);
            Ort::ThrowOnError(Ort::Experimental::Get_OrtApi_SessionOptions_SetEpContextDataReadFunc_SinceV28_FnOrThrow(&Ort::GetApi())(
                session, read_context, &folder));

            auto graph = std::make_unique<mg_npu_graph>();
            graph->session = Ort::Session(npu->env, path, session);
            for (const Ort::ConstEpAssignedSubgraph &part : graph->session.GetEpGraphAssignmentInfo()) {
                const bool on_npu = part.GetEpName() == kProvider;
                (on_npu ? graph->placement.nodes_npu : graph->placement.nodes_cpu) += static_cast<int64_t>(part.GetNodes().size());
            }
            Ort::AllocatorWithDefaultOptions allocator;
            for (size_t i = 0; i < graph->session.GetInputCount(); ++i) {
                graph->inputs.push_back(
                    describe(graph->session.GetInputNameAllocated(i, allocator).get(), graph->session.GetInputTypeInfo(i)));
            }
            for (size_t i = 0; i < graph->session.GetOutputCount(); ++i) {
                graph->outputs.push_back(
                    describe(graph->session.GetOutputNameAllocated(i, allocator).get(), graph->session.GetOutputTypeInfo(i)));
            }
            return graph.release();
        },
        nullptr);
}

void mg_npu_unload(mg_npu_graph *graph) { delete graph; }

mg_npu_placement mg_npu_get_placement(const mg_npu_graph *graph) { return graph->placement; }

size_t mg_npu_input_count(const mg_npu_graph *graph) { return graph->inputs.size(); }
size_t mg_npu_output_count(const mg_npu_graph *graph) { return graph->outputs.size(); }
mg_npu_tensor mg_npu_input(const mg_npu_graph *graph, size_t index) { return graph->inputs[index].describe(); }
mg_npu_tensor mg_npu_output(const mg_npu_graph *graph, size_t index) { return graph->outputs[index].describe(); }

int mg_npu_run(mg_npu_graph *graph, const void *const *inputs, void *const *outputs) {
    return guarded(
        [&] {
            const auto memory = Ort::MemoryInfo::CreateCpu(OrtDeviceAllocator, OrtMemTypeDefault);
            const auto wrap = [&](const std::vector<Tensor> &tensors, void *const *buffers, std::vector<const char *> &names,
                                  std::vector<Ort::Value> &values) {
                for (size_t i = 0; i < tensors.size(); ++i) {
                    names.push_back(tensors[i].name.c_str());
                    values.push_back(Ort::Value::CreateTensor(memory, static_cast<Ort::Float16_t *>(buffers[i]), tensors[i].count(),
                                                              tensors[i].shape.data(), tensors[i].shape.size()));
                }
            };
            std::vector<const char *> input_names, output_names;
            std::vector<Ort::Value> input_values, output_values;
            // ORT 는 입력을 고치지 않지만 받는 모양이 const 가 아니다.
            wrap(graph->inputs, const_cast<void *const *>(inputs), input_names, input_values);
            wrap(graph->outputs, outputs, output_names, output_values);
            graph->session.Run(Ort::RunOptions{nullptr}, input_names.data(), input_values.data(), input_values.size(),
                               output_names.data(), output_values.data(), output_values.size());
            return 0;
        },
        1);
}
