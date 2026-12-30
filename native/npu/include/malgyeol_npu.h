// Hexagon NPU(QNN HTP)에서 고정 shape 그래프를 돌리는 작은 C ABI.
//
// 그래프는 미리 만든 문맥 바이너리(EPContext ONNX)다. CPU 로 넘어가는 것을 금지하므로 NPU 가 못 도는 그래프는
// 여는 단계에서 실패한다. 텐서는 모두 FP16, 행 우선이다.
#ifndef MALGYEOL_NPU_H
#define MALGYEOL_NPU_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define MG_NPU_API __attribute__((visibility("default")))
#define MG_NPU_MAX_RANK 4

typedef struct mg_npu mg_npu;
typedef struct mg_npu_graph mg_npu_graph;

typedef struct mg_npu_tensor {
    const char *name;  // 그래프가 살아 있는 동안 유효하다
    int64_t shape[MG_NPU_MAX_RANK];
    int32_t rank;
    size_t bytes;
} mg_npu_tensor;

// 그래프의 연산이 실제로 놓인 자리. 문맥 바이너리는 하나가 연산 하나로 세어진다.
typedef struct mg_npu_placement {
    int64_t nodes_npu;
    int64_t nodes_cpu;
} mg_npu_placement;

// 실패하면 NULL 이고 mg_npu_last_error 가 까닭을 말한다(스레드마다 따로).
MG_NPU_API const char *mg_npu_last_error(void);

// library_dir: libQnnHtp.so, 칩의 HTP 판에 맞는 libQnnHtpV*Stub.so 와 libQnnHtpV*Skel.so, libonnxruntime_providers_qnn.so 가 있는 폴더.
// 프로세스에 하나만 만든다(DSP 가 Skel 을 찾는 환경 변수를 정한다).
MG_NPU_API mg_npu *mg_npu_open(const char *library_dir);
MG_NPU_API void mg_npu_close(mg_npu *npu);

// options 는 QNN EP 옵션을 「이름=값」으로 적어 줄바꿈으로 이은 것. NULL 이면 기본값이다.
MG_NPU_API mg_npu_graph *mg_npu_load(mg_npu *npu, const char *path, const char *options);
MG_NPU_API void mg_npu_unload(mg_npu_graph *graph);

MG_NPU_API mg_npu_placement mg_npu_get_placement(const mg_npu_graph *graph);

MG_NPU_API size_t mg_npu_input_count(const mg_npu_graph *graph);
MG_NPU_API size_t mg_npu_output_count(const mg_npu_graph *graph);
MG_NPU_API mg_npu_tensor mg_npu_input(const mg_npu_graph *graph, size_t index);
MG_NPU_API mg_npu_tensor mg_npu_output(const mg_npu_graph *graph, size_t index);

// 버퍼의 순서와 크기는 위 함수가 말하는 것과 같아야 한다. 0 이면 성공.
MG_NPU_API int mg_npu_run(mg_npu_graph *graph, const void *const *inputs, void *const *outputs);

#ifdef __cplusplus
}
#endif
#endif
