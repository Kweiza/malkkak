/* 헤더가 순수 C 로 읽히는지, 모델 없이 잡아야 할 잘못을 잡는지 본다. */
#include "check.h"
#include "malgyeol_asr.h"

#include <string.h>

/* 가중치 없이 general.file_type 만 적은 GGUF 를 만든다. */
static const char * write_gguf_header(const char * name, unsigned char file_type) {
    static char   path[1024];
    const char *  dir     = getenv("TMPDIR");
    unsigned char bytes[] = {
        'G', 'G', 'U', 'F', 3, 0, 0, 0,          /* version */
        0, 0, 0, 0, 0, 0, 0, 0,                  /* 텐서 0개 */
        1, 0, 0, 0, 0, 0, 0, 0,                  /* 키 1개 */
        17, 0, 0, 0, 0, 0, 0, 0,                 /* 키 이름 길이 */
        'g', 'e', 'n', 'e', 'r', 'a', 'l', '.', 'f', 'i', 'l', 'e', '_', 't', 'y', 'p', 'e',
        4, 0, 0, 0,                              /* uint32 */
        file_type, 0, 0, 0,
    };
    snprintf(path, sizeof path, "%s/%s", dir != NULL ? dir : "/tmp", name);
    FILE * file = fopen(path, "wb");
    CHECK(file != NULL);
    CHECK(fwrite(bytes, 1, sizeof bytes, file) == sizeof bytes);
    CHECK(fclose(file) == 0);
    return path;
}

static mg_asr_status make_list(const mg_asr_list_word * words, int32_t count) {
    mg_asr_word_list *  list   = (mg_asr_word_list *) 1;
    const mg_asr_status status = mg_asr_word_list_new(words, count, &list);
    CHECK((status == MG_ASR_OK) == (list != NULL));
    mg_asr_word_list_free(list);
    return status;
}

static bool valid(const char * text) {
    const mg_asr_list_word word = { text, NULL, 0 };
    CHECK((make_list(&word, 1) == MG_ASR_OK) == mg_asr_list_word_valid(&word));
    return mg_asr_list_word_valid(&word);
}

static void check_word_list(void) {
    CHECK(valid("피그마") && valid("Figma") && valid("One UI") && valid("GPU") && valid("도커 2"));
    CHECK(!valid(NULL) && !valid("") && !valid(" ") && !valid("...") && !valid("아"));
    CHECK(!valid(" 피그마") && !valid("피그마 ") && !valid("원  유아이") && !valid("피그\n마") && !valid("피그\t마"));
    CHECK(!valid("피그\xFF마") && !valid("\xED\x94"));
    /* 'A', '1', '+' 를 두 바이트로 늘려 적은 것, 반쪽 대리쌍, 유니코드 밖 */
    CHECK(!valid("\xC1\x81\xC1\x81") && !valid("\xC0\xB1\xC0\xB1") && !valid("\xC0\xAB\xC0\xAB"));
    CHECK(!valid("피그마\xED\xA0\x80") && !valid("피그마\xF4\x90\x80\x80"));

    char longest[MG_ASR_LIST_MAX_BYTES + 2];
    memset(longest, 'a', sizeof longest);
    longest[MG_ASR_LIST_MAX_BYTES + 1] = '\0';
    CHECK(!valid(longest));
    longest[MG_ASR_LIST_MAX_BYTES] = '\0';
    CHECK(valid(longest));

    const char * readings[MG_ASR_LIST_MAX_READINGS + 1];
    for (int i = 0; i <= MG_ASR_LIST_MAX_READINGS; ++i) {
        readings[i] = "피그마";
    }
    mg_asr_list_word word = { "Figma", readings, MG_ASR_LIST_MAX_READINGS };
    CHECK(mg_asr_list_word_valid(&word));
    readings[1] = "?";
    CHECK(!mg_asr_list_word_valid(&word));
    readings[1]        = "휘그마";
    word.reading_count = MG_ASR_LIST_MAX_READINGS + 1;
    CHECK(!mg_asr_list_word_valid(&word));
    word.reading_count = -1;
    CHECK(!mg_asr_list_word_valid(&word));
    word.readings      = NULL;
    word.reading_count = 1;
    CHECK(!mg_asr_list_word_valid(&word) && !mg_asr_list_word_valid(NULL));

    static mg_asr_list_word many[MG_ASR_LIST_MAX_WORDS + 1];
    for (int i = 0; i <= MG_ASR_LIST_MAX_WORDS; ++i) {
        many[i].text = "피그마";
    }
    CHECK(make_list(many, MG_ASR_LIST_MAX_WORDS) == MG_ASR_OK);
    CHECK(make_list(many, MG_ASR_LIST_MAX_WORDS + 1) == MG_ASR_INVALID_ARGUMENT);
    many[1].text = "";
    CHECK(make_list(many, 2) == MG_ASR_INVALID_ARGUMENT); /* 하나라도 못 쓰면 */
    CHECK(make_list(NULL, 0) == MG_ASR_OK && make_list(NULL, 1) == MG_ASR_INVALID_ARGUMENT);
    CHECK(make_list(many, -1) == MG_ASR_INVALID_ARGUMENT);
    CHECK(mg_asr_word_list_new(many, 1, NULL) == MG_ASR_INVALID_ARGUMENT);

    /* 지문은 차례와 상관없고 내용이 다르면 다르다 */
    const mg_asr_list_word one[2] = { { "Figma", readings, 2 }, { "도커", NULL, 0 } };
    const mg_asr_list_word two[2] = { { "도커", NULL, 0 }, { "Figma", readings, 2 } };
    mg_asr_word_list *     a      = NULL;
    mg_asr_word_list *     b      = NULL;
    CHECK(mg_asr_word_list_new(one, 2, &a) == MG_ASR_OK && mg_asr_word_list_new(two, 2, &b) == MG_ASR_OK);
    CHECK(strlen(mg_asr_word_list_fingerprint(a)) == 16);
    CHECK(strcmp(mg_asr_word_list_fingerprint(a), mg_asr_word_list_fingerprint(b)) == 0);
    mg_asr_word_list_free(b);
    CHECK(mg_asr_word_list_new(one, 1, &b) == MG_ASR_OK);
    CHECK(strcmp(mg_asr_word_list_fingerprint(a), mg_asr_word_list_fingerprint(b)) != 0);
    mg_asr_word_list_free(a);
    mg_asr_word_list_free(b);
    CHECK(mg_asr_word_list_new(NULL, 0, &a) == MG_ASR_OK);
    CHECK(strcmp(mg_asr_word_list_fingerprint(a), "") == 0 && strcmp(mg_asr_word_list_fingerprint(NULL), "") == 0);
    mg_asr_word_list_free(a);
    mg_asr_word_list_free(NULL);
}

