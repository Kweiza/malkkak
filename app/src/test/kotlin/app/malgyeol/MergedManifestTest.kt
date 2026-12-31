package app.malgyeol

import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element

/**
 * 라이브러리까지 모두 합쳐진 manifest 를 검사한다. 판(online, offline)마다 따로 돈다.
 *
 * 권한은 허용 목록과 똑같아야 한다. 라이브러리를 올리다가 권한이 슬쩍 늘어도 여기서 걸린다.
 */
class MergedManifestTest {
    private val manifest: Document = parse(File(config.getProperty("android_merged_manifest")))

    @Test
    fun `권한은 허용 목록과 똑같다`() {
        val expected = buildSet {
            addAll(COMMON_PERMISSIONS)
            add("${BuildConfig.APPLICATION_ID}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
            if (BuildConfig.CAN_USE_NETWORK) addAll(NETWORK_PERMISSIONS)
        }
        val actual = manifest.elements("uses-permission").map { it.android("name") }
        assertThat(actual).containsExactlyElementsIn(expected)
        assertThat(manifest.elements("uses-permission-sdk-23")).isEmpty()
    }

    @Test
    fun `인터넷 권한은 online 판에만 있다`() {
        val hasInternet = manifest.elements("uses-permission").any { it.android("name") == "android.permission.INTERNET" }
        assertThat(hasInternet).isEqualTo(BuildConfig.FLAVOR == "online")
    }

    @Test
    fun `자동 백업과 기기 옮기기에서 모든 파일을 뺀다`() {
        val application = manifest.elements("application").single()
        assertThat(application.android("allowBackup")).isEqualTo("false")
        assertThat(application.android("dataExtractionRules")).isEqualTo("@xml/data_extraction_rules")

        val rules = parse(File("src/main/res/xml/data_extraction_rules.xml"))
        for (section in listOf("cloud-backup", "device-transfer")) {
            val element = rules.elements(section).single()
            val excluded = element.getElementsByTagName("exclude").let { list ->
                (0 until list.length).map { list.item(it) as Element }
            }
            assertThat(excluded.map { it.getAttribute("domain") })
                .containsExactly("root", "file", "database", "sharedpref", "external")
            assertThat(excluded.map { it.getAttribute("path") }.distinct()).containsExactly(".")
            assertThat(element.getElementsByTagName("include").length).isEqualTo(0)
        }
    }

    @Test
    fun `우리 서비스는 밖에서 부를 수 없고 하는 일에 맞는 종류로 선언되어 있다`() {
        val services = manifest.elements("service").associateBy { it.android("name") }
        fun type(name: String) = services.getValue("app.malgyeol.$name").android("foregroundServiceType")
        assertThat(type("feature.recording.RecordingService")).isEqualTo("microphone")
        assertThat(type("core.processing.ProcessingService")).isEqualTo("dataSync|mediaProcessing")

        val ours = services.values.filter { it.android("name").startsWith("app.malgyeol") }
        assertThat(ours.map { it.android("exported") }.toSet()).containsExactly("false")
    }

    @Test
    fun `추론만 다른 프로세스에서 돈다`() {
        val processes = listOf("service", "activity", "receiver", "provider").flatMap { manifest.elements(it) }
            .filter { it.android("process").isNotEmpty() }
            .associate { it.android("name") to it.android("process") }
        assertThat(processes).containsExactly("app.malgyeol.core.engine.host.EngineService", ":engine")
    }

    @Test
    fun `칩의 NPU 라이브러리를 찾되, 없는 기기에도 깔린다`() {
        val libraries = manifest.elements("uses-native-library").associate { it.android("name") to it.android("required") }
        assertThat(libraries).containsExactly("libcdsprpc.so", "false")
        // 공식 ONNX Runtime 의 AAR 은 앱을 켤 때 도는 원격 측정을 끼워 넣는다.
        assertThat(manifest.elements("provider").map { it.android("name") }.filter { "onnx" in it.lowercase() }).isEmpty()
    }

    @Test
    fun `밖에 열어 둔 화면은 본 화면과 공유 받기 둘뿐이고 파일 제공자는 닫혀 있다`() {
        val open = listOf("activity", "activity-alias").flatMap { manifest.elements(it) }
            .filter { it.android("exported") == "true" && it.android("name").startsWith("app.malgyeol") }
        assertThat(open.map { it.android("name") })
            .containsExactly("app.malgyeol.MainActivity", "app.malgyeol.core.importer.ShareReceiverActivity")

        val share = open.single { it.android("name").endsWith("ShareReceiverActivity") }
        fun named(tag: String, attribute: String) = share.getElementsByTagName(tag).let { list ->
            (0 until list.length).map { (list.item(it) as Element).android(attribute) }
        }
        assertThat(named("action", "name")).containsExactly("android.intent.action.SEND", "android.intent.action.SEND_MULTIPLE")
        assertThat(named("data", "mimeType")).containsExactly("audio/*", "video/*", "application/ogg")

        val provider = manifest.elements("provider").single { it.android("name").endsWith("ExportFileProvider") }
        assertThat(provider.android("exported")).isEqualTo("false")
    }

    private fun Document.elements(tag: String): List<Element> =
        getElementsByTagName(tag).let { list -> (0 until list.length).map { list.item(it) as Element } }

    private fun Element.android(name: String): String = getAttributeNS(ANDROID, name)

    private companion object {
        const val ANDROID = "http://schemas.android.com/apk/res/android"

        val COMMON_PERMISSIONS = listOf(
            "android.permission.RECORD_AUDIO",
            "android.permission.MODIFY_AUDIO_SETTINGS",
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_MICROPHONE",
            "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
            "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK",
            "android.permission.FOREGROUND_SERVICE_MEDIA_PROCESSING",
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.POST_PROMOTED_NOTIFICATIONS",
            "android.permission.WAKE_LOCK",
            // 충전할 때 하기로 한 전사를 휴대폰을 다시 켠 뒤에도 잇는다.
            "android.permission.RECEIVE_BOOT_COMPLETED",
            // 앱 잠금.
            "android.permission.USE_BIOMETRIC",
        )

        /** 모델을 받고 새 버전을 묻는 데 드는 것. offline 판에는 하나도 없어야 한다. */
        val NETWORK_PERMISSIONS = listOf(
            "android.permission.INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.RUN_USER_INITIATED_JOBS",
        )

        /** Android 빌드가 단위 시험에 넘겨 주는 값. 합쳐진 manifest 의 자리가 들어 있다. */
        val config = Properties().apply {
            load(checkNotNull(MergedManifestTest::class.java.getResourceAsStream("/com/android/tools/test_config.properties")))
        }

        fun parse(file: File): Document =
            DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(file)
    }
}
