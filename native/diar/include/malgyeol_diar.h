/* 말깍 화자 분리 엔진 C ABI.
 *
 * 모델 하나(mg_diar_model)를 여러 세션(mg_diar_session)이 나눠 쓴다. 세션은 녹음 하나의 상태다.
 * speaker cache 와 FIFO 를 조각 사이에 이어 가므로 화자 번호는 녹음 내내 같은 사람을 가리킨다.
 *
 * 한 세션의 함수는 한 스레드에서 차례로 부른다. mg_diar_cancel 만 다른 스레드에서 불러도 된다.
 * 모델은 거기서 연 세션보다 오래 살아 있어야 한다. 예외는 이 경계를 넘지 않는다.
 *
 * MG_DIAR_OUT_OF_MEMORY 나 MG_DIAR_INTERNAL_ERROR 가 난 세션은 이어 쓸 수 없다(확률 꺼내기만 된다).
 * 저장해 둔 상태를 mg_diar_state_load 로 되살리면 다시 쓸 수 있다.
 * 모델 파일의 내용이 깨졌는지는 보지 않으니, 앱이 설치할 때 SHA-256 을 확인한다.
 */
#ifndef MALGYEOL_DIAR_H
#define MALGYEOL_DIAR_H

#include <stddef.h>
#include <stdint.h>

#if defined(_WIN32)
#define MG_DIAR_API
#else
#define MG_DIAR_API __attribute__((visibility("default")))
#endif

