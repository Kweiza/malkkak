// NPU encoder 의 C ABI 를 app.malgyeol.core.engine.jni.NpuNative 에 잇는다.
//
// 라이브러리를 따로 둔다. ONNX Runtime 과 QNN 은 여기에만 걸려 있어, CPU 로 전사할 때는 메모리에 올라오지 않고
// 그것들을 올리지 못하는 기기에서도 CPU 전사는 된다.
#include "jni_util.h"
#include "malgyeol_npu_check.h"
#include "malgyeol_npu_encoder.h"

#include <memory>

namespace mg::jni {
namespace {

struct Npu {
    mg_npu_encoder * encoder = nullptr;
    mg_asr_encoder   host    = {};  // 전사 엔진에 넘길 것

    Npu() = default;
    ~Npu() { mg_npu_encoder_close(encoder); }
    Npu(const Npu &)             = delete;
    Npu & operator=(const Npu &) = delete;
};

jlong open(JNIEnv * env, jobject, jstring library_dir, jstring model_dir) {
    const Utf8                   libraries(env, library_dir);
    const Utf8                   model(env, model_dir);
    const mg_npu_encoder_options options = { libraries.c_str(), model.c_str(), nullptr, 0 };
    auto                         npu     = std::make_unique<Npu>();
    npu->encoder                         = mg_npu_encoder_open(&options);
    if (npu->encoder == nullptr) {
        throw_engine(env, MG_ASR_ENCODER_FAILED, mg_npu_last_error());
        return 0;
    }
    npu->host = mg_npu_encoder_for_asr(npu->encoder);
    return to_handle(npu.release());
}

jlong encoder(JNIEnv *, jobject, jlong npu) {
    return to_handle(&from_handle<Npu>(npu)->host);
}

// 맞았는지("right", "wrong")와 견준 값. 돌리지 못했으면 예외다.
jobjectArray check(JNIEnv * env, jobject, jlong npu, jbyteArray reference) {
    jbyte * bytes = env->GetByteArrayElements(reference, nullptr);
    if (bytes == nullptr) {
        return nullptr;
    }
    char       detail[512];
    const auto result = mg_npu_check(&from_handle<Npu>(npu)->host, bytes, static_cast<size_t>(env->GetArrayLength(reference)), detail, sizeof detail);
    env->ReleaseByteArrayElements(reference, bytes, JNI_ABORT);
    if (result == MG_NPU_CHECK_FAILED) {
        throw_engine(env, MG_ASR_ENCODER_FAILED, detail);
        return nullptr;
    }
    jobjectArray made = env->NewObjectArray(2, env->FindClass("java/lang/String"), nullptr);
    env->SetObjectArrayElement(made, 0, new_string(env, result == MG_NPU_CHECK_RIGHT ? "right" : "wrong"));
    env->SetObjectArrayElement(made, 1, new_string(env, detail));
    return made;
}

void close(JNIEnv *, jobject, jlong npu) {
    delete from_handle<Npu>(npu);
}

}  // namespace
}  // namespace mg::jni

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM * vm, void *) {
    JNIEnv * env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }
    using namespace mg::jni;
    const bool ok = load_exceptions(env) &&
                    register_natives(env, "app/malgyeol/core/engine/jni/NpuNative",
                                     {
                                         { "open", "(Ljava/lang/String;Ljava/lang/String;)J", reinterpret_cast<void *>(open) },
                                         { "encoder", "(J)J", reinterpret_cast<void *>(encoder) },
                                         { "check", "(J[B)[Ljava/lang/String;", reinterpret_cast<void *>(check) },
                                         { "close", "(J)V", reinterpret_cast<void *>(close) },
                                     });
    return ok ? JNI_VERSION_1_6 : JNI_ERR;
}
