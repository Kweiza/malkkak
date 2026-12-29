// JNI 층이 함께 쓰는 작은 도구. 엔진의 C ABI 를 Kotlin 으로 옮기는 일 말고는 하지 않는다.
#pragma once

#include <jni.h>

#include <cstddef>
#include <string>
#include <vector>

namespace mg::jni {

// 엔진이 준 UTF-8 을 UTF-16 으로 바꾼다. 깨진 바이트는 U+FFFD 가 된다. NewStringUTF 는 변형 UTF-8 을
// 받으므로 4바이트 글자나 잘린 글자가 오면 앱이 죽는다.
std::u16string to_utf16(const char * utf8);

jstring new_string(JNIEnv * env, const char * utf8);

// Kotlin 문자열을 진짜 UTF-8 로 빌린다. null 이면 c_str() 도 nullptr 다.
class Utf8 {
public:
    Utf8(JNIEnv * env, jstring text);
    const char * c_str() const { return is_null_ ? nullptr : text_.c_str(); }

private:
    std::string text_;
    bool        is_null_;
};

// NativeEngineException(code, detail) 을 던진 상태로 만든다. 부른 쪽은 바로 돌아가야 한다.
void throw_engine(JNIEnv * env, int code, const char * detail);

// 직접 버퍼의 주소. 직접 버퍼가 아니거나 needed 바이트보다 작으면 예외를 던진 상태로 nullptr 를 준다.
void * direct_buffer(JNIEnv * env, jobject buffer, size_t needed);

// 예외 클래스를 찾고 함수를 등록한다. JNI_OnLoad 에서만 부른다.
bool register_natives(JNIEnv * env, const char * class_name, const std::vector<JNINativeMethod> & methods);
bool load_exceptions(JNIEnv * env);

template <typename T>
jlong to_handle(T * pointer) {
    return reinterpret_cast<jlong>(pointer);
}

template <typename T>
T * from_handle(jlong handle) {
    return reinterpret_cast<T *>(handle);
}

}  // namespace mg::jni
