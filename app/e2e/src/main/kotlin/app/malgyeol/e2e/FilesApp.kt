package app.malgyeol.e2e

import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import java.util.regex.Pattern

/** 가져올 파일이나 저장할 자리를 고르는 시스템의 파일 앱. 저장하면 「다운로드」 에 들어간다. */
class FilesApp(private val app: MalgyeolRobot) {
    val pkg: Pattern = Pattern.compile(".*documentsui")
    val saveButton: BySelector = By.text(Pattern.compile("(?i)save|저장")).pkg(pkg)

    /** 고르다 실패하면 이 화면이 남아 다음 시험을 가린다. */
    fun close() = listOf("com.google.android.documentsui", "com.android.documentsui").forEach { app.shell("am force-stop $it") }

    /**
     * 앱이 붙인 이름이 [given] 인지 보고 [name] 으로 바꿔 저장한다. 사용자가 전에 내보낸 같은 이름의 파일을 시험이 지우지 않게 한다.
     * 화면을 돌리면 파일 앱이 바꾼 이름을 잊으므로 저장하기 바로 전에 바꾼다.
     */
    fun saveAs(name: String, given: String) {
        app.on(By.clazz("android.widget.EditText").text(given).pkg(pkg)) { it.text = name }
        app.tap(saveButton)
    }

    // 아래의 이름은 셸 명령에 그대로 들어가므로 빈칸이 없어야 한다.

    fun has(name: String): Boolean = name in app.shell("ls $DOWNLOADS").lines()

    fun read(name: String): String = app.shell("cat $DOWNLOADS/$name")

    /** 파일만 지우면 미디어 목록에 이름이 남아 다음 시험이 같은 이름의 파일을 만들지 못한다. 목록에서 지우면 파일도 함께 지워진다. */
    fun remove(vararg names: String) = names.forEach {
        app.shell("content delete --uri content://media/external/file --where _data='$DOWNLOADS/$it'")
    }

    private companion object {
        const val DOWNLOADS = "/storage/emulated/0/Download"
    }
}
