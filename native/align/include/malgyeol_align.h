/* 말깍 화자 배정 C ABI.
 *
 * 전사 엔진의 단어 시각과 화자 분리 엔진의 프레임별 확률을 합쳐, 단어마다 화자를 정하고
 * 같은 사람이 이어 말한 단어를 발화로 묶는다. 모델도 외부 라이브러리도 쓰지 않는다.
 *
 *   mg_align_config config;
 *   mg_align_default_config(&config);              // 화자 8, 프레임 10 ms
 *   mg_align_session* session = NULL;
 *   mg_align_open(&config, words, n_words, &session);
 *   while (확률이 남았다)
 *       mg_align_push_frames(session, first_frame, probs, n_frames);
 *   mg_align_result* result = NULL;
 *   mg_align_finish(session, &result);
 *   mg_align_close(session);
 *   ... mg_align_result_word(result, i), mg_align_result_utterance(result, i) ...
 *   mg_align_result_free(result);
 *
 * 단어는 처음에 모두 주고 확률은 앞에서부터 조각으로 준다. 단어 둘레의 확률만 잠깐 들고 있으므로
 * 메모리는 녹음 길이가 아니라 단어 수에만 비례한다. 조각 크기는 결과에 영향이 없다.
 *
 * 단어를 바꾸거나 복제하지 않는다. 결과의 i 번째 단어는 넣은 i 번째 단어이고 글은 돌려주지 않는다.
 * 화자 번호는 화자 분리 엔진의 번호 그대로다.
 *
 * 세션 하나는 한 스레드에서 쓴다. 결과는 만들어진 뒤 바뀌지 않으므로 여러 스레드에서 읽어도 된다.
 * 예외는 이 경계를 넘지 않는다.
 */
#ifndef MALGYEOL_ALIGN_H
#define MALGYEOL_ALIGN_H

#include <stddef.h>
#include <stdint.h>

#if defined(_WIN32)
#define MG_ALIGN_API
#else
#define MG_ALIGN_API __attribute__((visibility("default")))
#endif

