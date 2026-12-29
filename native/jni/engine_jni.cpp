#include "engine_jni.h"
#include "jni_util.h"

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM * vm, void *) {
    JNIEnv * env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }
    const bool ok = mg::jni::load_exceptions(env) && mg::jni::register_transcriber(env) &&
                    mg::jni::register_diarizer(env);
    return ok ? JNI_VERSION_1_6 : JNI_ERR;
}
