package app.malgyeol.core.engine

import app.malgyeol.core.common.EngineSupport
import app.malgyeol.core.engine.jni.CpuNative
import javax.inject.Inject

/** 엔진 프로세스를 띄우지 않고 앱 본체에서 바로 묻는다. */
internal class NativeEngineSupport @Inject constructor() : EngineSupport {
    override fun canTranscribe(): Boolean = CpuNative.isSupported()
}
