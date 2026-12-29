// 화자 분리 엔진의 C ABI 를 app.malgyeol.core.engine.jni.DiarNative 에 잇는다.
#include "engine_jni.h"
#include "jni_util.h"
#include "malgyeol_diar.h"

#include <string>

namespace mg::jni {
namespace {

bool failed(JNIEnv * env, mg_diar_status status) {
    if (status == MG_DIAR_OK) {
        return false;
    }
    throw_engine(env, status, mg_diar_last_error());
    return true;
}

jlong open_model(JNIEnv * env, jobject, jstring model_path) {
    const Utf8      path(env, model_path);
    mg_diar_model * model = nullptr;
    return failed(env, mg_diar_model_open(path.c_str(), &model)) ? 0 : to_handle(model);
}

void close_model(JNIEnv *, jobject, jlong model) {
    mg_diar_model_close(from_handle<mg_diar_model>(model));
}

// { source_revision, weight_type, runtime }
jobjectArray describe(JNIEnv * env, jobject, jlong model) {
    mg_diar_model_info info = {};
    if (failed(env, mg_diar_model_get_info(from_handle<mg_diar_model>(model), &info))) {
        return nullptr;
    }
    jclass text = env->FindClass("java/lang/String");
    auto   out  = text != nullptr ? env->NewObjectArray(3, text, nullptr) : nullptr;
    if (out != nullptr) {
        env->SetObjectArrayElement(out, 0, new_string(env, info.source_revision));
        env->SetObjectArrayElement(out, 1, new_string(env, info.weight_type));
        // 전사와 함께 쓰는 ggml 의 판. 화자 분리 헤더에는 런타임을 묻는 함수가 없다.
        env->SetObjectArrayElement(out, 2, new_string(env, "malgyeol_diar, ggml of transcribe.cpp (" MG_RUNTIME_COMMIT ")"));
    }
    return out;
}

// { sample_rate, n_speakers, samples_per_frame }
jintArray layout(JNIEnv * env, jobject, jlong model) {
    mg_diar_model_info info = {};
    if (failed(env, mg_diar_model_get_info(from_handle<mg_diar_model>(model), &info))) {
        return nullptr;
    }
    const jint values[] = { info.sample_rate, info.n_speakers, info.samples_per_frame };
    auto       out      = env->NewIntArray(3);
    if (out != nullptr) {
        env->SetIntArrayRegion(out, 0, 3, values);
    }
    return out;
}

// 상태를 되살릴 때 같아야 하는 값들. 스레드 수는 상관없어 넣지 않는다.
jstring describe_preset(JNIEnv * env, jobject, jint preset) {
    mg_diar_config config = {};
    if (failed(env, mg_diar_preset_config(static_cast<mg_diar_preset>(preset), &config))) {
        return nullptr;
    }
    const std::string text = "cache=" + std::to_string(config.speaker_cache_frames) +
                             ",fifo=" + std::to_string(config.fifo_frames) +
                             ",chunk=" + std::to_string(config.chunk_frames) +
                             ",right=" + std::to_string(config.right_context_frames) +
                             ",period=" + std::to_string(config.cache_update_period);
    return new_string(env, text.c_str());
}

jlong open_session(JNIEnv * env, jobject, jlong model, jint preset, jint threads) {
    mg_diar_config config = {};
    if (failed(env, mg_diar_preset_config(static_cast<mg_diar_preset>(preset), &config))) {
        return 0;
    }
    config.n_threads          = threads;
    mg_diar_session * session = nullptr;
    return failed(env, mg_diar_session_open(from_handle<mg_diar_model>(model), &config, &session)) ? 0
                                                                                                   : to_handle(session);
}

void close_session(JNIEnv *, jobject, jlong session) {
    mg_diar_session_close(from_handle<mg_diar_session>(session));
}

void push(JNIEnv * env, jobject, jlong session, jobject pcm, jint samples) {
    const void * data = direct_buffer(env, pcm, static_cast<size_t>(samples) * sizeof(float));
    if (data != nullptr) {
        failed(env, mg_diar_push_f32(from_handle<mg_diar_session>(session), static_cast<const float *>(data),
                                     static_cast<size_t>(samples), nullptr));
    }
}

void flush(JNIEnv * env, jobject, jlong session) {
    failed(env, mg_diar_flush(from_handle<mg_diar_session>(session)));
}

jlong samples_accepted(JNIEnv *, jobject, jlong session) {
    return mg_diar_samples_accepted(from_handle<mg_diar_session>(session));
}

jlong frames_available(JNIEnv *, jobject, jlong session) {
    return mg_diar_frames_available(from_handle<mg_diar_session>(session));
}

// 꺼낸 프레임 수를 돌려주고 첫 프레임 번호를 first[0] 에 적는다.
jint read_frames(JNIEnv * env, jobject, jlong session, jobject probabilities, jint capacity_frames, jint speakers,
                 jlongArray first) {
    void * data = direct_buffer(env, probabilities,
                                static_cast<size_t>(capacity_frames) * static_cast<size_t>(speakers) * sizeof(float));
    if (data == nullptr) {
        return 0;
    }
    int64_t first_frame = 0;
    size_t  frames      = 0;
    if (failed(env, mg_diar_read_frames(from_handle<mg_diar_session>(session), static_cast<float *>(data),
                                        static_cast<size_t>(capacity_frames), &first_frame, &frames))) {
        return 0;
    }
    const jlong value = first_frame;
    env->SetLongArrayRegion(first, 0, 1, &value);
    return static_cast<jint>(frames);
}

jint state_size(JNIEnv * env, jobject, jlong session) {
    size_t bytes = 0;
    return failed(env, mg_diar_state_size(from_handle<mg_diar_session>(session), &bytes)) ? 0
                                                                                          : static_cast<jint>(bytes);
}

jint save_state(JNIEnv * env, jobject, jlong session, jobject buffer, jint capacity) {
    void * data  = direct_buffer(env, buffer, static_cast<size_t>(capacity));
    size_t bytes = 0;
    if (data == nullptr || failed(env, mg_diar_state_save(from_handle<mg_diar_session>(session), data,
                                                          static_cast<size_t>(capacity), &bytes))) {
        return 0;
    }
    return static_cast<jint>(bytes);
}

void load_state(JNIEnv * env, jobject, jlong session, jobject buffer, jint bytes) {
    const void * data = direct_buffer(env, buffer, static_cast<size_t>(bytes));
    if (data != nullptr) {
        failed(env, mg_diar_state_load(from_handle<mg_diar_session>(session), data, static_cast<size_t>(bytes)));
    }
}

void cancel(JNIEnv *, jobject, jlong session) {
    mg_diar_cancel(from_handle<mg_diar_session>(session));
}

}  // namespace

bool register_diarizer(JNIEnv * env) {
    return register_natives(
        env, "app/malgyeol/core/engine/jni/DiarNative",
        {
            { "openModel", "(Ljava/lang/String;)J", reinterpret_cast<void *>(open_model) },
            { "closeModel", "(J)V", reinterpret_cast<void *>(close_model) },
            { "describe", "(J)[Ljava/lang/String;", reinterpret_cast<void *>(describe) },
            { "layout", "(J)[I", reinterpret_cast<void *>(layout) },
            { "describePreset", "(I)Ljava/lang/String;", reinterpret_cast<void *>(describe_preset) },
            { "openSession", "(JII)J", reinterpret_cast<void *>(open_session) },
            { "closeSession", "(J)V", reinterpret_cast<void *>(close_session) },
            { "push", "(JLjava/nio/ByteBuffer;I)V", reinterpret_cast<void *>(push) },
            { "flush", "(J)V", reinterpret_cast<void *>(flush) },
            { "samplesAccepted", "(J)J", reinterpret_cast<void *>(samples_accepted) },
            { "framesAvailable", "(J)J", reinterpret_cast<void *>(frames_available) },
            { "readFrames", "(JLjava/nio/ByteBuffer;II[J)I", reinterpret_cast<void *>(read_frames) },
            { "stateSize", "(J)I", reinterpret_cast<void *>(state_size) },
            { "saveState", "(JLjava/nio/ByteBuffer;I)I", reinterpret_cast<void *>(save_state) },
            { "loadState", "(JLjava/nio/ByteBuffer;I)V", reinterpret_cast<void *>(load_state) },
            { "cancel", "(J)V", reinterpret_cast<void *>(cancel) },
        });
}

}  // namespace mg::jni
