// encoder 가 이 기기에서 맞는 답을 내는지 본다. 칩마다 재 볼 수 없으므로 앱이 처음 쓸 때 부른다.
//
// 시험 입력 하나를 돌려, 함께 든 공식 encoder(FP32)의 출력과 걸음마다 견준다. 입력과 답, 한도는 모두 reference 안에 있다
// (reference/npu/make_check.py 가 만든다). mg_asr_encoder 만 알므로 어느 회사의 NPU 든 그 꼴을 채우면 쓸 수 있다.
#ifndef MALGYEOL_NPU_CHECK_H
#define MALGYEOL_NPU_CHECK_H

#include <stddef.h>

#include "malgyeol_asr.h"
#include "malgyeol_npu.h"

#ifdef __cplusplus
extern "C" {
#endif

typedef enum mg_npu_check_result {
    MG_NPU_CHECK_RIGHT = 0,
    MG_NPU_CHECK_WRONG = 1,  // 끝까지 돌았지만 답이 한도를 벗어났거나 수가 아닌 값(NaN, Inf)이 있다. 다시 해도 같다
    MG_NPU_CHECK_FAILED = 2  // 돌리지 못해 답을 보지 못했다
} mg_npu_check_result;

// detail 에는 늘 글이 남는다(UTF-8). 돌았으면 출력마다의 오차와 한도, 못 돌렸으면 그 까닭이다.
MG_NPU_API mg_npu_check_result mg_npu_check(const mg_asr_encoder *encoder, const void *reference, size_t reference_bytes, char *detail, size_t detail_bytes);

#ifdef __cplusplus
}
#endif
#endif
