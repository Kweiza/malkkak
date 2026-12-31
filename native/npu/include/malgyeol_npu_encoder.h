// 전사 엔진(native/asr)의 encoder 를 Hexagon NPU 에서 돌린다. 엔진의 mg_asr_open_with_encoder 에 넘길 것을 만든다.
//
//   mg_npu_encoder_options options = {library_dir, model_dir, NULL, 0};
//   mg_npu_encoder *npu = mg_npu_encoder_open(&options);            // 실패하면 NULL, 까닭은 mg_npu_last_error()
//   mg_asr_encoder encoder = mg_npu_encoder_for_asr(npu);
//   mg_asr_open_with_encoder(gguf, &encoder, 0, &engine);
//   ... 전사 ...
//   mg_asr_close(engine);
//   mg_npu_encoder_close(npu);                                      // 엔진을 닫은 뒤에
//
// 조각들을 하나씩 올렸다 내리므로 가속기 메모리는 조각 하나(약 0.3 GB)만 쓴다. 돌고 있지 않을 때는 올려 둔 것이 없다.
// 여는 단계는 장치와 파일이 있는지만 본다. 문맥 바이너리가 이 기기에 안 맞거나 깨졌으면 첫 묶음에서 실패한다.
#ifndef MALGYEOL_NPU_ENCODER_H
#define MALGYEOL_NPU_ENCODER_H

#include "malgyeol_asr.h"
#include "malgyeol_npu.h"

#ifdef __cplusplus
extern "C" {
#endif

typedef struct mg_npu_encoder mg_npu_encoder;

typedef struct mg_npu_encoder_options {
    const char *library_dir;       // mg_npu_open 과 같다
    const char *model_dir;         // part0_ctx.onnx, part0_ctx_qnn.bin, part1_ctx.onnx ... 이 있는 폴더
    const char *provider_options;  // mg_npu_load 와 같다. NULL 이면 기본값(전원 모드 balanced)
    int32_t batch;                 // 한 번 갈아 끼우며 돌리는 음성 조각 수의 한도. 0 이면 기본값
} mg_npu_encoder_options;

// 프로세스에 하나만 만든다(mg_npu_open 과 같다).
MG_NPU_API mg_npu_encoder *mg_npu_encoder_open(const mg_npu_encoder_options *options);
MG_NPU_API void mg_npu_encoder_close(mg_npu_encoder *encoder);

MG_NPU_API mg_asr_encoder mg_npu_encoder_for_asr(mg_npu_encoder *encoder);

#ifdef __cplusplus
}
#endif
#endif
