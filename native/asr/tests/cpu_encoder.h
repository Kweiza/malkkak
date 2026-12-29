// 시험에서 NPU 를 대신하는 밖의 encoder. 같은 GGUF 를 따로 열어 encoder 만 CPU 에서 돌리므로
// float32 로 넘기면 모델의 encoder 를 쓴 엔진과 결과가 비트까지 같아야 한다.
#pragma once

#include "malgyeol_asr.h"

#include <array>
#include <map>
#include <memory>
#include <vector>

class CpuEncoder {
  public:
    CpuEncoder(const char * model_path, int threads);
    ~CpuEncoder();

    // 마지막 출력, 블록 8, 블록 24. 같은 mel 은 다시 계산하지 않는다.
    using Outputs = std::array<std::vector<float>, 3>;
    const Outputs & run(const mg_asr_encoder_piece & piece);
    // run 의 값을 조각에 적는다.
    void fill(const mg_asr_encoder_piece & piece, bool half);

  private:
    struct Model;
    std::unique_ptr<Model>               model_;
    std::map<std::vector<float>, Outputs> done_;
};
