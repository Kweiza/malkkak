#include "jni_util.h"

#include <cstdint>

namespace mg::jni {

namespace {

constexpr char16_t kReplacement = 0xFFFD;

jclass    g_engine_exception      = nullptr;
jmethodID g_engine_exception_init = nullptr;
jclass    g_illegal_argument      = nullptr;

// 이어지는 바이트까지 온전한 글자 하나를 읽는다. 깨졌으면 한 바이트만 건너뛰고 false.
bool decode(const unsigned char *& at, char32_t & out) {
    const unsigned char lead = *at;
    int                 rest = 0;
    char32_t            code = 0;
    char32_t            least = 0;
    if (lead < 0x80) {
        code = lead;
    } else if (lead >= 0xC2 && lead <= 0xDF) {
        rest  = 1;
        code  = lead & 0x1Fu;
        least = 0x80;
    } else if ((lead & 0xF0u) == 0xE0) {
        rest  = 2;
        code  = lead & 0x0Fu;
        least = 0x800;
    } else if (lead >= 0xF0 && lead <= 0xF4) {
        rest  = 3;
        code  = lead & 0x07u;
        least = 0x10000;
    } else {
        ++at;
        return false;
    }
    for (int i = 1; i <= rest; ++i) {
        if ((at[i] & 0xC0u) != 0x80) {  // 글의 끝(0)도 여기서 걸린다
            ++at;
            return false;
        }
        code = (code << 6) | (at[i] & 0x3Fu);
    }
    if (code < least || code > 0x10FFFF || (code >= 0xD800 && code <= 0xDFFF)) {
        ++at;
        return false;
    }
    at += rest + 1;
    out = code;
    return true;
}

void append_utf8(std::string & out, char32_t code) {
    if (code < 0x80) {
        out.push_back(static_cast<char>(code));
    } else if (code < 0x800) {
        out.push_back(static_cast<char>(0xC0 | (code >> 6)));
        out.push_back(static_cast<char>(0x80 | (code & 0x3F)));
    } else if (code < 0x10000) {
        out.push_back(static_cast<char>(0xE0 | (code >> 12)));
        out.push_back(static_cast<char>(0x80 | ((code >> 6) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | (code & 0x3F)));
    } else {
        out.push_back(static_cast<char>(0xF0 | (code >> 18)));
        out.push_back(static_cast<char>(0x80 | ((code >> 12) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | ((code >> 6) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | (code & 0x3F)));
    }
}

jclass global_class(JNIEnv * env, const char * name) {
    jclass local = env->FindClass(name);
    if (local == nullptr) {
        return nullptr;
    }
    auto global = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    return global;
}

}  // namespace

std::u16string to_utf16(const char * utf8) {
    std::u16string out;
    const auto *   at = reinterpret_cast<const unsigned char *>(utf8 != nullptr ? utf8 : "");
    while (*at != 0) {
        char32_t code = 0;
        if (!decode(at, code)) {
            out.push_back(kReplacement);
        } else if (code < 0x10000) {
            out.push_back(static_cast<char16_t>(code));
        } else {
            code -= 0x10000;
            out.push_back(static_cast<char16_t>(0xD800 + (code >> 10)));
            out.push_back(static_cast<char16_t>(0xDC00 + (code & 0x3FF)));
        }
    }
    return out;
}

jstring new_string(JNIEnv * env, const char * utf8) {
    const std::u16string text = to_utf16(utf8);
    static_assert(sizeof(jchar) == sizeof(char16_t));
    return env->NewString(reinterpret_cast<const jchar *>(text.data()), static_cast<jsize>(text.size()));
}

Utf8::Utf8(JNIEnv * env, jstring text) : is_null_(text == nullptr) {
    if (is_null_) {
        return;
    }
    const jsize   length = env->GetStringLength(text);
    const jchar * chars  = env->GetStringChars(text, nullptr);
    if (chars == nullptr) {
        is_null_ = true;
        return;
    }
    for (jsize i = 0; i < length; ++i) {
        char32_t code = chars[i];
        if (code >= 0xD800 && code <= 0xDBFF && i + 1 < length && (chars[i + 1] & 0xFC00) == 0xDC00) {
            code = 0x10000 + ((code - 0xD800) << 10) + (chars[++i] - 0xDC00u);
        } else if (code >= 0xD800 && code <= 0xDFFF) {
            code = kReplacement;
        }
        append_utf8(text_, code);
    }
    env->ReleaseStringChars(text, chars);
}

void throw_engine(JNIEnv * env, int code, const char * detail) {
    if (env->ExceptionCheck()) {
        return;
    }
    jstring message   = new_string(env, detail);
    auto    exception = static_cast<jthrowable>(
        env->NewObject(g_engine_exception, g_engine_exception_init, static_cast<jint>(code), message));
    if (exception != nullptr) {
        env->Throw(exception);
    }
}

void * direct_buffer(JNIEnv * env, jobject buffer, size_t needed) {
    void * address = buffer != nullptr ? env->GetDirectBufferAddress(buffer) : nullptr;
    if (address == nullptr || static_cast<uint64_t>(env->GetDirectBufferCapacity(buffer)) < needed) {
        env->ThrowNew(g_illegal_argument, "직접 버퍼가 아니거나 모자란다");
        return nullptr;
    }
    return address;
}

bool register_natives(JNIEnv * env, const char * class_name, const std::vector<JNINativeMethod> & methods) {
    jclass owner = env->FindClass(class_name);
    if (owner == nullptr) {
        return false;
    }
    const bool ok = env->RegisterNatives(owner, methods.data(), static_cast<jint>(methods.size())) == JNI_OK;
    env->DeleteLocalRef(owner);
    return ok;
}

bool load_exceptions(JNIEnv * env) {
    g_engine_exception = global_class(env, "app/malgyeol/core/engine/jni/NativeEngineException");
    g_illegal_argument = global_class(env, "java/lang/IllegalArgumentException");
    if (g_engine_exception == nullptr || g_illegal_argument == nullptr) {
        return false;
    }
    g_engine_exception_init = env->GetMethodID(g_engine_exception, "<init>", "(ILjava/lang/String;)V");
    return g_engine_exception_init != nullptr;
}

}  // namespace mg::jni