#ifdef __cplusplus
extern "C" {
#endif

typedef struct mg_diar_model mg_diar_model;
typedef struct mg_diar_session mg_diar_session;

typedef enum mg_diar_status {
    MG_DIAR_OK = 0,
    MG_DIAR_INVALID_ARGUMENT = 1,
    MG_DIAR_IO_ERROR = 2,       /* 모델 파일을 못 읽거나 형식이 다르다 */
    MG_DIAR_CANCELLED = 3,      /* 취소됨. 상태는 마지막으로 끝난 조각 그대로다 */
    MG_DIAR_FINISHED = 4,       /* flush 뒤에 PCM 을 더 넣었다 */
    MG_DIAR_BAD_STATE = 5,      /* 저장된 상태가 깨졌거나 모델 · 설정이 다르다 */
    MG_DIAR_BUFFER_TOO_SMALL = 6,
    MG_DIAR_OUT_OF_MEMORY = 7,
    MG_DIAR_INTERNAL_ERROR = 8
} mg_diar_status;

/* 모델 카드의 스트리밍 설정표. 다른 변환 모델의 값은 넣지 않는다. */
typedef enum mg_diar_preset {
    MG_DIAR_PRESET_OFFLINE = 0,           /* 입력 버퍼 30.4 초. 정확도 우선 기본값 */
    MG_DIAR_PRESET_LOW_LATENCY = 1,       /* 1.04 초 */
    MG_DIAR_PRESET_VERY_LOW_LATENCY = 2,  /* 0.64 초 */
    MG_DIAR_PRESET_ULTRA_LOW_LATENCY = 3  /* 0.32 초 */
} mg_diar_preset;

/* 단위는 모두 인코더 프레임(80 ms). */
typedef struct mg_diar_config {
    int32_t speaker_cache_frames;
    int32_t fifo_frames;
    int32_t chunk_frames;
    int32_t right_context_frames;
    int32_t cache_update_period;
    int32_t n_threads;  /* 0 이하면 4, 많아야 64 */
} mg_diar_config;

typedef struct mg_diar_model_info {
    int32_t sample_rate;         /* 16000 */
    int32_t n_speakers;          /* 8 */
    int32_t samples_per_frame;   /* 확률 한 프레임의 PCM 표본 수. 160 (10 ms) */
    char source_revision[64];    /* 공식 저장소 revision */
    char weight_type[16];        /* bf16(계산은 FP32), f32, q8_0 */
} mg_diar_model_info;

MG_DIAR_API const char* mg_diar_status_name(mg_diar_status status);
/* 이 스레드에서 마지막으로 난 오류의 설명. 다음 호출 전까지 유효하다. */
MG_DIAR_API const char* mg_diar_last_error(void);

MG_DIAR_API mg_diar_status mg_diar_model_open(const char* gguf_path, mg_diar_model** out);
MG_DIAR_API void mg_diar_model_close(mg_diar_model* model);
MG_DIAR_API mg_diar_status mg_diar_model_get_info(const mg_diar_model* model,
                                                  mg_diar_model_info* out);

MG_DIAR_API mg_diar_status mg_diar_preset_config(mg_diar_preset preset, mg_diar_config* out);
MG_DIAR_API mg_diar_status mg_diar_session_open(const mg_diar_model* model,
                                                const mg_diar_config* config,
                                                mg_diar_session** out);
MG_DIAR_API void mg_diar_session_close(mg_diar_session* session);

/* 16 kHz mono PCM 을 밀어 넣는다. 조각 크기는 자유이고 결과는 조각 크기와 무관하다.
 * 추론할 만큼 모이면 이 호출 안에서 추론한다. consumed(NULL 가능)는 받아들인 표본 수다.
 * 취소되면 consumed 뒤부터 다시 넣어 이어 갈 수 있다. */
MG_DIAR_API mg_diar_status mg_diar_push_f32(mg_diar_session* session, const float* pcm,
                                            size_t n_samples, size_t* consumed);
MG_DIAR_API mg_diar_status mg_diar_push_i16(mg_diar_session* session, const int16_t* pcm,
                                            size_t n_samples, size_t* consumed);
/* 녹음 끝. 남은 불완전 조각까지 추론한다. 취소되면 다시 불러 마저 끝낸다. */
MG_DIAR_API mg_diar_status mg_diar_flush(mg_diar_session* session);

/* 녹음 처음부터 받아들인 표본 수. 상태에 함께 저장되므로, 되살린 뒤 여기부터 이어 넣는다. */
MG_DIAR_API int64_t mg_diar_samples_accepted(const mg_diar_session* session);

/* 아직 꺼내지 않은 확률 프레임 수. 꺼내지 않으면 녹음 한 시간에 약 11.5 MB 씩 쌓이니 자주 꺼낸다. */
MG_DIAR_API int64_t mg_diar_frames_available(const mg_diar_session* session);
/* 확률을 앞에서부터 꺼낸다. probs 는 capacity_frames * n_speakers 개 float (프레임 우선).
 * first_frame 은 꺼낸 첫 프레임의 녹음 안 번호(10 ms 단위)다. */
MG_DIAR_API mg_diar_status mg_diar_read_frames(mg_diar_session* session, float* probs,
                                               size_t capacity_frames, int64_t* first_frame,
                                               size_t* n_frames);

/* 상태 저장 · 되살리기. 아직 꺼내지 않은 확률도 들어간다. 되살릴 세션은 같은 모델 · 같은
 * 설정(n_threads 제외)으로 열어야 한다. 실패하면 세션은 바뀌지 않는다. */
MG_DIAR_API mg_diar_status mg_diar_state_size(const mg_diar_session* session, size_t* n_bytes);
MG_DIAR_API mg_diar_status mg_diar_state_save(const mg_diar_session* session, void* buffer,
                                              size_t capacity, size_t* n_bytes);
MG_DIAR_API mg_diar_status mg_diar_state_load(mg_diar_session* session, const void* buffer,
                                              size_t n_bytes);

/* 지금 도는 추론과 다음 추론을 멈춘다. mg_diar_cancel_clear 를 부를 때까지 이어진다. */
MG_DIAR_API void mg_diar_cancel(mg_diar_session* session);
MG_DIAR_API void mg_diar_cancel_clear(mg_diar_session* session);

#ifdef __cplusplus
}
#endif

#endif /* MALGYEOL_DIAR_H */
