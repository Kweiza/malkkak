// 시험 앱의 JNI. 명령줄 도구와 같은 run_chain 을 앱 프로세스 안에서 부른다.
#include <jni.h>

#include <stdexcept>

#include "../cli/chain.hpp"

extern "C" JNIEXPORT jint JNICALL Java_app_malgyeol_npuprobe_Probe_run(JNIEnv *env, jobject self, jobjectArray arguments) {
    const jmethodID say = env->GetMethodID(env->GetObjectClass(self), "say", "(Ljava/lang/String;)V");
    const auto report = [&](const std::string &line) {
        jstring text = env->NewStringUTF(line.c_str());
        env->CallVoidMethod(self, say, text);
        env->DeleteLocalRef(text);
    };
    std::vector<std::string> list;
    for (jsize i = 0; i < env->GetArrayLength(arguments); ++i) {
        auto text = static_cast<jstring>(env->GetObjectArrayElement(arguments, i));
        const char *chars = env->GetStringUTFChars(text, nullptr);
        list.emplace_back(chars);
        env->ReleaseStringUTFChars(text, chars);
        env->DeleteLocalRef(text);
    }
    try {
        return run_chain(parse_chain(list), report);
    } catch (const std::invalid_argument &error) {
        report(error.what());
        return 2;
    }
}
