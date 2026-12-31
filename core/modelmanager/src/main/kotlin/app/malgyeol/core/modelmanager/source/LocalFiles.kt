package app.malgyeol.core.modelmanager.source

import java.io.FileInputStream
import java.io.IOException

/** 사용자가 고른 파일의 이름과 크기. 크기를 알 수 없으면 null. */
data class PickedFile(val name: String, val size: Long?)

/** 사용자가 시스템 파일 화면에서 고른 파일. */
interface LocalFiles {
    @Throws(IOException::class)
    fun describe(uri: String): PickedFile

    @Throws(IOException::class)
    fun open(uri: String): FileInputStream

    /** 앱이 다시 떠도 같은 파일을 읽을 수 있게 권한을 붙잡는다. */
    fun hold(uri: String)

    fun release(uri: String)
}
