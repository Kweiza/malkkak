#pragma once

#include <jni.h>

namespace mg::jni {

bool register_transcriber(JNIEnv * env);
bool register_diarizer(JNIEnv * env);

}  // namespace mg::jni
