// 자주 쓰는 단어로 받을 수 있는 말인지를 app.malgyeol.core.engine.jni.WordNative 에 잇는다.
#include "jni_util.h"
#include "malgyeol_asr.h"

namespace mg::jni {
namespace {

// 단어와 발음은 받는 규칙이 같다.
jboolean is_usable(JNIEnv * env, jobject, jstring text) {
    const Utf8             held(env, text);
    const mg_asr_list_word word = { held.c_str(), nullptr, 0 };
    return mg_asr_list_word_valid(&word);
}

}  // namespace
}  // namespace mg::jni

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM * vm, void *) {
    JNIEnv * env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }
    const bool ok = mg::jni::register_natives(
        env, "app/malgyeol/core/engine/jni/WordNative",
        { { "isUsable", "(Ljava/lang/String;)Z", reinterpret_cast<void *>(mg::jni::is_usable) } });
    return ok ? JNI_VERSION_1_6 : JNI_ERR;
}
