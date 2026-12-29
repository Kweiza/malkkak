// 실제 모델로 도는 시험이 함께 쓰는 환경변수.
//   MG_ASR_TEST_MODEL    GGUF 경로 (없으면 건너뜀)
//   MG_ASR_TEST_WAV      말이 든 16 kHz WAV, 20초 이상
//   MG_ASR_TEST_BACKEND  cpu(기본) | metal | vulkan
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
    bool           ready;
};

inline TestEnv test_env() {
    TestEnv      env  = { std::getenv("MG_ASR_TEST_MODEL"), std::getenv("MG_ASR_TEST_WAV"), MG_ASR_BACKEND_CPU, false };
    const char * name = std::getenv("MG_ASR_TEST_BACKEND");
    if (name != nullptr && std::strcmp(name, "metal") == 0) {
        env.backend = MG_ASR_BACKEND_METAL;
    } else if (name != nullptr && std::strcmp(name, "vulkan") == 0) {
        env.backend = MG_ASR_BACKEND_VULKAN;
    }
    env.ready = env.model != nullptr && env.wav != nullptr;
    if (!env.ready) {
        std::puts("MG_ASR_TEST_MODEL, MG_ASR_TEST_WAV 가 없어 건너뛴다");
    }
    return env;
}
