/* 헤더가 C 로도 읽히고, 잘못 부르면 결과를 만들지 않고 까닭을 알려 준다. */
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "malgyeol_align.h"

#define CHECK(condition)                                                                \
    do {                                                                                \
        if (!(condition)) {                                                             \
            fprintf(stderr, "%s:%d: CHECK(%s)\n", __FILE__, __LINE__, #condition);      \
            exit(1);                                                                    \
        }                                                                               \
    } while (0)

static mg_align_status open_with(mg_align_config config, mg_align_word word) {
    mg_align_session* session = (mg_align_session*)1;
    const mg_align_status status = mg_align_open(&config, &word, 1, &session);
    CHECK((status == MG_ALIGN_OK) == (session != NULL));
    mg_align_close(session);
    return status;
}

int main(void) {
    mg_align_config config;
    mg_align_default_config(&config);
    const mg_align_word word = {"네", 100, 300};
    CHECK(open_with(config, word) == MG_ALIGN_OK);

    mg_align_config bad = config;
    bad.n_speakers = 1;
    CHECK(open_with(bad, word) == MG_ALIGN_INVALID_ARGUMENT);
    bad = config;
    bad.frame_us = 0;
    CHECK(open_with(bad, word) == MG_ALIGN_INVALID_ARGUMENT);
    bad = config;
    bad.switch_cost = NAN;
    CHECK(open_with(bad, word) == MG_ALIGN_INVALID_ARGUMENT);
    bad.switch_cost = 20.5f;
    CHECK(open_with(bad, word) == MG_ALIGN_INVALID_ARGUMENT);
    CHECK(open_with(config, (mg_align_word){"네", 300, 100}) == MG_ALIGN_INVALID_ARGUMENT);
    CHECK(open_with(config, (mg_align_word){"네", -1, 100}) == MG_ALIGN_INVALID_ARGUMENT);
    CHECK(open_with(config, (mg_align_word){"네", 0, INT64_MAX}) == MG_ALIGN_INVALID_ARGUMENT);
    CHECK(open_with(config, (mg_align_word){NULL, 100, 300}) == MG_ALIGN_OK);

    mg_align_session* session = NULL;
    CHECK(mg_align_open(NULL, &word, 1, &session) == MG_ALIGN_INVALID_ARGUMENT);
    CHECK(mg_align_open(&config, NULL, 1, &session) == MG_ALIGN_INVALID_ARGUMENT);
    CHECK(mg_align_open(&config, &word, 1, NULL) == MG_ALIGN_INVALID_ARGUMENT);
    CHECK(mg_align_open(&config, &word, 1, &session) == MG_ALIGN_OK);

    float probs[40 * 8];
    for (size_t i = 0; i < 40 * 8; ++i) probs[i] = i % 8 == 6 ? 0.9f : 0.0f;
    CHECK(mg_align_push_frames(session, 5, probs, 40) == MG_ALIGN_NOT_CONTIGUOUS);
    CHECK(mg_align_push_frames(session, 0, NULL, 40) == MG_ALIGN_INVALID_ARGUMENT);
    probs[3] = NAN;
    CHECK(mg_align_push_frames(session, 0, probs, 40) == MG_ALIGN_INVALID_ARGUMENT);
    probs[3] = 1.5f;
    CHECK(mg_align_push_frames(session, 0, probs, 40) == MG_ALIGN_INVALID_ARGUMENT);
    CHECK(mg_align_frames_accepted(session) == 0);
    probs[3] = 0.0f;
    CHECK(mg_align_push_frames(session, 0, probs, 25) == MG_ALIGN_OK);
    CHECK(mg_align_push_frames(session, 25, probs, 0) == MG_ALIGN_OK);
    CHECK(mg_align_push_frames(session, 25, probs, 15) == MG_ALIGN_OK);
    CHECK(mg_align_frames_accepted(session) == 40);

    mg_align_result* result = NULL;
    CHECK(mg_align_finish(session, NULL) == MG_ALIGN_INVALID_ARGUMENT);
    CHECK(mg_align_finish(session, &result) == MG_ALIGN_OK);
    CHECK(mg_align_push_frames(session, 40, probs, 1) == MG_ALIGN_FINISHED);
    mg_align_result* second = NULL;
    CHECK(mg_align_finish(session, &second) == MG_ALIGN_FINISHED && second == NULL);
    mg_align_close(session);

    CHECK(mg_align_result_word_count(result) == 1 && mg_align_result_utterance_count(result) == 1);
    CHECK(mg_align_result_word(result, 0)->speaker == 6);
    CHECK(mg_align_result_utterance(result, 0)->speaker == 6);
    CHECK(mg_align_result_word(result, 1) == NULL && mg_align_result_utterance(result, 1) == NULL);
    mg_align_result_free(result);
    mg_align_result_free(NULL);
    mg_align_close(NULL);
    CHECK(strcmp(mg_align_status_name(MG_ALIGN_OK), "ok") == 0);
    return 0;
}
