package app.malgyeol.core.engine

import app.malgyeol.core.engine.jni.WordNative
import app.malgyeol.core.inference.ListedWordCheck
import javax.inject.Inject

/** 엔진 프로세스를 띄우지 않고 앱 본체에서 바로 묻는다. */
internal class NativeListedWordCheck @Inject constructor() : ListedWordCheck {
    override fun isUsable(text: String): Boolean = WordNative.isUsable(text)
}
