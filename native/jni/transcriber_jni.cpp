// 전사 엔진의 C ABI 를 app.malgyeol.core.engine.jni.AsrNative 에 잇는다.
#include "engine_jni.h"
#include "jni_util.h"
#include "malgyeol_asr.h"

#include <vector>

namespace mg::jni {
namespace {

jmethodID g_on_piece     = nullptr;
jmethodID g_on_chunk_end = nullptr;
jclass    g_string_class = nullptr;

struct Sink {
    JNIEnv *              env;
    jobject               target;
    mg_asr_cancel_token * cancel;
    jthrowable            failure = nullptr;  // Kotlin 쪽이 던진 것. 전사가 멈춘 뒤 다시 던진다
};

// 한 구간의 글과 단어. 전사하지 못한 구간의 글은 되풀이된 말이라 넘기지 않는다.
struct Span {
    int64_t             begin_sample;
    int64_t             end_sample;
    const char *        text;
    const mg_asr_word * words;
    int32_t             word_count;
    bool                failed;
};

void send(Sink & sink, const Span & span) {
    JNIEnv *  env     = sink.env;
    jstring   text    = new_string(env, span.failed ? "" : span.text);
    auto      words   = env->NewObjectArray(span.word_count, g_string_class, nullptr);
    auto      times   = env->NewLongArray(span.word_count * 2);
    if (text == nullptr || words == nullptr || times == nullptr) {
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
    env->CallVoidMethod(sink.target, g_on_piece, static_cast<jlong>(span.begin_sample),
                        static_cast<jlong>(span.end_sample), text, words, times, static_cast<jboolean>(span.failed));
}

// 예외가 났으면 false.
bool deliver(Sink & sink, const Span & span) {
    if (sink.env->PushLocalFrame(8) != JNI_OK) {
        return false;
    }
    send(sink, span);
    sink.env->PopLocalFrame(nullptr);
    return !sink.env->ExceptionCheck();
}

// 다시 푼 조각은 토막마다 따로 넘긴다. 시각을 맞춘 토막과 못 맞춘 토막, 전사하지 못한 토막이 섞일 수 있다.
bool deliver_spans(Sink & sink, const mg_asr_piece & piece) {
    if (piece.parts == nullptr) {
        return deliver(sink, { piece.begin_sample, piece.end_sample, piece.text, piece.words, piece.word_count,
                               piece.truncated });
    }
    const mg_asr_word * words = piece.words;
    for (int32_t i = 0; i < piece.part_count; ++i) {
        const mg_asr_part & part = piece.parts[i];
        if (!deliver(sink, { part.begin_sample, part.end_sample, part.text, words, part.word_count, part.failed })) {
            return false;
        }
        words += part.word_count;
    }
    return true;
}

// 조각마다 전사를 부른 스레드에서 불린다. 이 함수가 돌아가야 다음 조각을 시작하므로, 받는 쪽은
// 저장을 마치고 식을 때까지 기다린 뒤 돌아오면 된다.
void on_piece(const mg_asr_piece * piece, void * user_data) {
    Sink & sink = *static_cast<Sink *>(user_data);
    if (sink.failure != nullptr) {
        return;
    }
    JNIEnv * env = sink.env;
    if (deliver_spans(sink, *piece)) {
        env->CallVoidMethod(sink.target, g_on_chunk_end, static_cast<jlong>(piece->end_sample));
    }
    if (env->ExceptionCheck()) {
        const jthrowable thrown = env->ExceptionOccurred();
        env->ExceptionClear();
        sink.failure = static_cast<jthrowable>(env->NewGlobalRef(thrown));
        env->DeleteLocalRef(thrown);
        mg_asr_cancel(sink.cancel);
    }
}

jboolean is_available(JNIEnv *, jobject, jint backend) {
    return mg_asr_backend_available(static_cast<mg_asr_backend>(backend));
}

jlong open(JNIEnv * env, jobject, jstring model_path, jint backend, jint threads) {
    const Utf8      path(env, model_path);
    mg_asr_engine * engine = nullptr;
    const auto      status = mg_asr_open(path.c_str(), static_cast<mg_asr_backend>(backend), threads, &engine);
    if (status != MG_ASR_OK) {
        throw_engine(env, status, mg_asr_status_message(status));
        return 0;
    }
    return to_handle(engine);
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

// { nodes_cpu, nodes_accelerator, matmul_accelerator_ratio }
jdoubleArray transcribe(JNIEnv * env, jobject, jlong engine, jstring wav_path, jstring language, jint style,
                        jlong start_sample, jstring scratch_dir, jlong token, jobject target) {
    const Utf8 path(env, wav_path);
    const Utf8 spoken(env, language);
    const Utf8 scratch(env, scratch_dir);
    Sink       sink{ env, target, from_handle<mg_asr_cancel_token>(token) };

    mg_asr_params params = mg_asr_default_params();
    params.language      = spoken.c_str();
    params.style         = static_cast<mg_asr_style>(style);
    params.start_sample  = start_sample;
    params.scratch_dir   = scratch.c_str();
    params.cancel        = sink.cancel;
    params.on_piece      = on_piece;
    params.user_data     = &sink;

    mg_asr_result * result = nullptr;
    const auto      status = mg_asr_transcribe_file(from_handle<mg_asr_engine>(engine), path.c_str(), &params, &result);
    const mg_asr_stats stats = mg_asr_result_stats(result);
    mg_asr_result_free(result);

    if (sink.failure != nullptr) {
        env->Throw(sink.failure);
        env->DeleteGlobalRef(sink.failure);
        return nullptr;
    }
    // 전사하지 못한 구간은 구간마다 표시해 넘겼다. 전사 자체는 끝까지 간 것이다.
    if (status != MG_ASR_OK && status != MG_ASR_TRUNCATED) {
        throw_engine(env, status, mg_asr_status_message(status));
        return nullptr;
    }
    const jdouble values[] = { static_cast<jdouble>(stats.nodes_cpu), static_cast<jdouble>(stats.nodes_accelerator),
                               stats.matmul_accelerator_ratio };
    auto          out      = env->NewDoubleArray(3);
    if (out != nullptr) {
        env->SetDoubleArrayRegion(out, 0, 3, values);
    }
    return out;
}

}  // namespace

bool register_transcriber(JNIEnv * env) {
    jclass sink = env->FindClass("app/malgyeol/core/engine/jni/PieceSink");
    if (sink == nullptr) {
        return false;
    }
    g_on_piece = env->GetMethodID(sink, "onPiece", "(JJLjava/lang/String;[Ljava/lang/String;[JZ)V");
    g_on_chunk_end = env->GetMethodID(sink, "onChunkEnd", "(J)V");
    env->DeleteLocalRef(sink);
    jclass text = env->FindClass("java/lang/String");
    if (g_on_piece == nullptr || g_on_chunk_end == nullptr || text == nullptr) {
        return false;
    }
    g_string_class = static_cast<jclass>(env->NewGlobalRef(text));
    env->DeleteLocalRef(text);
    return register_natives(env, "app/malgyeol/core/engine/jni/AsrNative",
                            {
                                { "isAvailable", "(I)Z", reinterpret_cast<void *>(is_available) },
                                { "open", "(Ljava/lang/String;II)J", reinterpret_cast<void *>(open) },
                                { "close", "(J)V", reinterpret_cast<void *>(close) },
                                { "describe", "(J)[Ljava/lang/String;", reinterpret_cast<void *>(describe) },
                                { "newToken", "()J", reinterpret_cast<void *>(new_token) },
                                { "cancel", "(J)V", reinterpret_cast<void *>(cancel) },
                                { "freeToken", "(J)V", reinterpret_cast<void *>(free_token) },
                                { "transcribe",
                                  "(JLjava/lang/String;Ljava/lang/String;IJLjava/lang/String;J"
                                  "Lapp/malgyeol/core/engine/jni/PieceSink;)[D",
                                  reinterpret_cast<void *>(transcribe) },
                            });
}

}  // namespace mg::jni
