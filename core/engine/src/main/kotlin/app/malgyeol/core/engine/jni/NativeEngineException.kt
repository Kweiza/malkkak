package app.malgyeol.core.engine.jni

/** 엔진의 C ABI 가 돌려준 상태 코드. 코드의 뜻은 엔진마다 다르다. */
internal class NativeEngineException(val code: Int, detail: String?) : RuntimeException(detail)
