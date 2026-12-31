// 화자 배정의 C ABI 를 app.malgyeol.core.engine.jni.AlignNative 에 잇는다.
#include "jni_util.h"
#include "malgyeol_align.h"

#include <cstdint>
#include <new>
#include <string>
#include <vector>

namespace mg::jni {
namespace {

bool failed(JNIEnv * env, mg_align_status status) {
    if (status == MG_ALIGN_OK) {
        return false;
    }
    throw_engine(env, status, mg_align_status_name(status));
    return true;
}

// times 는 단어마다 { start_ms, end_ms }.
jlong open(JNIEnv * env, jobject, jint speakers, jint frame_us, jobjectArray texts, jlongArray times) try {
    mg_align_config config;
    mg_align_default_config(&config);
    config.n_speakers = speakers;
    config.frame_us   = frame_us;

    const auto         count = static_cast<size_t>(env->GetArrayLength(texts));
    std::vector<jlong> flat(static_cast<size_t>(env->GetArrayLength(times)));
    if (flat.size() != count * 2) {
        failed(env, MG_ALIGN_INVALID_ARGUMENT);
        return 0;
    }
    env->GetLongArrayRegion(times, 0, static_cast<jsize>(flat.size()), flat.data());

    std::vector<Utf8> held;
    held.reserve(count);
    std::vector<mg_align_word> words;
    words.reserve(count);
    for (size_t i = 0; i < count; ++i) {
        auto text = static_cast<jstring>(env->GetObjectArrayElement(texts, static_cast<jsize>(i)));
        held.emplace_back(env, text);
        env->DeleteLocalRef(text);
        words.push_back({ held.back().c_str(), flat[i * 2], flat[i * 2 + 1] });
    }
    mg_align_session * session = nullptr;
    return failed(env, mg_align_open(&config, words.data(), count, &session)) ? 0 : to_handle(session);
} catch (const std::bad_alloc &) {
    failed(env, MG_ALIGN_OUT_OF_MEMORY);
    return 0;
}

void close(JNIEnv *, jobject, jlong session) {
    mg_align_close(from_handle<mg_align_session>(session));
}

void push_frames(JNIEnv * env, jobject, jlong session, jlong first_frame, jfloatArray probabilities, jint frames) {
    jfloat * data = env->GetFloatArrayElements(probabilities, nullptr);
    if (data == nullptr) {
        return;
    }
    const auto status = mg_align_push_frames(from_handle<mg_align_session>(session), first_frame, data,
                                             static_cast<size_t>(frames));
    env->ReleaseFloatArrayElements(probabilities, data, JNI_ABORT);
    failed(env, status);
}

jlong finish(JNIEnv * env, jobject, jlong session) {
    mg_align_result * result = nullptr;
    return failed(env, mg_align_finish(from_handle<mg_align_session>(session), &result)) ? 0 : to_handle(result);
}

void free_result(JNIEnv *, jobject, jlong result) {
    mg_align_result_free(from_handle<mg_align_result>(result));
}

jlongArray to_array(JNIEnv * env, const std::vector<jlong> & values) {
    auto out = env->NewLongArray(static_cast<jsize>(values.size()));
    if (out != nullptr) {
        env->SetLongArrayRegion(out, 0, static_cast<jsize>(values.size()), values.data());
    }
    return out;
}

// 단어마다 { speaker, uncertain, overlapped, other_speaker }. 확신 정도는 confidences 에 적는다.
jlongArray words(JNIEnv * env, jobject, jlong handle, jfloatArray confidences) try {
    const auto *        result = from_handle<mg_align_result>(handle);
    const size_t        count  = mg_align_result_word_count(result);
    std::vector<jlong>  flat;
    std::vector<jfloat> sure;
    flat.reserve(count * 4);
    sure.reserve(count);
    for (size_t i = 0; i < count; ++i) {
        const mg_align_word_speaker & word = *mg_align_result_word(result, i);
        flat.insert(flat.end(), { word.speaker, word.uncertain, word.overlapped, word.other_speaker });
        sure.push_back(word.confidence);
    }
    env->SetFloatArrayRegion(confidences, 0, static_cast<jsize>(count), sure.data());
    return env->ExceptionCheck() ? nullptr : to_array(env, flat);
} catch (const std::bad_alloc &) {
    failed(env, MG_ALIGN_OUT_OF_MEMORY);
    return nullptr;
}

// 발화마다 { speaker, first_word, word_count, uncertain_words, overlapped_words, start_ms, end_ms }.
jlongArray utterances(JNIEnv * env, jobject, jlong handle) try {
    const auto *       result = from_handle<mg_align_result>(handle);
    const size_t       count  = mg_align_result_utterance_count(result);
    std::vector<jlong> flat;
    flat.reserve(count * 7);
    for (size_t i = 0; i < count; ++i) {
        const mg_align_utterance & it = *mg_align_result_utterance(result, i);
        flat.insert(flat.end(), { it.speaker, it.first_word, it.word_count, it.uncertain_words, it.overlapped_words,
                                  it.start_ms, it.end_ms });
    }
    return to_array(env, flat);
} catch (const std::bad_alloc &) {
    failed(env, MG_ALIGN_OUT_OF_MEMORY);
    return nullptr;
}

}  // namespace
}  // namespace mg::jni

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM * vm, void *) {
    using namespace mg::jni;
    JNIEnv * env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK || !load_exceptions(env)) {
        return JNI_ERR;
    }
    const bool ok = register_natives(env, "app/malgyeol/core/engine/jni/AlignNative",
                                     {
                                         { "open", "(II[Ljava/lang/String;[J)J", reinterpret_cast<void *>(open) },
                                         { "close", "(J)V", reinterpret_cast<void *>(close) },
                                         { "pushFrames", "(JJ[FI)V", reinterpret_cast<void *>(push_frames) },
                                         { "finish", "(J)J", reinterpret_cast<void *>(finish) },
                                         { "freeResult", "(J)V", reinterpret_cast<void *>(free_result) },
                                         { "words", "(J[F)[J", reinterpret_cast<void *>(words) },
                                         { "utterances", "(J)[J", reinterpret_cast<void *>(utterances) },
                                     });
    return ok ? JNI_VERSION_1_6 : JNI_ERR;
}
