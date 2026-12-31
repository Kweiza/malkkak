package app.malgyeol.e2e

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.util.regex.Pattern

/** 앱이 쓰는 모델의 id. */
const val ASR_MODEL = "asr-q8_0"
const val DIAR_MODEL = "diar-bf16"

/** 사용자가 하는 동작을 이름으로 부른다. 화면 글이 바뀌면 여기만 고친다. */
class MalgyeolRobot {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    val device: UiDevice = UiDevice.getInstance(instrumentation)
    val packageName: String =
        InstrumentationRegistry.getArguments().getString("targetPackage") ?: "app.malgyeol.debug"

    init {
        // 녹음 화면은 시계와 파형이 늘 움직여 「멈춤」이 오지 않는다. 멈추기를 기다리지 않고 찾는 것이 나타날 때까지만 기다린다.
        Configurator.getInstance().setWaitForIdleTimeout(0)
    }

    val isEmulator: Boolean by lazy { shell("getprop ro.boot.qemu") == "1" }

    /** 나온 것을 다 받아 한 번에 글자로 푼다. UiDevice 의 것은 512바이트씩 끊어 풀어 경계에 걸린 한글이 깨진다. */
    fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }.decodeToString().trim()

    // ---- 앱 ----

    fun launch() {
        val intent = checkNotNull(instrumentation.context.packageManager.getLaunchIntentForPackage(packageName)) {
            "$packageName 이 설치되어 있지 않다"
        }
        instrumentation.context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        awaitWindow()
    }

    /** 모델이 없는 앱을 연다. 받자고 먼저 묻는 판에서는 나중에 받기로 한다. */
    fun launchWithoutModels() {
        launch()
        if (canDownload) declineModels()
    }

    /** 「모델 설치」를 누르면 받을 수 있는 판은 받자고 묻고, 아닌 판은 파일을 고르는 모델 관리로 간다. 보고 돌아온다. */
    fun visitModelInstall() {
        tapText("모델 설치")
        if (canDownload) return declineModels()
        seeText("모델 관리")
        device.pressBack()
    }

    private fun declineModels() {
        tapText("나중에")
        gone(By.text("나중에"))
    }

    /** 인터넷을 쓰는 판(online)이다. */
    private val canDownload: Boolean by lazy {
        val asked = instrumentation.context.packageManager.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS).requestedPermissions
        Manifest.permission.INTERNET in asked.orEmpty()
    }

    /** 막 켠 기기에서 처음 여는 앱은 몇십 초가 걸리기도 한다. */
    private fun awaitWindow() = on(By.pkg(packageName), LAUNCH_TIMEOUT_MILLIS) {}

    /** 다른 앱이 내부 화면의 주소를 알고 바로 열려고 하는 경우. 시험 앱은 실제로 다른 앱이다. */
    fun openInternalRoute(route: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("android-app://androidx.navigation/$route"))
            .setClassName(packageName, "app.malgyeol.MainActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        instrumentation.context.startActivity(intent)
        awaitWindow()
    }

    fun forceStop() {
        shell("am force-stop $packageName")
        repeat(50) {
            if (shell("pidof $packageName").isEmpty()) return
            Thread.sleep(100)
        }
        throw AssertionError("앱이 죽지 않았다")
    }

    /**
     * 시험용 앱의 녹음과 DB 를 비운다. 실제로 쓰는 app.malgyeol 에서는 아무것도 하지 않는다.
     *
     * 첫 실행 안내는 이미 본 것으로 두고 [models] 를 심는다. 언제 뜰지 모르는 창이 누르려는 단추를 가리지 않게 한다.
     *
     * `pm clear` 는 쓰지 않는다. 시스템이 1초쯤 뒤에 최근 작업을 지우면서 그 사이 새로 연 앱까지 끈다.
     */
    fun clearTestData(models: List<String> = emptyList()) {
        if (!packageName.endsWith(".debug")) return
        forceStop()
        shell("run-as $packageName rm -rf files databases")
        // 모델을 심어 둔 되는 휴대폰에서 「빠른 전사」를 권하는 창이 화면을 가리지 않게, 이미 물어본 것으로 둔다.
        turnOn("models", "guide_seen", "wants_optional")
        models.forEach(::seedModel)
    }

    /** 설정 파일 [store] 를 [keys] 만 켜진 것으로 바꾼다. 앱을 열기 전에 부른다. */
    fun turnOn(store: String, vararg keys: String) =
        writeAppFile("files/datastore/$store.preferences_pb", keys.joinToString("") { settingsEntry(it, "\b\u0001") })

    /** DataStore 가 저장하는 꼴(protobuf) 그대로다. [value] 는 값의 종류와 값, 두 글자다. */
    private fun settingsEntry(key: String, value: String): String {
        val entry = "\n${key.length.toChar()}$key\u0012\u0002$value"
        return "\n${entry.length.toChar()}$entry"
    }

    /** 새 버전을 아주 오래전에 물은 것으로 바꾼다. 나머지는 그대로 둔다. 앱이 꺼져 있을 때만 부른다. */
    fun makeUpdateCheckDue() {
        // 같은 이름이 또 나오면 뒤에 나온 것이 이긴다.
        writeAppFile("files/entry", settingsEntry("asked_at", "\u0020\u0000"))
        writeAppFile("files/append.sh", "cat files/entry >> files/datastore/update.preferences_pb")
        shell("run-as $packageName sh files/append.sh")
    }

    /** 녹음이 하나도 없는 앱을 열 수 있게 기기를 갖춘다. 앱은 열지 않는다. */
    fun prepare(models: List<String> = listOf(ASR_MODEL, DIAR_MODEL)) {
        clearTestData(models)
        device.wakeUp()
        shell("wm dismiss-keyguard")
        // 앞 시험이 알림창을 연 채 실패했을 수 있다.
        shell("cmd statusbar collapse")
        // 새 에뮬레이터의 키보드는 펜으로 써 보라는 창을 띄워 입력창을 가린다.
        if (isEmulator) shell("settings put secure stylus_handwriting_enabled 0")
        grantPermissions()
    }

    /** 시험용 앱의 자료에 파일을 쓴다. 셸을 거치지 않아 내용이 그대로 들어간다. */
    fun writeAppFile(path: String, text: String) = writeAppFile(path, text.toByteArray())

    fun writeAppFile(path: String, bytes: ByteArray) {
        shell("run-as $packageName mkdir -p ${path.substringBeforeLast('/')}")
        val (output, input) = instrumentation.uiAutomation.executeShellCommandRw("run-as $packageName tee $path")
        ParcelFileDescriptor.AutoCloseOutputStream(input).use { it.write(bytes) }
        ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
    }

    /**
     * [id] 모델을 설치한 것처럼 보이게 한다. 파일은 비어 있다시피 해서 엔진은 열지 못한다. 앱을 열기 전에 부른다.
     *
     * 앱은 증서와 파일의 크기, 고친 때가 맞으면 설치된 것으로 본다.
     */
    fun seedModel(id: String) {
        val folder = "files/models/$id/seeded"
        writeAppFile("$folder/model.gguf", "시험")
        shell("run-as $packageName touch -d @$SEEDED_AT $folder/model.gguf")
        val size = "시험".toByteArray().size
        writeAppFile(
            "$folder/receipt.json",
            """{"id":"$id","revision":"시험","precision":"시험","name":"model.gguf","size":$size,"sha256":"시험",""" +
                """"lastModified":${SEEDED_AT}000,"installedAt":${SEEDED_AT}000}""",
        )
    }

    /** 앱을 열기 전에 부른다. */
    fun removeModel(id: String) {
        shell("run-as $packageName rm -r files/models/$id")
    }

    fun readAppFile(path: String): String = shell("run-as $packageName cat $path")

    fun appFiles(path: String): String = shell("run-as $packageName find $path")

    /** 시험 앱에 넣어 둔 파일. */
    fun testAsset(path: String): String = instrumentation.context.assets.open(path).use { it.readBytes().decodeToString() }

    /** 앱의 DB 에 [statements] 를 한 묶음으로 실행하고 나온 것을 돌려준다. 앱이 꺼져 있을 때만 부른다. sqlite3 는 에뮬레이터에만 있다. */
    fun sql(statements: List<String>): String {
        val script = listOf("BEGIN") + statements + listOf("COMMIT", "SELECT '$SQL_DONE'")
        shell("run-as $packageName mkdir -p databases")
        writeAppFile(SQL_FILE, script.joinToString(";\n", postfix = ";\n"))
        val said = shell("run-as $packageName sqlite3 -bail -init $SQL_FILE databases/malgyeol.db .exit")
        shell("run-as $packageName rm $SQL_FILE")
        // 틀린 SQL 의 까닭은 표준 오류로 나가 여기서 볼 수 없다. 끝까지 갔는지로 안다.
        check(said.endsWith(SQL_DONE)) { "SQL 이 끝까지 가지 않았다: $said" }
        return said.removeSuffix(SQL_DONE).trim()
    }

    /**
     * 글을 다 쓰고 [button] 을 누른다. 다른 일이 DB 를 쓰고 있어 적는 데 시간이 걸리고, 그동안 더 친 글자는 들어가지 않는다.
     *
     * 앱은 3초를 기다리다 적지 못했다고 하므로 그 안에 놓아준다.
     */
    fun saveWhileTyping(button: String = "저장") {
        tap(INPUT) // 글을 바로 넣은 칸에는 커서가 없어, 친 글자가 갈 데가 없다.
        val written = textOf(By.copy(INPUT).focused(true))
        writeAppFile(
            HOLD_SCRIPT,
            """
            (echo 'BEGIN IMMEDIATE;'; echo '.system touch $HELD'; while [ -e $HOLD_SCRIPT ]; do sleep 0.1; done; echo 'COMMIT;') |
                sqlite3 databases/malgyeol.db
            """.trimIndent(),
        )
        val holder = instrumentation.uiAutomation.executeShellCommand("run-as $packageName sh $HOLD_SCRIPT") // 끝나기를 기다리지 않는다.
        try {
            await("DB 를 쥐는 것") { Unit.takeIf { shell("run-as $packageName ls $HELD") == HELD } }
            tapText(button)
            shell("input text 123")
            assertThat(textOf(By.copy(INPUT).focused(true))).isEqualTo(written)
        } finally {
            shell("run-as $packageName rm -f $HOLD_SCRIPT $HELD")
            holder.close()
        }
        gone(By.text(button))
    }

    /** 메모리가 모자라 시스템이 끈 것처럼 프로세스만 죽인다. 「강제 종료」와 달리 맡겨 둔 작업은 남는다. */
    fun killProcess() {
        device.pressHome()
        killBehind()
    }

    /** [killProcess] 와 같되, 앞에 있는 다른 앱의 화면을 그대로 둔다. 말깍의 화면은 그 뒤에 있어야 한다. */
    fun killBehind() {
        // 시스템은 멈춘 화면의 앱만 끈다. 화면이 상태를 남기기 전에 죽이면 다시 뜰 화면이 없다.
        await("화면이 상태를 남긴 것") {
            val screens = shell("dumpsys activity activities").split("* Hist ").filter { "$packageName/" in it.lineSequence().first() }
            Unit.takeIf { screens.all { "mHaveState=true" in it } }
        }
        val process = shell("pidof $packageName")
        shell("run-as $packageName kill -9 $process")
        // 시스템이 죽은 것을 알아채기 전에 다시 열면, 새로 연 화면까지 함께 치운다.
        await("시스템이 죽은 것을 아는 것") {
            Unit.takeIf { shell("dumpsys activity processes $packageName").lines().none { "pid=$process" in it || " $process:" in it } }
        }
    }

    /** 최근 앱 목록에서 밀어 없앤다. 녹음처럼 알림을 띄우고 하던 일은 이어진다. */
    fun swipeAway() {
        device.pressHome()
        val task = shell("am stack list").lines().single { packageName in it && "taskId=" in it }
        shell("am stack remove ${task.substringAfter("taskId=").substringBefore(':')}")
    }

    /** 웹 주소를 여는 앱. */
    private val browser: String by lazy {
        shell("cmd package resolve-activity --brief -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d https://example.com/")
            .lines().last().substringBefore('/')
    }

    /** [action] 을 하면 브라우저에 열리는 주소. */
    fun pageOpenedBy(action: () -> Unit): String {
        val opened = { OPENED_PAGE.find(shell("dumpsys activity activities"))?.groupValues?.get(1) }
        shell("am force-stop $browser")
        await("앞서 연 브라우저가 닫히는 것") { Unit.takeIf { opened() == null } }
        action()
        val page = await("브라우저가 열리는 것", find = opened)
        // 처음 켠 브라우저는 늦게 안내 창을 띄워, 그사이 돌아온 앱을 덮는다.
        shell("am force-stop $browser")
        return page
    }

    /** 웹 주소를 열 앱이 하나도 없는 휴대폰에서 [body] 를 한다. */
    fun withoutBrowser(body: () -> Unit) {
        val disabled = browser
        shell("pm disable-user --user 0 $disabled")
        try {
            body()
        } finally {
            shell("pm enable --user 0 $disabled")
        }
    }

    /** Wi-Fi 를 끄고 모바일 데이터만 남긴 채 [body] 를 한다. */
    fun withoutWifi(body: () -> Unit) {
        setWifi(false)
        try {
            body()
        } finally {
            setWifi(true)
        }
    }

    private fun setWifi(isOn: Boolean) {
        shell("svc wifi ${if (isOn) "enable" else "disable"}")
        await("연결이 바뀐 것") { shell("dumpsys connectivity").lines().filter { "NetworkAgentInfo{" in it }.any { "ni{WIFI CONNECTED" in it && "&VALIDATED" in it }.takeIf { it == isOn } }
    }

    fun isInForeground(): Boolean = device.currentPackageName == packageName

    /**
     * [leaveBytes] 만 남긴다.
     *
     * 자리가 얼마 없으면 시스템이 1분마다 살펴 다른 앱의 캐시를 지운다. 채운 뒤에 자리가 도로 늘지 않게 먼저 다 지우게 한다.
     * 실제 휴대폰에서는 다른 앱의 캐시를 일부러 지우지 않는다.
     */
    fun fillStorage(leaveBytes: Long) {
        if (isEmulator) shell("pm trim-caches 999G")
        shell("fallocate -l ${freeKilobytes() * 1024 - leaveBytes} $FILLER")
    }

    /** 한 바이트도 남기지 않는다. 다른 앱이 비운 자리까지 메우므로 앱을 열기 바로 앞에 부른다. */
    fun fillStorageFully() {
        fillStorage(leaveBytes = 4L * 1024 * 1024)
        useUpStorage()
    }

    /** 앱이 뜨면서 내놓은 자리까지 메운다. 앱이 열려 있는 동안 다른 앱이 마지막 자리를 가져간 때와 같다. */
    fun useUpStorage() = await("남은 자리가 없는 것") {
        // 채우는 사이에도 다른 앱이 몇 KB 씩 내놓는다. 하나도 남지 않을 때까지 메운다.
        shell("dd if=/dev/zero of=$FILLER.rest bs=4096 oflag=append conv=notrunc")
        Unit.takeIf { freeKilobytes() == 0L }
    }

    /** 저장하지 못했다고 알리는 창을 닫는다. */
    fun acknowledgeNotSaved() {
        seeText("저장하지 못했어요")
        tapText("확인")
        gone(By.text("저장하지 못했어요"))
    }

    /** 앱이 모자랄 때 쓰려고 잡아 둔 자리도 없앤다. */
    fun dropSpareSpace() {
        shell("run-as $packageName truncate -s 0 files/spare")
    }

    private fun freeKilobytes(): Long = shell("df -k /data/local/tmp").lines().last().split(Regex("\\s+"))[3].toLong()

    fun freeStorage() {
        shell("rm -f $FILLER $FILLER.rest")
    }

    /** 휴대폰을 돌려 화면을 새로 만들게 하고 [body] 를 한 뒤 되돌린다. */
    fun rotated(body: () -> Unit) {
        device.setOrientationLeft()
        try {
            awaitTurned(isWide = true)
            body()
        } finally {
            device.setOrientationNatural()
            device.unfreezeRotation()
        }
        awaitTurned(isWide = false)
    }

    /**
     * 앱이 다시 그려지고 화면이 다 돈 뒤로 미룬다. 그 전에 누르면 옛 화면의 자리를 누른다.
     *
     * 도는 동안 접근성은 비스듬히 그린 창을 감싸는 자리를 말한다. 화면에 맞춰 잘린 자리로는 그것을 알 수 없어, 창의 폭이 화면과 꼭 맞는지 본다.
     * 높이는 화면을 벗어나지 않으면 된다. 대화창은 제 높이만 쓰고, 떠 있는 동안 뒤의 화면은 접근성에 나오지 않는다.
     */
    private fun awaitTurned(isWide: Boolean) = await("다 돈 화면") {
        val screen = Rect(0, 0, device.displayWidth, device.displayHeight)
        Unit.takeIf {
            screen.width() > screen.height() == isWide &&
                appWindows().mapNotNull { it.root?.bounds() }.any { it.width() == screen.width() && screen.contains(it) }
        }
    }

    fun grantPermissions() {
        for (permission in listOf("RECORD_AUDIO", "POST_NOTIFICATIONS")) {
            shell("pm grant $packageName android.permission.$permission")
        }
    }

    // ---- 찾기 ----

    /**
     * 나타날 때까지 기다려 [action] 을 한다.
     *
     * 화면이 늘 움직여서 찾은 것이 손대기 직전에 새로 그려질 수 있다. 그때는 다시 찾는다.
     */
    fun <T> on(selector: BySelector, timeoutMillis: Long = TIMEOUT_MILLIS, action: (UiObject2) -> T): T {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (true) {
            // 빠르게 바뀌는 글은 접근성 캐시에 옛 값이 남는다.
            instrumentation.uiAutomation.clearCache()
            val found = device.wait(Until.findObject(selector), timeoutMillis)
                ?: throw AssertionError("화면에서 찾지 못했다: $selector\n보이는 것: ${visibleTexts()}")
            try {
                return action(found)
            } catch (e: StaleObjectException) {
                if (System.currentTimeMillis() > deadline) throw AssertionError("찾았지만 새로 그려지거나 고를 것이 없어 손대지 못했다: $selector\n보이는 것: ${visibleTexts()}", e)
            }
        }
    }

    /** 같은 것이 여럿일 때 [pick] 으로 하나를 고른다. [on] 안에서 부른다. 고를 것이 아직 없으면 다시 찾게 한다. */
    private fun pickFrom(selector: BySelector, pick: (List<UiObject2>) -> UiObject2?): UiObject2 =
        pick(device.findObjects(selector)) ?: throw StaleObjectException()

    fun see(selector: BySelector) = on(selector) {}

    fun seeText(text: String) = see(By.text(text))

    fun textOf(selector: BySelector): String = on(selector) { it.text }

    fun tap(selector: BySelector) = onSettled(selector) { it.click() }

    /** 손이 떨리듯 잇달아 두 번 누른다. 첫 번째에 화면이 바뀌기 시작해도 두 번째는 같은 자리로 간다. */
    fun tapTwice(selector: BySelector) = onSettled(selector) {
        val at = it.visibleCenter
        repeat(2) {
            val start = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, at.x.toFloat(), at.y.toFloat(), 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                check(instrumentation.uiAutomation.injectInputEvent(event, true)) { "누르지 못했다: $selector" }
                event.recycle()
            }
        }
    }

    /**
     * 자리가 멈추고 키보드가 비킨 뒤에 누른다. 키보드가 움직이거나 알림이 새로 그려지거나 화면이 도는 동안 누르면 엉뚱한 자리를 누르게 된다.
     *
     * @param pick 같은 것이 여럿일 때 누를 것을 고른다.
     */
    private fun onSettled(selector: BySelector, pick: (List<UiObject2>) -> UiObject2? = { it.firstOrNull() }, press: (UiObject2) -> Unit) = on(selector) {
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MILLIS
        var last: Rect? = null
        while (true) {
            // 뒤 화면에도 같은 글이 있으면, 창이 늦게 뜰 때 먼저 고른 것은 뒤 화면의 것이다. 볼 때마다 다시 고른다.
            val target = pickFrom(selector, pick)
            val now = target.visibleBounds
            if (now == last && isOnScreen(now) && isClearOfKeyboard(now)) return@on press(target)
            check(SystemClock.uptimeMillis() < deadline) { "움직이거나 키보드에 가려 누를 수 없다: $selector $now, 키보드 ${keyboardBounds()}" }
            last = now
            Thread.sleep(SETTLE_MILLIS)
            instrumentation.uiAutomation.clearCache()
        }
    }

    private fun isOnScreen(target: Rect): Boolean = Rect(0, 0, device.displayWidth, device.displayHeight).contains(target.centerX(), target.centerY())

    fun tapText(text: String) = tap(By.text(text))

    fun tapDescription(description: String) = tap(By.desc(description))

    fun textStartingWith(text: String): BySelector = By.textStartsWith(text)

    fun textStartingWith(pattern: Pattern): BySelector = By.text(pattern)

    val installedText: BySelector = By.textContains("· 설치됨 ·")

    /** 같은 글의 단추가 여럿일 때 [title] 바로 아래 것을 누른다. */
    fun tapInRow(title: String, button: String) {
        scrollToText(title)
        val below = { buttons: List<UiObject2> ->
            val top = device.findObject(By.text(title))?.visibleBounds?.bottom ?: Int.MAX_VALUE
            buttons.filter { it.visibleBounds.top >= top }.minByOrNull { it.visibleBounds.top }
        }
        onSettled(By.text(button), below) { it.click() }
    }

    /** 대화상자의 단추. 뒤 화면에 같은 글이 있어도 맨 아래 것이 대화상자의 것이다. */
    fun tapDialogButton(text: String) = onSettled(By.text(text), { it.lastOrNull() }) { it.click() }

    fun scrollToText(text: String) = scrollTo(By.text(text))

    /** 화면 가운데쯤에 보일 때까지 올린다. 단추가 아래에서 잘리지 않게 한다. */
    fun scrollTo(selector: BySelector) = scroll(selector, from = 2, to = 1) { it.visibleBounds.bottom < device.displayHeight * 3 / 4 }

    /** 지나온 위쪽으로 되돌아간다. */
    fun scrollBackTo(selector: BySelector) = scroll(selector, from = 1, to = 2) { true }

    /** 화면 높이의 3분의 [from] 에서 3분의 [to] 로 민다. */
    private fun scroll(selector: BySelector, from: Int, to: Int, isPlaced: (UiObject2) -> Boolean) {
        repeat(8) {
            instrumentation.uiAutomation.clearCache()
            try {
                if (device.findObject(selector)?.let(isPlaced) == true) return
            } catch (_: StaleObjectException) {
                return@repeat // 찾자마자 새로 그려졌다. 밀지 않고 다시 찾는다.
            }
            device.swipe(device.displayWidth / 2, device.displayHeight * from / 3, device.displayWidth / 2, device.displayHeight * to / 3, 30)
            Thread.sleep(400)
        }
        see(selector)
    }

    fun gone(selector: BySelector) {
        if (!device.wait(Until.gone(selector), TIMEOUT_MILLIS)) throw AssertionError("사라지지 않았다: $selector")
    }

    /** 지금도, 화면이 다 그려진 뒤에도 보이지 않는다. 저절로 사라지는 것은 [gone] 으로 보면 떴다 사라져도 지나간다. */
    fun staysAway(selector: BySelector) {
        if (device.wait(Until.hasObject(selector), AWAY_MILLIS)) throw AssertionError("보이지 말아야 한다: $selector")
    }

    /** 입력창에 [text] 를 넣는다. 여럿이면 위에서 [field] 번째(0 부터)에 넣는다. */
    fun typeText(text: String, field: Int = 0) {
        on(INPUT) {
            pickFrom(INPUT) { fields -> fields.sortedBy { it.visibleBounds.top }.getOrNull(field) }.text = text
        }
        if (text.isNotEmpty()) see(By.copy(INPUT).text(text))
        awaitKeyboard()
    }

    /** 키보드는 입력창보다 늦게 올라온다. 다 올라오기 전에는 단추가 곧 가려질 자리에 있어도 알 수 없다. 올라오지 않는 창도 있다. */
    private fun awaitKeyboard() {
        val deadline = SystemClock.uptimeMillis() + KEYBOARD_MILLIS
        while (SystemClock.uptimeMillis() < deadline && keyboardBounds()?.let(::isRaised) != true) Thread.sleep(SETTLE_MILLIS)
    }

    /**
     * 키보드가 없거나, 다 올라와서 [target] 을 가리지 않는다.
     *
     * 움직이는 키보드는 화면 아래 밖으로 밀린 자리를 말한다. 올라오는 동안 누르는 것은 이미 다 올라온 자리에서 받아, 단추 대신 글자판이 눌린다.
     */
    private fun isClearOfKeyboard(target: Rect): Boolean {
        val keyboard = keyboardBounds() ?: return true
        return isRaised(keyboard) && !keyboard.contains(target.centerX(), target.centerY())
    }

    private fun isRaised(keyboard: Rect): Boolean = keyboard.bottom <= device.displayHeight

    private fun keyboardBounds(): Rect? = windows(AccessibilityWindowInfo.TYPE_INPUT_METHOD).firstOrNull()?.bounds()

    private fun AccessibilityWindowInfo.textNode(text: String): AccessibilityNodeInfo? = root?.find { it.text?.toString() == text }

    /** 앱의 창. 위에 있는 것이 먼저다. */
    private fun appWindows(): List<AccessibilityWindowInfo> = windows(AccessibilityWindowInfo.TYPE_APPLICATION)

    private fun windows(type: Int): List<AccessibilityWindowInfo> {
        instrumentation.uiAutomation.clearCache()
        return instrumentation.uiAutomation.windows.filter { it.type == type }
    }

    /** 입력창을 눌러 키보드가 다 올라올 때까지 기다린다. */
    fun raiseKeyboard() {
        tap(INPUT)
        await("다 올라온 키보드") { keyboardBounds()?.takeIf(::isRaised) }
    }

    /** 맨 위 입력창이 키보드에 가리지 않고 보이는 높이. */
    fun inputHeight(): Int {
        var height = 0
        onSettled(INPUT, { fields -> fields.minByOrNull { it.visibleBounds.top } }) {
            val bounds = it.visibleBounds
            height = minOf(bounds.bottom, keyboardBounds()?.top ?: bounds.bottom) - bounds.top
        }
        return height
    }

    /**
     * 키보드가 올라와 있을 때 [open] 으로 연 창이 키보드를 따라 내려앉지 않는지 보고 닫는다. [text] 는 그 창에만 있는 글이다.
     *
     * 내려앉는 창은 단추를 보여 준 뒤에 치운다. 보고 누른 손가락은 다른 단추나 글자판을 누른다.
     */
    fun opensInPlace(text: String, open: () -> Unit) {
        // 키보드는 창이 뜨고 곧 내려간다. 바쁜 기기에서는 창을 보기 전에 내려가기도 해서, 볼 때까지 다시 연다.
        repeat(5) {
            raiseKeyboard()
            val before = appWindows().map { it.id }
            // 커서 손잡이도 창이다. 대화창과 시트는 화면 폭을 다 쓴다.
            val height = { appWindows().find { it.id !in before && it.bounds().width() == device.displayWidth }?.heightOf(text) }
            open()
            val heights = mutableListOf<Int>()
            var isSeen = false
            // 찾을 때까지 쉬는 [on] 으로는 늦다. 쉬지 않고 묻는다.
            await("창이 뜨고 키보드가 내려가는 것", everyMillis = 0) {
                height()?.let { heights += it }
                val keyboard = keyboardBounds()
                if (heights.isNotEmpty() && keyboard?.let(::isRaised) == true) isSeen = true
                Unit.takeIf { heights.isNotEmpty() && keyboard == null }
            }
            onSettled(By.text(text)) {}
            heights += await("「$text」 창", find = height)
            assertWithMessage("「$text」 창이 지나온 높이 ${heights.distinct()}").that(heights.last() - heights.min()).isLessThan(device.displayHeight / SINKING)
            closeSheet(text)
            if (isSeen) return
        }
        throw AssertionError("키보드가 있는 동안 「$text」 창을 한 번도 보지 못했다")
    }

    /** 창의 위 끝. 화면을 다 채우는 창(시트)은 그 안의 [text] 로 안다. 글의 자리는 앱이 답해야 해서 느리다. */
    private fun AccessibilityWindowInfo.heightOf(text: String): Int? =
        if (bounds().height() < device.displayHeight) bounds().top else textNode(text)?.bounds()?.top

    private fun AccessibilityWindowInfo.bounds(): Rect = Rect().also(::getBoundsInScreen)

    private fun AccessibilityNodeInfo.bounds(): Rect = Rect().also(::getBoundsInScreen)

    // ---- 글자 자리 ----
    // 글 안의 낱말 하나를 다루는 길은 UiObject2 에 없다. 화면 읽기 프로그램이 쓰는 길을 그대로 쓴다.

    /**
     * 화면에 있는 [text] 가운데 [word] 를 누른다.
     *
     * 재생하는 동안에는 글이 그대로 있어도 글자의 자리를 빼고 답할 때가 있다(40번에 5번). 답할 때까지 묻는다.
     */
    fun tapWord(text: String, word: String) {
        val request = Bundle().apply {
            putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, text.indexOf(word))
            putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, word.length)
        }
        val key = AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY
        val place = await("「$text」 가운데 「$word」 의 자리") {
            findNode { it.text?.toString() == text }?.takeIf { it.refreshWithExtraData(key, request) }
                ?.extras?.getParcelableArray(key, RectF::class.java)?.getOrNull(word.length / 2)
        }
        device.click(place.centerX().toInt(), place.centerY().toInt())
    }

    /** TalkBack 이 읽어 주는 작업 가운데 [label] 을 한다. */
    fun performAccessibilityAction(label: String) {
        fun AccessibilityNodeInfo.wanted() = actionList.find { it.label?.toString() == label }
        val target = node("「$label」 작업") { it.wanted() != null }
        check(target.performAction(checkNotNull(target.wanted()).id)) { "「$label」 작업이 듣지 않는다" }
    }

    /** 고치는 중인 글에서 [word] 바로 앞에 커서를 둔다. */
    fun placeCursorBefore(word: String) {
        val input = node("입력창") { it.isEditable }
        val at = input.text.indexOf(word)
        val selection = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, at)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, at)
        }
        check(at >= 0 && input.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selection)) { "커서를 「$word」 앞에 두지 못했다" }
    }

    /** 재생 위치(초). 막대가 화면 읽기 프로그램에 말하는 「1:30 가운데 0:50」 에서 읽는다. */
    fun playbackSeconds(): Int =
        seconds(node("재생 위치") { it.contentDescription == "재생 위치" }.stateDescription.toString().substringAfterLast(' '))

    private fun node(name: String, matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo = await(name) { findNode(matches) }

    private fun findNode(matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        instrumentation.uiAutomation.clearCache()
        return instrumentation.uiAutomation.rootInActiveWindow?.find(matches)
    }

    private fun AccessibilityNodeInfo.find(matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? =
        if (matches(this)) this else (0 until childCount).firstNotNullOfOrNull { getChild(it)?.find(matches) }

    private fun <T : Any> await(name: String, everyMillis: Long = 200, find: () -> T?): T {
        val deadline = System.currentTimeMillis() + TIMEOUT_MILLIS
        while (System.currentTimeMillis() < deadline) {
            find()?.let { return it }
            Thread.sleep(everyMillis)
        }
        throw AssertionError("화면에서 찾지 못했다: $name\n보이는 것: ${visibleTexts()}")
    }

    /**
     * [text] 가 있는 창을 뒤로 가기로 닫는다. 키보드나 닫히는 중인 창이 첫 번째를 먹을 수 있어 그 창이 없어질 때까지 한다.
     *
     * 글이 사라진 것으로 보면 안 된다. 내려가는 키보드에 잠깐 가린 글도 없다고 나온다.
     */
    fun closeSheet(text: String) {
        val sheet = await("「$text」 이 있는 창") { appWindows().find { it.textNode(text) != null } }.id
        repeat(5) {
            device.pressBack()
            val deadline = SystemClock.uptimeMillis() + AWAY_MILLIS
            while (SystemClock.uptimeMillis() < deadline) {
                if (appWindows().none { it.id == sheet }) return
                Thread.sleep(SETTLE_MILLIS)
            }
        }
        throw AssertionError("창이 닫히지 않았다: $text")
    }

    private fun visibleTexts(): List<String> =
        try {
            device.findObjects(By.pkg(packageName).depth(0)).flatMap(::textsIn).distinct()
        } catch (_: StaleObjectException) {
            listOf("(움직이는 중이라 읽지 못함)")
        }

    private fun textsIn(node: UiObject2): List<String> =
        listOfNotNull(node.text, node.contentDescription) + node.children.flatMap(::textsIn)

    /** 화면의 큰 시계나 재생 위치를 초로 읽는다. */
    fun clockSeconds(): Int = seconds(textOf(By.text(CLOCK).pkg(packageName)))

    fun seconds(clock: String): Int = clock.split(":").fold(0) { total, part -> total * 60 + part.toInt() }

    fun waitForClock(atLeastSeconds: Int, timeoutMillis: Long = 30_000) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (clockSeconds() < atLeastSeconds) {
            check(System.currentTimeMillis() < deadline) { "시계가 ${atLeastSeconds}초까지 가지 않았다: ${clockSeconds()}초" }
            Thread.sleep(100)
        }
    }

    // ---- 흐름 ----

    /** 녹음 화면에서 끝낸 뒤 열린 상세 화면이 말하는 길이. 파일에 실제로 담긴 만큼이다. */
    fun savedSeconds(): Int = textOf(By.text(SAVED_LENGTH)).substringBefore("초").toInt()

    fun startRecording() {
        tapDescription("녹음 시작")
        seeText("녹음 중")
    }

    /** 통화할 때처럼 시스템이 마이크 소리를 막은 채로 녹음한다. 표본이 하나도 들어오지 않는다. */
    fun recordWithoutSound(check: () -> Unit) {
        shell("cmd sensor_privacy enable 0 microphone")
        try {
            tapDescription("녹음 시작")
            // 시스템이 마이크를 풀겠느냐고 묻는다. 풀지 않는다.
            tap(By.res("android:id/button2"))
            seeText("통화나 다른 앱이 마이크를 쓰고 있어요")
            check()
        } finally {
            shell("cmd sensor_privacy disable 0 microphone")
        }
    }

    private companion object {
        const val SEEDED_AT = 1_700_000_000
        const val SQL_FILE = "files/statements.sql"
        const val SQL_DONE = "끝까지 실행함"
        const val FILLER = "/data/local/tmp/malgyeol_filler"
        const val HOLD_SCRIPT = "files/hold.sh"
        const val HELD = "files/held"
        val OPENED_PAGE = Regex("act=android\\.intent\\.action\\.VIEW .*dat=(https?://\\S+)")
        const val TIMEOUT_MILLIS = 40_000L
        const val LAUNCH_TIMEOUT_MILLIS = 60_000L
        const val SETTLE_MILLIS = 150L
        const val AWAY_MILLIS = 3_000L
        const val KEYBOARD_MILLIS = 3_000L

        /** 떠 있는 창이 내려앉아도 되는 거리는 화면 높이를 이것으로 나눈 것보다 짧다. 대화창은 뜨면서 몇십 픽셀 미끄러진다. */
        const val SINKING = 20
        val INPUT: BySelector = By.clazz("android.widget.EditText")
        val SAVED_LENGTH: Pattern = Pattern.compile("\\d+초 · .*무손실")
        val CLOCK: Pattern = Pattern.compile("(\\d+:)?\\d{2}:\\d{2}")
    }
}
