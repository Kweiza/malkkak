// 실제 모델로 도는 시험이 함께 쓰는 환경변수.
//   MG_ASR_TEST_MODEL    GGUF 경로 (없으면 건너뜀)
//   MG_ASR_TEST_WAV      말이 든 16 kHz WAV, 20초 이상
//   MG_ASR_TEST_BACKEND  cpu(기본) | metal | vulkan
//   MG_ASR_TEST_THREADS  CPU 스레드 수. 기본 0(런타임이 정함). 바쁜 컴퓨터에서는 줄여야 빨리 끝난다
#pragma once

#include "malgyeol_asr.h"

#include <cstdio>
#include <cstdlib>
#include <cstring>

constexpr int kTestSkipped = 77;

struct TestEnv {
    const char *   model;
    const char *   wav;
    mg_asr_backend backend;
    int            threads;
    bool           ready;
};

// 녹음을 다른 변수로 받는 시험은 그 이름을 준다.
inline TestEnv test_env(const char * wav_variable = "MG_ASR_TEST_WAV") {
    TestEnv      env  = { std::getenv("MG_ASR_TEST_MODEL"), std::getenv(wav_variable), MG_ASR_BACKEND_CPU, 0, false };
    const char * name = std::getenv("MG_ASR_TEST_BACKEND");
    if (name != nullptr && std::strcmp(name, "metal") == 0) {
        env.backend = MG_ASR_BACKEND_METAL;
    } else if (name != nullptr && std::strcmp(name, "vulkan") == 0) {
        env.backend = MG_ASR_BACKEND_VULKAN;
    }
    if (const char * threads = std::getenv("MG_ASR_TEST_THREADS")) {
        env.threads = std::atoi(threads);
    }
    env.ready = env.model != nullptr && env.wav != nullptr;
    if (!env.ready) {
        std::printf("MG_ASR_TEST_MODEL, %s 가 없어 건너뛴다\n", wav_variable);
    }
    return env;
}
