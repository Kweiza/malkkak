/*
 * 말깍 전사 엔진의 C ABI.
 *
 * Cohere Transcribe 2.0 (GGUF) 을 transcribe.cpp 로 돌린다. PC 명령줄 도구와
 * Android JNI 가 같은 라이브러리를 쓴다.
 *
 *   mg_asr_engine * engine;
 *   mg_asr_open("model.gguf", MG_ASR_BACKEND_CPU, 0, &engine);
 *   mg_asr_params params = mg_asr_default_params();
 *   mg_asr_result * result = NULL;
 *   mg_asr_status status = mg_asr_transcribe_file(engine, "a.wav", &params, &result);
 *   puts(mg_asr_result_text(result));
 *   mg_asr_result_free(result);
 *   mg_asr_close(engine);
 *
 * 긴 음성은 모델의 공식 규칙(35초 이하, 마지막 5초에서 가장 조용한 자리)으로
 * 런타임이 직접 나눈다. 부르는 쪽에서 미리 자르지 않는다.
 *
 * 스레드: 엔진 하나는 전사를 한 번에 하나만 한다. 겹쳐 부르면 MG_ASR_BUSY 를
 * 돌려준다. mg_asr_cancel 은 어느 스레드에서나 불러도 된다.
 *
 * 문자열은 모두 UTF-8 이다.
 */
#ifndef MALGYEOL_ASR_H
#define MALGYEOL_ASR_H

#include <stdbool.h>
#include <stdint.h>

#if defined(_WIN32)
#    define MG_ASR_API
#else
#    define MG_ASR_API __attribute__((visibility("default")))
#endif