int main(void) {
    check_word_list();

    mg_asr_engine * engine = (mg_asr_engine *) 1;
    mg_asr_result * result = (mg_asr_result *) 1;
    const float     pcm[2] = { 0.0f, 0.0f };

    const mg_asr_params params = mg_asr_default_params();
    CHECK(strcmp(params.language, "ko") == 0);
    CHECK(params.style == MG_ASR_STYLE_VERBATIM);
    CHECK(params.start_sample == 0 && params.cancel == NULL && params.on_piece == NULL && params.word_list == NULL);
    CHECK(!params.rehear_missed);

    CHECK(mg_asr_open(NULL, MG_ASR_BACKEND_CPU, 0, &engine) == MG_ASR_INVALID_ARGUMENT);
    CHECK(engine == NULL);
    CHECK(mg_asr_open("x.gguf", MG_ASR_BACKEND_CPU, 0, NULL) == MG_ASR_INVALID_ARGUMENT);
    CHECK(mg_asr_open("x.gguf", MG_ASR_BACKEND_CPU, -1, &engine) == MG_ASR_INVALID_ARGUMENT);
    CHECK(mg_asr_open("x.gguf", (mg_asr_backend) 99, 0, &engine) == MG_ASR_INVALID_ARGUMENT);
    CHECK(mg_asr_open("/nonexistent/x.gguf", MG_ASR_BACKEND_CPU, 0, &engine) == MG_ASR_FILE_NOT_FOUND);
    CHECK(mg_asr_open(__FILE__, MG_ASR_BACKEND_CPU, 0, &engine) == MG_ASR_BAD_MODEL);

    CHECK(mg_asr_cpu_supported());
    CHECK(mg_asr_backend_available(MG_ASR_BACKEND_CPU));
    CHECK(!mg_asr_backend_available((mg_asr_backend) 99));
    /* 양자화 모델은 Vulkan 에서 열리지 않는다. 기기에 Vulkan 이 있든 없든 같다. */
    const char * q8 = write_gguf_header("mg-asr-q8.gguf", 7);
    CHECK(mg_asr_open(q8, MG_ASR_BACKEND_VULKAN, 0, &engine) == MG_ASR_UNSAFE_PRECISION);
    CHECK(engine == NULL);
    CHECK(mg_asr_open(q8, MG_ASR_BACKEND_CPU, 0, &engine) == MG_ASR_BAD_MODEL);
    remove(q8);
    const char * f16 = write_gguf_header("mg-asr-f16.gguf", 1);
    CHECK(mg_asr_open(f16, MG_ASR_BACKEND_VULKAN, 0, &engine) != MG_ASR_UNSAFE_PRECISION);
    remove(f16);
    if (!mg_asr_backend_available(MG_ASR_BACKEND_VULKAN)) {
        CHECK(mg_asr_open(__FILE__, MG_ASR_BACKEND_VULKAN, 0, &engine) == MG_ASR_BACKEND_UNAVAILABLE);
    }

    CHECK(mg_asr_transcribe_pcm(NULL, pcm, 2, NULL, &result) == MG_ASR_INVALID_ARGUMENT);
    CHECK(result == NULL);
    CHECK(mg_asr_transcribe_file(NULL, "a.wav", NULL, &result) == MG_ASR_INVALID_ARGUMENT);
    CHECK(mg_asr_get_backend_info(NULL, NULL) == MG_ASR_INVALID_ARGUMENT);

    /* NULL 결과를 읽어도 안전하다 */
    CHECK(mg_asr_result_text(NULL) == NULL);
    CHECK(mg_asr_result_word_count(NULL) == 0 && mg_asr_result_word(NULL, 0) == NULL);
    CHECK(mg_asr_result_piece_count(NULL) == 0 && mg_asr_result_piece(NULL, 0) == NULL);
    mg_asr_result_free(NULL);
    mg_asr_close(NULL);
    mg_asr_cancel(NULL);
    mg_asr_cancel_token_free(NULL);

    for (int status = 0; status <= MG_ASR_UNSAFE_PRECISION; ++status) {
        CHECK(strlen(mg_asr_status_message((mg_asr_status) status)) > 0);
    }

    puts("ok");
    return 0;
}