#ifdef __cplusplus
extern "C" {
#endif

typedef struct mg_align_session mg_align_session;
typedef struct mg_align_result mg_align_result;

typedef enum mg_align_status {
    MG_ALIGN_OK = 0,
    MG_ALIGN_INVALID_ARGUMENT = 1,
    MG_ALIGN_NOT_CONTIGUOUS = 2, /* 확률 조각이 앞 조각에 이어지지 않는다. 받지 않았으니 맞는 조각을 다시 넣는다 */
    MG_ALIGN_FINISHED = 3,       /* 이미 mg_align_finish 를 불렀다(실패했더라도) */
    MG_ALIGN_OUT_OF_MEMORY = 4,
    MG_ALIGN_INTERNAL_ERROR = 5
} mg_align_status;

/* 화자를 정할 근거가 없는 단어의 화자 번호. */
#define MG_ALIGN_SPEAKER_UNKNOWN (-1)

/* 전사 엔진의 단어 하나. 시각은 녹음 처음부터 잰 값이다.
 * 길이가 0 이거나 끝이 뒤따르는 무음까지 늘어나 있어도 된다. */
typedef struct mg_align_word {
    const char* text; /* UTF-8. 문장이 끝났는지, 짧은 응답인지 볼 때만 쓴다. NULL 이면 빈 글로 본다 */
    int64_t start_ms;
    int64_t end_ms;
} mg_align_word;

/* 값의 근거는 docs/ATTRIBUTION_ACCURACY.md 에 있다. */
typedef struct mg_align_config {
    int32_t n_speakers; /* 확률 한 프레임의 화자 수. 2~64 */
    int32_t frame_us;   /* 프레임 간격(마이크로초) */

    float active_probability;    /* 이 값을 넘으면 그 화자가 말하는 프레임으로 본다 */
    int32_t silence_break_ms;    /* 단어 안에서 말이 이만큼 끊기면 단어는 거기서 끝난 것으로 본다 */
    float activity_floor;        /* 화자마다 평균 확률에 더하는 값. 클수록 화자 분리를 덜 믿는다 */
    float switch_cost;           /* 문장 가운데서 화자가 바뀔 때 치르는 값(로그 확률). 문장이 끝난 뒤에는 0,
                                  * 짧은 응답의 앞뒤에서는 절반이다. 0~20 */
    float reply_focus;           /* 짧은 응답(네, 응, yeah)에서 앞뒤로도 이어 말하던 사람의 몫을 줄이는 정도. 0~1 */
    int32_t context_ms;          /* 말이 이만큼 비면 앞뒤 단어의 화자를 근거로 삼는 힘이 1/e 로 준다 */
    float uncertain_below;       /* 확신 정도가 이보다 낮으면 불확실로 둔다 */
    float overlap_share;         /* 단어의 이만큼보다 오래 둘 이상이 말하면 겹친 단어로 표시한다 */
    int32_t utterance_gap_ms;    /* 같은 화자라도 이만큼 쉬면 발화를 나눈다 */
} mg_align_config;

typedef struct mg_align_word_speaker {
    int32_t speaker;       /* 0 ~ n_speakers-1, 또는 MG_ALIGN_SPEAKER_UNKNOWN */
    float confidence;      /* 0~1. 앞뒤 단어까지 본 이 화자의 확률. 모르면 0 */
    int32_t uncertain;     /* 0 또는 1. 근거가 약하다. speaker 는 가장 그럴듯한 쪽일 뿐이다 */
    int32_t overlapped;    /* 0 또는 1. 이 단어 동안 둘 이상이 함께 말한다 */
    int32_t other_speaker; /* 겹쳤을 때 함께 말한 사람. 아니면 MG_ALIGN_SPEAKER_UNKNOWN */
} mg_align_word_speaker;

/* 한 사람이 이어 말한 단어 묶음. 단어 [first_word, first_word + word_count) 이고, 모든 단어가 정확히
 * 한 발화에 들어간다. */
typedef struct mg_align_utterance {
    int32_t speaker;
    int32_t first_word;
    int32_t word_count;
    int32_t uncertain_words;
    int32_t overlapped_words;
    int64_t start_ms;
    int64_t end_ms; /* 단어의 끝이 무음까지 늘어나 있으면 말이 끝난 자리로 당긴 값 */
} mg_align_utterance;

MG_ALIGN_API const char* mg_align_status_name(mg_align_status status);

/* Nemotron 3 Diarization 의 확률(화자 8, 10 ms)에 맞춘 값. */
MG_ALIGN_API void mg_align_default_config(mg_align_config* out);

/* 단어는 복사한다. n_words 가 0 이어도 된다. 실패하면 *out 은 NULL 이다. */
MG_ALIGN_API mg_align_status mg_align_open(const mg_align_config* config,
                                           const mg_align_word* words, size_t n_words,
                                           mg_align_session** out);
MG_ALIGN_API void mg_align_close(mg_align_session* session);

/* probs 는 n_frames * n_speakers 개 float(프레임 우선, 0~1). first_frame 은 녹음 처음부터 센 번호이고
 * 앞 조각의 끝과 같아야 한다. mg_diar_read_frames 가 주는 값을 그대로 넣으면 된다. */
MG_ALIGN_API mg_align_status mg_align_push_frames(mg_align_session* session, int64_t first_frame,
                                                  const float* probs, size_t n_frames);
/* 지금까지 받은 프레임 수. 다음 조각의 first_frame 이다. */
MG_ALIGN_API int64_t mg_align_frames_accepted(const mg_align_session* session);

/* 확률을 다 넣은 뒤 한 번 부른다. 확률이 단어보다 먼저 끝나면 남은 단어는 근거가 없는 것으로 본다.
 * 실패하면 *out 은 NULL 이고 그 세션은 더 쓸 수 없다. 새로 열어 처음부터 넣는다. */
MG_ALIGN_API mg_align_status mg_align_finish(mg_align_session* session, mg_align_result** out);

/* 범위를 벗어나면 NULL 이다. 포인터는 결과를 놓을 때까지 유효하다. */
MG_ALIGN_API size_t mg_align_result_word_count(const mg_align_result* result);
MG_ALIGN_API const mg_align_word_speaker* mg_align_result_word(const mg_align_result* result,
                                                               size_t index);
MG_ALIGN_API size_t mg_align_result_utterance_count(const mg_align_result* result);
MG_ALIGN_API const mg_align_utterance* mg_align_result_utterance(const mg_align_result* result,
                                                                 size_t index);
MG_ALIGN_API void mg_align_result_free(mg_align_result* result);

#ifdef __cplusplus
}
#endif

#endif /* MALGYEOL_ALIGN_H */
