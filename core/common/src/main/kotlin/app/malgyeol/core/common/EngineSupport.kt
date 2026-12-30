package app.malgyeol.core.common

/** 이 휴대폰에서 전사와 화자 나누기를 할 수 있는가. 못 하면 녹음하고 듣고 내보내기만 된다. 무엇이 있어야 하는지는 엔진만 안다. */
fun interface EngineSupport {
    /** 앱이 켜져 있는 동안 달라지지 않는다. */
    fun canTranscribe(): Boolean
}
