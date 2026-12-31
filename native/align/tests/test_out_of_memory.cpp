// 끝내다가 메모리가 모자라면 까닭을 알리고, 그 세션이 틀린 결과로 이어지지 않게 막는다.
#include <cstdlib>
#include <new>

#include "scenario.h"

namespace {
bool refuse = false;
}

void* operator new(std::size_t size) {
    void* p = refuse ? nullptr : std::malloc(size);
    if (p == nullptr) throw std::bad_alloc();
    return p;
}
void operator delete(void* p) noexcept { std::free(p); }
void operator delete(void* p, std::size_t) noexcept { std::free(p); }

int main() {
    mg_align_config config;
    mg_align_default_config(&config);
    const mg_align_word words[] = {{"하나", 0, 500}, {"둘", 5000, 5500}};
    const std::vector<float> probs(static_cast<size_t>(100 * config.n_speakers), 0.9f);
    mg_align_session* session = nullptr;
    CHECK(mg_align_open(&config, words, 2, &session) == MG_ALIGN_OK);
    CHECK(mg_align_push_frames(session, 0, probs.data(), 100) == MG_ALIGN_OK);

    mg_align_result* result = nullptr;
    refuse = true;
    const mg_align_status failed = mg_align_finish(session, &result);
    refuse = false;
    CHECK(failed == MG_ALIGN_OUT_OF_MEMORY && result == nullptr);
    CHECK(mg_align_push_frames(session, 100, probs.data(), 100) == MG_ALIGN_FINISHED);
    CHECK(mg_align_finish(session, &result) == MG_ALIGN_FINISHED && result == nullptr);
    mg_align_close(session);
    return 0;
}