#ifdef __cplusplus
extern "C" {
#endif

typedef struct mg_asr_engine       mg_asr_engine;
typedef struct mg_asr_result       mg_asr_result;
typedef struct mg_asr_cancel_token mg_asr_cancel_token;

typedef enum mg_asr_status {
    MG_ASR_OK                  = 0,
    MG_ASR_CANCELLED           = 1, /* 취소됨. 끝난 조각까지의 결과가 나온다. 하다 만 조각은 버린다 */
    MG_ASR_TRUNCATED           = 2, /* 다시 풀어도 전사하지 못한 구간이 있다. 결과는 나온다 */
    MG_ASR_INVALID_ARGUMENT    = 10,
    MG_ASR_FILE_NOT_FOUND      = 11,
    MG_ASR_IO_ERROR            = 12, /* 음성이나 모델 파일을 읽지 못했다. 전사하던 중일 수도 있다 */
    MG_ASR_BAD_MODEL           = 13, /* GGUF 가 아니거나 Cohere Transcribe 2 가 아니다 */
    MG_ASR_BACKEND_UNAVAILABLE = 14, /* 이 빌드나 기기에 그 backend 가 없다 */
    MG_ASR_UNSUPPORTED_AUDIO   = 15, /* 16 kHz, 8채널 이하 WAV(PCM 16/24/32bit, float32)가 아니다 */
    MG_ASR_OUT_OF_MEMORY       = 16,
    MG_ASR_INFERENCE_FAILED    = 17,
    MG_ASR_BUSY                = 18,
    MG_ASR_UNSAFE_PRECISION    = 19, /* 이 backend 에서 틀린 답이 나온다고 알려진 정밀도 */
    MG_ASR_ENCODER_FAILED      = 20  /* 밖의 encoder 가 실패했다. 끝난 조각까지의 결과가 나온다. mg_asr_encoder 를 본다 */
} mg_asr_status;

/*
 * 고른 backend 를 못 쓰면 다른 것으로 바꾸지 않고 실패한다.
 *
 * Vulkan 은 양자화하지 않은 모델(F16)만 받는다. Adreno 750 에서 Q8_0 을 비롯한
 * 양자화 행렬곱이 오답을 낸다는 보고(ggml-org/llama.cpp #29165)가 있다. S24 Ultra 에서
 * 재 보니 5발화는 PC 와 같았지만 F16 의 절반 속도도 안 나와 열어 둘 까닭이 없다.
 */
typedef enum mg_asr_backend {
    MG_ASR_BACKEND_CPU    = 1,
    MG_ASR_BACKEND_VULKAN = 2,
    MG_ASR_BACKEND_METAL  = 3
} mg_asr_backend;

typedef enum mg_asr_style {
    MG_ASR_STYLE_VERBATIM = 0, /* 말한 그대로. 군말과 되풀이를 남긴다 */
    MG_ASR_STYLE_CLEAN    = 1  /* 군말과 되풀이를 뺀다 */
} mg_asr_style;

typedef struct mg_asr_word {
    const char * text;
    int64_t      start_ms; /* 입력 전체의 처음부터 잰 시각, 10 ms 단위 */
    int64_t      end_ms;
} mg_asr_word;

/* 다시 푼 조각을 이루는 토막 하나. mg_asr_piece.parts 를 본다. */
typedef struct mg_asr_part {
    int64_t      begin_sample; /* 입력 전체의 처음부터 센 16 kHz 샘플 */
    int64_t      end_sample;
    const char * text;
    int32_t      word_count; /* 조각의 words 가운데 이 토막의 몫. 차례대로다. 글이 있는데 0 이면 시각을 못 맞췄다 */
    bool         failed; /* 전사 못 함. text 는 또 한도에 걸린 글이고 조각의 글과 단어에는 안 들어간다 */
} mg_asr_part;

/*
 * 「자주 쓰는 단어」 로 달라진 자리 하나. 조각의 글과 단어에는 바뀐 말이 들어 있고,
 * 여기에 원래 말이 있다. 되돌리려면 그 자리에 original 을 놓는다. 시각은 바뀐 말의
 * 단어(words[first_word] 부터 word_count 개)에서 온다.
 */
typedef struct mg_asr_change {
    int32_t      list_index; /* 이번 목록에 넣은 차례. 지문은 차례를 안 보니 저장할 때는 단어를 적어 둔다 */
    int32_t      text_begin; /* 조각의 text 에서 바뀐 자리(바이트). 조사와 문장부호까지 낱말 단위다 */
    int32_t      text_end;
    int32_t      first_word; /* 조각의 words 에서. 시각을 못 맞췄거나 띄어 쓰지 않는 글이면 -1, 개수 0 */
    int32_t      word_count;
    int64_t      start_ms; /* 입력 전체의 처음부터. first_word 가 -1 이면 이것도 -1 */
    int64_t      end_ms;
    const char * original; /* 단어를 등록하지 않았으면 나왔을 말 */

    /*
     * 같은 음성에서 모델이 매긴 두 글의 점수 차이(자연로그): log P(바꾼 글) - log P(원래 글).
     * 모델은 원래 말을 골랐으므로 거의 늘 0 보다 작다. 작을수록 원래 말을 더 믿었다는 뜻이다.
     * 별칭과 소리가 비슷해서 바꾼 자리는 단어 대신 별칭을 넣은 글로 매긴 값이다.
     */
    float score_gap;
} mg_asr_change;

/*
 * 다시 들어 되찾은 말 하나. mg_asr_params.rehear_missed 를 본다. 조각의 글과 단어에 제자리에
 * 들어 있고, 여기에는 어디가 그런 말인지만 있다. 나머지 글은 다시 듣지 않았을 때와 같다.
 */
typedef struct mg_asr_recovered {
    int32_t text_begin; /* 조각의 text 에서(바이트) */
    int32_t text_end;
    int32_t first_word; /* 조각의 words 에서 */
    int32_t word_count;
    int64_t start_ms; /* 입력 전체의 처음부터. 첫 단어의 시작 */
    int64_t end_ms;   /* 마지막 단어의 끝 */
} mg_asr_recovered;

/*
 * 런타임이 나눈 조각 하나(35초 이하). 라이브러리만 만들고, 칸은 뒤에만 더한다.
 *
 * 모델이 같은 말을 되풀이하다 출력 길이 한도에 걸린 조각은 같은 음성을 더 짧게 나눠
 * 다시 푼다(공식 추론도 같은 자리에서 되풀이한다). 그런 조각은 parts 가 NULL 이 아니다.
 *   - text, words 는 제대로 끝난 토막에서만 온 것이다. 되풀이된 말을 골라 지우지는 않는다.
 *   - truncated 는 끝내 못 푼 토막(failed)이 있다는 뜻이다. 그 구간은 「전사 못 함」으로 보인다.
 *   - begin_sample, end_sample 은 다시 풀지 않았을 때와 같다. 이어하기도 그대로 된다.
 */
typedef struct mg_asr_piece {
    int32_t             index;
    int32_t             count;
    int64_t             begin_sample; /* 입력 전체의 처음부터 센 16 kHz 샘플 */
    int64_t             end_sample;
    int64_t             total_samples;
    const char *        text;
    const mg_asr_word * words; /* 시각을 못 맞춘 조각은 글만 있고 단어가 없다 */
    int32_t             word_count;
    bool                truncated;

    /* 다시 푼 조각에만 있다. 아니면 NULL, NULL, 0 이다. */
    const char *        first_text; /* 처음 풀어 한도에 걸린 글 */
    const mg_asr_part * parts;      /* 차례대로, 조각을 빈틈없이 덮는다 */
    int32_t             part_count;

    /* 자주 쓰는 단어로 달라진 자리. 차례대로이고 겹치지 않는다. 없으면 NULL, 0 이다. */
    const mg_asr_change * changes;
    int32_t               change_count;

    /* 다시 들어 되찾은 말. 차례대로이고 겹치지 않는다. 없으면 NULL, 0 이다. */
    const mg_asr_recovered * recovered;
    int32_t                  recovered_count;
    int32_t                  reheard_count;   /* 다시 들은 구간의 수. 되찾은 말이 없어도 센다 */
    int64_t                  reheard_samples; /* 그 길이. NPU 에서는 길이보다 수가 시간을 정한다 */

    /*
     * 이 조각을 풀고 빠진 말을 다시 들은 그래프 연산이 실제로 돈 장치. mg_asr_stats 와 같은 법으로 센다.
     * 결과를 저장하는 쪽은 조각과 함께 적는다. 끝에 한 번만 적으면 그 앞에서 죽었을 때 알 길이 없다.
     * 밖의 encoder(mg_asr_open_with_encoder)가 돌린 것은 들어 있지 않다. 묶음으로 앞서 돌아 조각의 것으로 셀 수 없다.
     * 그 길을 쓰면 이 수만 보고 CPU 에서 돌았다고 적지 않는다. mg_asr_encoder_report 를 함께 본다.
     */
    int64_t nodes_cpu;
    int64_t nodes_accelerator;
    double  matmul_accelerator_ratio;
} mg_asr_piece;

/*
 * 조각이 끝날 때마다 전사 스레드에서 차례로 불린다. 진행률은
 * end_sample / total_samples 다. 포인터는 부르는 동안만 유효하다.
 */
typedef void (*mg_asr_piece_callback)(const mg_asr_piece * piece, void * user_data);

/*
 * 조각 하나를 풀 때마다, 그때까지 끝난 조각의 on_piece 뒤에 전사 스레드에서 불린다. decoded 는 푼 조각의
 * 수, piece_count 는 모든 조각의 수다. 돌아가지 않는 동안에는 새 조각도 밖의 encoder 의 새 묶음도 시작하지
 * 않으므로 기기가 뜨거울 때 쉴 자리다. 거의 늘 on_piece 와 같은 때지만, 밖의 encoder 에서 빠진 말을 다시
 * 들으면(rehear_missed) on_piece 는 늦게 몰려 온다. 여기까지 풀었어도 on_piece 가 오지 않은 조각은 끝난
 * 것이 아니다.
 */
typedef void (*mg_asr_step_callback)(int32_t decoded, int32_t piece_count, void * user_data);

/*
 * 자주 쓰는 단어. 등록한 말이 음성에 나오면 등록한 꼴로 적히게 한다.
 *
 * 모델은 공식으로 문맥 단어를 받지 않는다. 그래서 조각을 다 받아 적은 뒤 등록한 단어와
 * 비슷하게 들리는 자리를 찾고, 그 단어를 넣은 글을 모델이 같은 음성에서 다시 채점하게 해
 * 원래 글과 견준다. 점수가 크게 뒤지지 않을 때만 바꾸고, 비슷한 소리가 없는 자리에 단어를
 * 새로 끼워 넣지 않는다. 그래도 소리가 비슷한 다른 말을 바꾸는 일이 드물게 있으니 화면은
 * 바뀐 자리(mg_asr_change)를 보이고 되돌릴 수 있게 한다.
 *
 *   - readings 에는 글에 잘못 적히는 말도 넣는다. 그 글자 그대로 받아 적혔으면 점수와 상관없이
 *     바꾼다. 소리 넷보다 짧은 말과 다른 낱말의 앞부분일 수 있는 자리는 점수로 정한다.
 *   - 「피그마」 로 들리는 말을 「Figma」 로 적으려면 readings 에 「피그마」 를 넣는다. 로마자로
 *     된 단어는 철자로 소리를 어림하지만 자주 틀린다. 읽는 법을 넣어야 잘 맞는다.
 *   - 조사와 문장부호는 그대로 둔다. 받침이 달라지면 조사를 맞춘다(은/는, 이/가 등).
 *   - 단어가 없는 목록과 NULL 은 같다. 그때 결과는 이 기능이 없을 때와 비트까지 같다.
 *   - 언어나 style 을 가리지 않고, 다시 푼 조각에도 똑같이 쓰인다.
 */
typedef struct mg_asr_word_list mg_asr_word_list;

typedef struct mg_asr_list_word {
    const char *         text;     /* 적을 꼴. 낱말 사이는 빈칸 하나 */
    const char * const * readings; /* 발음이나 잘못 적히는 말. 없으면 NULL, 0 */
    int32_t              reading_count;
} mg_asr_list_word;

#define MG_ASR_LIST_MAX_WORDS    1000
#define MG_ASR_LIST_MAX_READINGS 8   /* 단어 하나에 */
#define MG_ASR_LIST_MAX_BYTES    120 /* 단어나 별칭 하나. 한글 40자 */

typedef struct mg_asr_params {
    const char * language; /* "ko" 등 14개 언어 코드, 또는 "auto" */
    mg_asr_style style;

    /*
     * 이어하기. 앞서 받은 조각의 end_sample 을 넣으면 거기서부터 전사한다.
     * 나누는 규칙이 앞에서 뒤로만 가므로 처음부터 돌린 것과 같은 자리에서
     * 나뉜다. 결과에는 이번에 돌린 조각만 들어 있고 시각은 입력 전체 기준이다.
     * 마지막 조각의 end_sample 이면 할 일이 없으므로 빈 결과와 MG_ASR_OK 다.
     */
    int64_t start_sample;

    mg_asr_cancel_token * cancel; /* 없으면 NULL */
    mg_asr_piece_callback on_piece;
    void *                user_data;

    /*
     * 자주 쓰는 단어. 없으면 NULL. 전사가 끝날 때까지 놓지 않는다. 이어하기는 앞서와
     * 지문(mg_asr_word_list_fingerprint)이 같을 때만 한다. 다르면 처음부터 다시 전사한다.
     */
    const mg_asr_word_list * word_list;

    /*
     * 빠진 말 다시 듣기. 기본은 false 이고, 그때 결과는 이 기능이 없을 때와 비트까지 같다.
     *
     * 한 조각에 크기가 많이 다른 목소리가 있으면 모델이 작은 목소리를 통째로 건너뛰는 일이 있다.
     * 켜면 조각에서 3초 이상 글이 빈 구간 가운데 단어 시각에 쓰는 CTC 헤드가 말소리로 읽는 곳만
     * 같은 모델로 따로 다시 듣고, 거기서 나온 말을 빈 자리에 끼운다(mg_asr_piece.recovered).
     *   - 이미 받아 적은 말은 바꾸지 않는다. 다시 듣는 구간은 조각을 벗어나지 않고 18.1초를 넘지
     *     않으므로 이어하기, 취소, 밖의 encoder 는 끈 때와 똑같이 쓴다.
     *   - 밖의 encoder 에서는 다시 들을 구간을 다음 묶음에 얹어 보낸다. 그 구간이 돌아올 때까지 그 조각과 뒤
     *     조각의 on_piece 가 늦고, 그 전에 취소하거나 실패하면 그 조각들은 결과에 없다. 쉴 자리와
     *     진행률은 on_step 으로 정한다.
     *   - 되찾은 말은 작게 들린 말이라 다른 말보다 자주 틀린다. 화면은 되찾은 말임을 보인다.
     *   - 이어하기는 앞서와 같은 값으로 한다.
     */
    bool rehear_missed;

    mg_asr_step_callback on_step; /* 없으면 NULL. user_data 는 on_piece 와 같은 것이 온다 */
} mg_asr_params;

typedef struct mg_asr_backend_info {
    const char * backend; /* 실제로 쓰는 것: "cpu", "vulkan", "metal" */
    const char * device_name;
    const char * device_description;
    bool         is_accelerator;
    uint64_t     device_memory_bytes;
    const char * model_variant;
    const char * model_precision; /* GGUF 에 적힌 것: "f16", "q8_0" 등 */
    const char * runtime; /* transcribe.cpp 판과 commit */
} mg_asr_backend_info;

/*
 * 한 번 돌린 기록. nodes_* 는 그래프 연산이 실제로 돈 장치를 스케줄러에서 읽은
 * 수다. mel 추출과 단어 정렬은 늘 CPU 에서 돌며 여기에 들어가지 않는다.
 */
typedef struct mg_asr_stats {
    double  mel_ms;
    double  encode_ms;
    double  decode_ms;
    double  total_ms;
    int64_t nodes_cpu;
    int64_t nodes_accelerator;
    double  matmul_accelerator_ratio; /* 행렬곱 연산량 가운데 가속기 몫, 0~1 */
} mg_asr_stats;

/*
 * 밖에서 돌리는 encoder. 이 라이브러리가 못 다루는 장치(NPU)에 encoder 만 맡긴다. 음성 나누기,
 * mel, decoder, 단어 시각은 그대로 여기서 CPU 로 한다. mg_asr_open_with_encoder 에 넘긴다.
 *
 * 조각을 batch 개까지 모아 encode 를 부르고, 그 조각들을 받아 적는 동안 다음 묶음을 부른다. 빠진 말을 다시
 * 들으면 그 구간을 다음 묶음에 얹어 모두 batch 의 두 배까지 넘긴다.
 *   - encode 는 이 라이브러리의 다른 스레드에서 불리고 겹쳐 불리지 않는다.
 *   - 앞서 도는 것은 많아야 한 묶음이다. on_piece 나 on_step 에서 돌아가지 않고 쉬면 돌던 묶음까지만
 *     끝나고 새 묶음은 시작하지 않는다.
 *   - 한도에 걸려 다시 푸는 토막도 encode 를 거친다.
 *
 * 실패하면 다른 장치로 바꾸지 않는다. 그때까지 끝난 조각의 결과와 함께
 * MG_ASR_ENCODER_FAILED 를 돌려주고 까닭은 mg_asr_encoder_report.error 에 남는다. 이어 가려면
 * mg_asr_open 으로 CPU 엔진을 열어 마지막 조각의 end_sample 부터 전사한다(조각이 없으면 처음부터).
 */
typedef struct mg_asr_encoder_piece {
    const float * mel; /* [n_mels, n_frames] 행 우선 */
    int32_t       n_mels;
    int32_t       n_frames;
    int32_t       n_valid; /* 앞에서부터 음성이 든 프레임 수. 나머지는 0 이다 */

    /* encode 가 채운다. 저마다 [n_rows, d_model] 이다. */
    int32_t n_rows; /* n_frames 를 8 로 나눈 것(올림) */
    int32_t d_model;
    void *  encoded; /* encoder 의 마지막 출력. 마지막 정규화까지 */
    void *  block8;  /* 블록 8(0부터 셈)의 출력. 단어 시각에 쓴다 */
    void *  block24;
} mg_asr_encoder_piece;

/* encode 를 한 번 부른 것의 기록. 0 으로 채워져 온다. */
typedef struct mg_asr_encoder_call {
    int64_t nodes_cpu;         /* CPU 로 넘어간 연산 수 */
    int64_t nodes_accelerator;
    char    error[512];        /* 실패한 까닭. UTF-8 */
} mg_asr_encoder_call;

typedef struct mg_asr_encoder {
    const char * device; /* 실제로 도는 장치의 이름. 결과에 그대로 적힌다. 예: "npu" */
    int32_t      batch;  /* 한 번에 넘길 조각 수의 한도, 1 이상. rehear_missed 를 켜면 이 두 배까지 온다 */
    bool         half;   /* 채우는 값이 IEEE FP16 이면 true, float32 면 false */

    /*
     * 실패하면 false. should_stop(stop_data) 가 true 면 전사가 끝났고 이 부름만 기다린다는
     * 뜻이니 하던 일을 버리고 바로 false 를 돌려준다. 자주 물어본다.
     */
    bool (*encode)(const mg_asr_encoder_piece * pieces,
                   int32_t                      n_pieces,
                   bool (*should_stop)(void * stop_data),
                   void *                stop_data,
                   mg_asr_encoder_call * call,
                   void *                user_data);
    void * user_data;
} mg_asr_encoder;

/* 한 번 돌리는 동안 encoder 가 한 일. */
typedef struct mg_asr_encoder_report {
    const char * device;  /* encoder 가 돈 장치. 밖의 encoder 면 그 이름, 아니면 엔진의 backend */
    bool         is_host; /* 밖의 encoder 를 썼다. 아래는 그때만 있고 아니면 0 이다 */
    int32_t      batches; /* encode 가 성공한 횟수 */
    int32_t      pieces;  /* 그 조각과 토막 수. 취소하거나 실패하면 받아 적은 것보다 많을 수 있다 */
    double       encode_ms; /* encode 안에 있던 시간. 받아 적는 일과 겹쳐 돌므로 전체 시간에 더하면 안 된다 */
    int64_t      nodes_cpu; /* encode 가 알린 수의 합. mg_asr_stats 의 nodes_* 에는 안 들어간다 */
    int64_t      nodes_accelerator;
    const char * error; /* MG_ASR_ENCODER_FAILED 의 까닭. 아니면 NULL */
} mg_asr_encoder_report;

typedef enum mg_asr_log_level {
    MG_ASR_LOG_DEBUG = 0,
    MG_ASR_LOG_INFO  = 1,
    MG_ASR_LOG_WARN  = 2,
    MG_ASR_LOG_ERROR = 3
} mg_asr_log_level;

typedef void (*mg_asr_log_callback)(mg_asr_log_level level, const char * message, void * user_data);

/*
 * 정하지 않으면 아무것도 남기지 않는다. 전사문은 어느 단계에서도 넘기지 않는다.
 * 콜백은 잠금을 쥔 채 여러 스레드에서 불린다. 그 안에서 이 라이브러리를 부르지 않는다.
 */
MG_ASR_API void mg_asr_set_log_callback(mg_asr_log_callback callback, void * user_data);

MG_ASR_API const char * mg_asr_status_message(mg_asr_status status);

/*
 * 이 기기의 CPU 가 이 빌드가 쓰는 명령을 아는지. 거짓이면 GPU 를 골라도 전사하지 못한다. 일부 연산은 늘 CPU 가 한다.
 * 런타임을 부르지 않아, 엔진을 올리지 않은 프로세스에서도 물을 수 있다.
 */
MG_ASR_API bool mg_asr_cpu_supported(void);

/* 이 빌드와 기기에서 실제로 고를 수 있는지. 모델을 열지 않는다. */
MG_ASR_API bool mg_asr_backend_available(mg_asr_backend backend);

/* n_threads 가 0 이면 런타임이 정한다. 실패하면 *out 은 NULL 이다. */
MG_ASR_API mg_asr_status mg_asr_open(const char *     model_path,
                                     mg_asr_backend   backend,
                                     int32_t          n_threads,
                                     mg_asr_engine ** out);

/*
 * encoder 를 밖에서 돌리는 엔진. 모델 파일에서 decoder 와 단어 시각에 쓰는 가중치만 올리므로
 * (Q8_0 에서 235 MB) 파일에 encoder 가 없어도 된다. 구조체는 베껴 두고, user_data 가 가리키는
 * 것은 엔진을 닫을 때까지 살아 있어야 한다. mg_asr_get_backend_info 는 decoder 의 장치(CPU)를
 * 말한다.
 */
MG_ASR_API mg_asr_status mg_asr_open_with_encoder(const char *           model_path,
                                                  const mg_asr_encoder * encoder,
                                                  int32_t                n_threads,
                                                  mg_asr_engine **       out);

/* 전사가 도는 동안에는 닫지 않는다. 취소하고 돌아온 뒤에 닫는다. */
MG_ASR_API void          mg_asr_close(mg_asr_engine * engine);

/* 문자열은 엔진을 닫을 때까지 유효하다. */
MG_ASR_API mg_asr_status mg_asr_get_backend_info(const mg_asr_engine * engine, mg_asr_backend_info * out);

/* language = "ko", style = verbatim, 나머지는 0 과 NULL. */
MG_ASR_API mg_asr_params mg_asr_default_params(void);

/*
 * *out 은 MG_ASR_OK, MG_ASR_CANCELLED, MG_ASR_TRUNCATED, MG_ASR_ENCODER_FAILED 일 때 결과를
 * 받고 그 밖에는 NULL 이다. params 가 NULL 이면 기본값이다.
 *
 * pcm 은 16 kHz mono float32(-1~1)다. 복사하지 않지만 유한하지 않은 값이 있는지 처음에
 * 전체를 한 번 읽는다. 긴 음성이 파일에 있으면 매핑해 넘기지 말고 mg_asr_transcribe_file 을 쓴다.
 */
MG_ASR_API mg_asr_status mg_asr_transcribe_pcm(mg_asr_engine *       engine,
                                               const float *         pcm,
                                               int64_t               n_samples,
                                               const mg_asr_params * params,
                                               mg_asr_result **      out);

/*
 * 16 kHz WAV. 여러 채널은 평균을 낸다. 샘플레이트를 바꾸지 않는다.
 * 조각을 풀 때마다 그 자리만 파일에서 읽는다. 그러니 전사하는 동안 파일의 내용을 바꾸거나
 * 줄이지 않는다. 이름을 지우는 것은 괜찮다. 읽다 실패하면 MG_ASR_IO_ERROR 다.
 */
MG_ASR_API mg_asr_status mg_asr_transcribe_file(mg_asr_engine *       engine,
                                                const char *          wav_path,
                                                const mg_asr_params * params,
                                                mg_asr_result **      out);

/*
 * 단어로 쓸 수 있는가. 한글, 로마자, 숫자로 된 소리가 둘은 있어야 하고 위의 한도를 지켜야
 * 한다. 앞뒤 빈칸, 겹친 빈칸, 줄바꿈 같은 제어 문자, 깨진 UTF-8 은 받지 않는다. 한글은
 * 완성형(NFC)으로 준다. "<unk>" 처럼 모델의 특수 토큰 이름이 든 단어는 받기는 하지만 전사에
 * 쓰이지 않는다.
 */
MG_ASR_API bool mg_asr_list_word_valid(const mg_asr_list_word * word);

/*
 * words 는 베껴 두므로 부른 뒤에 놓아도 된다. 하나라도 쓸 수 없거나 한도를 넘으면
 * MG_ASR_INVALID_ARGUMENT 이고 *out 은 NULL 이다. 목록 하나를 여러 전사에 써도 된다.
 */
MG_ASR_API mg_asr_status mg_asr_word_list_new(const mg_asr_list_word * words, int32_t count, mg_asr_word_list ** out);
MG_ASR_API void          mg_asr_word_list_free(mg_asr_word_list * list);

/*
 * 목록의 지문, 16진수 16자. 단어와 별칭, 고르는 규칙이 같으면 같고 등록한 차례는 상관없다.
 * NULL 이나 빈 목록이면 빈 글이다. 전사 설정에 함께 적어 두고, 이어하기 전에 견준다.
 * 목록을 놓을 때까지 유효하다.
 */
MG_ASR_API const char * mg_asr_word_list_fingerprint(const mg_asr_word_list * list);

/* 토큰 하나는 전사 한 번에 쓴다. 한 번 취소하면 되돌리지 않는다. */
MG_ASR_API mg_asr_cancel_token * mg_asr_cancel_token_new(void);
MG_ASR_API void                  mg_asr_cancel(mg_asr_cancel_token * token);
MG_ASR_API void                  mg_asr_cancel_token_free(mg_asr_cancel_token * token);

/* 돌려받은 포인터는 결과를 놓을 때까지 유효하다. 범위를 벗어나면 NULL 이다. */
MG_ASR_API const char *         mg_asr_result_text(const mg_asr_result * result);
MG_ASR_API int32_t              mg_asr_result_piece_count(const mg_asr_result * result);
MG_ASR_API const mg_asr_piece * mg_asr_result_piece(const mg_asr_result * result, int32_t index);
MG_ASR_API int32_t              mg_asr_result_word_count(const mg_asr_result * result);
MG_ASR_API const mg_asr_word *  mg_asr_result_word(const mg_asr_result * result, int32_t index);
MG_ASR_API mg_asr_stats         mg_asr_result_stats(const mg_asr_result * result);
/* 문자열은 결과를 놓을 때까지 유효하다. */
MG_ASR_API mg_asr_encoder_report mg_asr_result_encoder(const mg_asr_result * result);
MG_ASR_API void                 mg_asr_result_free(mg_asr_result * result);

#ifdef __cplusplus
}
#endif

#endif /* MALGYEOL_ASR_H */
