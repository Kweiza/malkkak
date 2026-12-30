// 전사 엔진의 C ABI 를 app.malgyeol.core.engine.jni.AsrNative 에 잇는다.
#include "engine_jni.h"
#include "jni_util.h"
#include "malgyeol_asr.h"

#include <algorithm>
#include <cstring>
#include <memory>
#include <new>
#include <string>
#include <vector>

namespace mg::jni {
namespace {

jmethodID g_on_piece       = nullptr;
jmethodID g_on_word_change = nullptr;
jmethodID g_on_chunk_end   = nullptr;
jmethodID g_on_step        = nullptr;
jclass    g_string_class   = nullptr;

// 자주 쓰는 단어. 바뀐 자리를 넘길 때 단어의 번호 대신 글을 주려고 글도 들고 있다.
struct WordList {
    std::vector<std::string> texts;
    mg_asr_word_list *       list = nullptr;

    WordList() = default;
    ~WordList() { mg_asr_word_list_free(list); }
    WordList(const WordList &)             = delete;
    WordList & operator=(const WordList &) = delete;
};

struct Sink {
    JNIEnv *              env;
    jobject               target;
    mg_asr_cancel_token * cancel;
    const WordList *      words;
    jthrowable            failure = nullptr;  // Kotlin 쪽이 던진 것. 전사가 멈춘 뒤 다시 던진다
};

// 한 구간의 글과 단어. 전사하지 못한 구간의 글은 되풀이된 말이라 넘기지 않는다.
struct Span {
    int64_t             begin_sample;
    int64_t             end_sample;
    const char *        text;
    const mg_asr_word * words;
    const jboolean *    recovered;  // 단어마다. 다시 들어 되찾은 말인가
    int32_t             word_count;
    bool                failed;
};

// 조각의 글과 단어에서 구간이 시작하는 자리. 바뀐 자리는 조각을 기준으로 적혀 온다.
struct Origin {
    int32_t text = 0;  // 바이트
    int32_t word = 0;
};

void send(Sink & sink, const Span & span) {
    JNIEnv *  env     = sink.env;
    jstring   text    = new_string(env, span.failed ? "" : span.text);
    auto      words   = env->NewObjectArray(span.word_count, g_string_class, nullptr);
    auto      times   = env->NewLongArray(span.word_count * 2);
    auto      again   = env->NewBooleanArray(span.word_count);
    if (text == nullptr || words == nullptr || times == nullptr || again == nullptr) {
        return;
    }
    std::vector<jlong> flat;
    flat.reserve(static_cast<size_t>(span.word_count) * 2);
    for (int32_t i = 0; i < span.word_count; ++i) {
        jstring word = new_string(env, span.words[i].text);
        if (word == nullptr) {
            return;
        }
        env->SetObjectArrayElement(words, i, word);
        env->DeleteLocalRef(word);
        flat.push_back(span.words[i].start_ms);
        flat.push_back(span.words[i].end_ms);
    }
    env->SetLongArrayRegion(times, 0, static_cast<jsize>(flat.size()), flat.data());
    env->SetBooleanArrayRegion(again, 0, span.word_count, span.recovered);
    env->CallVoidMethod(sink.target, g_on_piece, static_cast<jlong>(span.begin_sample),
                        static_cast<jlong>(span.end_sample), text, words, times, again,
                        static_cast<jboolean>(span.failed));
}

// Kotlin 의 글에서 몇 번째 글자인가.
jint utf16_length(const char * text, int32_t bytes) {
    return static_cast<jint>(to_utf16(std::string(text, static_cast<size_t>(bytes)).c_str()).size());
}

// 자리는 이 구간의 글과 단어를 기준으로 고쳐 넘긴다.
void send(Sink & sink, const Span & span, const mg_asr_change & change, const Origin & origin) {
    JNIEnv * env      = sink.env;
    jstring  word     = new_string(env, sink.words->texts[static_cast<size_t>(change.list_index)].c_str());
    jstring  original = new_string(env, change.original);
    if (word == nullptr || original == nullptr) {
        return;
    }
    const bool timed = change.first_word >= 0;
    env->CallVoidMethod(sink.target, g_on_word_change, word, original,
                        utf16_length(span.text, change.text_begin - origin.text),
                        utf16_length(span.text, change.text_end - origin.text),
                        static_cast<jint>(timed ? change.first_word - origin.word : -1),
                        static_cast<jint>(timed ? change.word_count : 0), static_cast<jfloat>(change.score_gap));
}

// 예외가 났으면 false.
template <typename... Args>
bool deliver(Sink & sink, const Args &... args) {
    if (sink.env->PushLocalFrame(8) != JNI_OK) {
        return false;
    }
    send(sink, args...);
    sink.env->PopLocalFrame(nullptr);
    return !sink.env->ExceptionCheck();
}

// 구간과, 그 안에서 자주 쓰는 단어로 바뀐 자리들. next 는 아직 넘기지 않은 첫 자리다.
bool deliver_span(Sink & sink, const mg_asr_piece & piece, const Span & span, const Origin & origin, int32_t & next) {
    if (!deliver(sink, span)) {
        return false;
    }
    const int32_t end = origin.text + static_cast<int32_t>(span.failed ? 0 : std::strlen(span.text));
    for (; next < piece.change_count && piece.changes[next].text_end <= end; ++next) {
        if (!deliver(sink, span, piece.changes[next], origin)) {
            return false;
        }
    }
    return true;
}

// 다시 푼 조각은 토막마다 따로 넘긴다. 시각을 맞춘 토막과 못 맞춘 토막, 전사하지 못한 토막이 섞일 수 있다.
bool deliver_spans(Sink & sink, const mg_asr_piece & piece) {
    std::vector<jboolean> recovered(static_cast<size_t>(piece.word_count), JNI_FALSE);
    for (int32_t i = 0; i < piece.recovered_count; ++i) {
        std::fill_n(recovered.begin() + piece.recovered[i].first_word, piece.recovered[i].word_count, JNI_TRUE);
    }
    int32_t next = 0;
    if (piece.parts == nullptr) {
        return deliver_span(sink, piece, { piece.begin_sample, piece.end_sample, piece.text, piece.words, recovered.data(),
                                           piece.word_count, piece.truncated }, {}, next);
    }
    Origin origin;
    for (int32_t i = 0; i < piece.part_count; ++i) {
        const mg_asr_part & part     = piece.parts[i];
        const bool          has_text = !part.failed && *part.text != '\0';
        // 조각의 글은 푼 토막의 글을 이은 것이다. 띄어 쓰는 말이면 사이에 빈칸이 하나 있다.
        if (has_text && origin.text > 0 && piece.text[origin.text] == ' ') {
            ++origin.text;
        }
        if (!deliver_span(sink, piece, { part.begin_sample, part.end_sample, part.text, piece.words + origin.word,
                                         recovered.data() + origin.word, part.word_count, part.failed }, origin, next)) {
            return false;
        }
        origin.text += static_cast<int32_t>(has_text ? std::strlen(part.text) : 0);
        origin.word += part.word_count;
    }
    return true;
}

// 받는 쪽이 예외를 냈으면 간직해 두고 멈추게 한다. 전사가 돌아온 뒤에 다시 던진다.
void keep_failure(Sink & sink) {
    JNIEnv * env = sink.env;
    if (env->ExceptionCheck()) {
        const jthrowable thrown = env->ExceptionOccurred();
        env->ExceptionClear();
        sink.failure = static_cast<jthrowable>(env->NewGlobalRef(thrown));
        env->DeleteLocalRef(thrown);
        mg_asr_cancel(sink.cancel);
    }
}

// 글이 정해진 조각마다 전사를 부른 스레드에서 불린다. 받는 쪽은 저장을 마치고 돌아온다.
void on_piece(const mg_asr_piece * piece, void * user_data) {
    Sink & sink = *static_cast<Sink *>(user_data);
    if (sink.failure != nullptr) {
        return;
    }
    JNIEnv * env = sink.env;
    if (deliver_spans(sink, *piece)) {
        env->CallVoidMethod(sink.target, g_on_chunk_end, static_cast<jlong>(piece->end_sample),
                            static_cast<jlong>(piece->nodes_cpu), static_cast<jlong>(piece->nodes_accelerator),
                            static_cast<jdouble>(piece->matmul_accelerator_ratio));
    }
    keep_failure(sink);
}

// 조각 하나를 풀 때마다 불린다. 이 함수가 돌아가야 다음 조각을 시작하므로, 받는 쪽은 식을 때까지 기다린 뒤 돌아온다.
void on_step(int32_t decoded, int32_t piece_count, void * user_data) {
    Sink & sink = *static_cast<Sink *>(user_data);
    if (sink.failure != nullptr) {
        return;
    }
    sink.env->CallVoidMethod(sink.target, g_on_step, static_cast<jint>(decoded), static_cast<jint>(piece_count));
    keep_failure(sink);
}

jboolean is_available(JNIEnv *, jobject, jint backend) {
    return mg_asr_backend_available(static_cast<mg_asr_backend>(backend));
}

jlong opened(JNIEnv * env, mg_asr_status status, mg_asr_engine * engine) {
    if (status != MG_ASR_OK) {
        throw_engine(env, status, mg_asr_status_message(status));
        return 0;
    }
    return to_handle(engine);
}

jlong open(JNIEnv * env, jobject, jstring model_path, jint backend, jint threads) {
    const Utf8      path(env, model_path);
    mg_asr_engine * engine = nullptr;
    const auto      status = mg_asr_open(path.c_str(), static_cast<mg_asr_backend>(backend), threads, &engine);
    return opened(env, status, engine);
}

// encoder 는 mg_asr_encoder 의 주소다. 엔진이 내용을 베껴 둔다.
jlong open_with_encoder(JNIEnv * env, jobject, jstring model_path, jlong encoder, jint threads) {
    const Utf8      path(env, model_path);
    mg_asr_engine * engine = nullptr;
    const auto      status = mg_asr_open_with_encoder(path.c_str(), from_handle<mg_asr_encoder>(encoder), threads, &engine);
    return opened(env, status, engine);
}

void close(JNIEnv *, jobject, jlong engine) {
    mg_asr_close(from_handle<mg_asr_engine>(engine));
}

// { backend, device_name, precision, runtime }
jobjectArray describe(JNIEnv * env, jobject, jlong engine) {
    mg_asr_backend_info info   = {};
    const auto          status = mg_asr_get_backend_info(from_handle<mg_asr_engine>(engine), &info);
    if (status != MG_ASR_OK) {
        throw_engine(env, status, mg_asr_status_message(status));
        return nullptr;
    }
    const char * values[] = { info.backend, info.device_name, info.model_precision, info.runtime };
    auto         out      = env->NewObjectArray(4, g_string_class, nullptr);
    for (jsize i = 0; out != nullptr && i < 4; ++i) {
        env->SetObjectArrayElement(out, i, new_string(env, values[i]));
    }
    return out;
}

jlong new_token(JNIEnv *, jobject) {
    return to_handle(mg_asr_cancel_token_new());
}

void cancel(JNIEnv *, jobject, jlong token) {
    mg_asr_cancel(from_handle<mg_asr_cancel_token>(token));
}

void free_token(JNIEnv *, jobject, jlong token) {
    mg_asr_cancel_token_free(from_handle<mg_asr_cancel_token>(token));
}

// text 를 by 로 나눈다. 끝에 by 가 있으면 빈 글로 끝난다.
std::vector<std::string> split(const std::string & text, char by) {
    std::vector<std::string> parts;
    size_t                   from = 0;
    for (size_t at = text.find(by); at != std::string::npos; at = text.find(by, from)) {
        parts.push_back(text.substr(from, at - from));
        from = at + 1;
    }
    parts.push_back(text.substr(from));
    return parts;
}

// lines 는 표준 UTF-8 이다. 한 줄에 단어 하나, 탭 뒤로 발음(core/inference 의 ListedWord).
jlong new_word_list(JNIEnv * env, jobject, jbyteArray lines) try {
    std::string all(static_cast<size_t>(env->GetArrayLength(lines)), '\0');
    env->GetByteArrayRegion(lines, 0, static_cast<jsize>(all.size()), reinterpret_cast<jbyte *>(all.data()));

    std::vector<std::vector<std::string>> entries;
    for (const std::string & line : split(all, '\n')) {
        entries.push_back(split(line, '\t'));
    }
    auto                                   words = std::make_unique<WordList>();
    std::vector<std::vector<const char *>> readings(entries.size());
    std::vector<mg_asr_list_word>          listed;
    for (size_t i = 0; i < entries.size(); ++i) {
        for (size_t k = 1; k < entries[i].size(); ++k) {
            readings[i].push_back(entries[i][k].c_str());
        }
        listed.push_back({ entries[i][0].c_str(), readings[i].data(), static_cast<int32_t>(readings[i].size()) });
        words->texts.push_back(entries[i][0]);
    }
    const auto status = mg_asr_word_list_new(listed.data(), static_cast<int32_t>(listed.size()), &words->list);
    if (status != MG_ASR_OK) {
        throw_engine(env, status, mg_asr_status_message(status));
        return 0;
    }
    return to_handle(words.release());
} catch (const std::bad_alloc &) {
    throw_engine(env, MG_ASR_OUT_OF_MEMORY, mg_asr_status_message(MG_ASR_OUT_OF_MEMORY));
    return 0;
}

jstring fingerprint(JNIEnv * env, jobject, jlong words) {
    return new_string(env, mg_asr_word_list_fingerprint(from_handle<WordList>(words)->list));
}

void free_word_list(JNIEnv *, jobject, jlong words) {
    delete from_handle<WordList>(words);
}

// words 는 0 이어도 된다.
void transcribe(JNIEnv * env, jobject, jlong engine, jstring wav_path, jstring language, jint style,
                jboolean rehears_missed, jlong start_sample, jlong words, jlong token, jobject target) {
    const Utf8 path(env, wav_path);
    const Utf8 spoken(env, language);
    Sink       sink{ env, target, from_handle<mg_asr_cancel_token>(token), from_handle<WordList>(words) };

    mg_asr_params params = mg_asr_default_params();
    params.language      = spoken.c_str();
    params.style         = static_cast<mg_asr_style>(style);
    params.rehear_missed = rehears_missed == JNI_TRUE;
    params.start_sample  = start_sample;
    params.cancel        = sink.cancel;
    params.on_piece      = on_piece;
    params.on_step       = on_step;
    params.user_data     = &sink;
    params.word_list     = sink.words != nullptr ? sink.words->list : nullptr;

    mg_asr_result * result = nullptr;
    const auto      status = mg_asr_transcribe_file(from_handle<mg_asr_engine>(engine), path.c_str(), &params, &result);
    // 밖의 encoder 가 실패한 까닭은 결과에만 있다. 상태 코드의 설명으로는 무엇이 잘못됐는지 알 수 없다.
    const std::string detail =
        status == MG_ASR_ENCODER_FAILED ? mg_asr_result_encoder(result).error : mg_asr_status_message(status);
    mg_asr_result_free(result);

    if (sink.failure != nullptr) {
        env->Throw(sink.failure);
        env->DeleteGlobalRef(sink.failure);
        return;
    }
    // 전사하지 못한 구간은 구간마다 표시해 넘겼다. 전사 자체는 끝까지 간 것이다.
    if (status != MG_ASR_OK && status != MG_ASR_TRUNCATED) {
        throw_engine(env, status, detail.c_str());
    }
}

}  // namespace

bool register_transcriber(JNIEnv * env) {
    jclass sink = env->FindClass("app/malgyeol/core/engine/jni/PieceSink");
    if (sink == nullptr) {
        return false;
    }
    g_on_piece = env->GetMethodID(sink, "onPiece", "(JJLjava/lang/String;[Ljava/lang/String;[J[ZZ)V");
    g_on_word_change = env->GetMethodID(sink, "onWordChange", "(Ljava/lang/String;Ljava/lang/String;IIIIF)V");
    g_on_chunk_end = env->GetMethodID(sink, "onChunkEnd", "(JJJD)V");
    g_on_step = env->GetMethodID(sink, "onStep", "(II)V");
    env->DeleteLocalRef(sink);
    jclass text = env->FindClass("java/lang/String");
    if (g_on_piece == nullptr || g_on_word_change == nullptr || g_on_chunk_end == nullptr || g_on_step == nullptr || text == nullptr) {
        return false;
    }
    g_string_class = static_cast<jclass>(env->NewGlobalRef(text));
    env->DeleteLocalRef(text);
    return register_natives(env, "app/malgyeol/core/engine/jni/AsrNative",
                            {
                                { "isAvailable", "(I)Z", reinterpret_cast<void *>(is_available) },
                                { "open", "(Ljava/lang/String;II)J", reinterpret_cast<void *>(open) },
                                { "openWithEncoder", "(Ljava/lang/String;JI)J",
                                  reinterpret_cast<void *>(open_with_encoder) },
                                { "close", "(J)V", reinterpret_cast<void *>(close) },
                                { "describe", "(J)[Ljava/lang/String;", reinterpret_cast<void *>(describe) },
                                { "newToken", "()J", reinterpret_cast<void *>(new_token) },
                                { "cancel", "(J)V", reinterpret_cast<void *>(cancel) },
                                { "freeToken", "(J)V", reinterpret_cast<void *>(free_token) },
                                { "newWordList", "([B)J", reinterpret_cast<void *>(new_word_list) },
                                { "fingerprint", "(J)Ljava/lang/String;", reinterpret_cast<void *>(fingerprint) },
                                { "freeWordList", "(J)V", reinterpret_cast<void *>(free_word_list) },
                                { "transcribe",
                                  "(JLjava/lang/String;Ljava/lang/String;IZJJJ"
                                  "Lapp/malgyeol/core/engine/jni/PieceSink;)V",
                                  reinterpret_cast<void *>(transcribe) },
                            });
}

}  // namespace mg::jni
