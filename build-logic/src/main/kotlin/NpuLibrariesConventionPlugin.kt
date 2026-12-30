import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.variant.LibraryAndroidComponentsExtension
import groovy.json.JsonSlurper
import java.io.File
import java.security.MessageDigest
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.register

/**
 * NPU 로 전사하는 데 드는 라이브러리를 앱에 싣는다.
 *
 * 저장소에는 넣지 않는다. QNN 은 앱에 넣은 채로만 나눠 줄 수 있고, ONNX Runtime 은 공식 배포본에 원격 측정이
 * 켜져 있어 우리가 빼고 만든다. 그래서 자리와 SHA-256 만 `scripts/npu/libraries.lock.json` 에 고정해 두고,
 * 파일이 없거나 다르면 까닭과 만드는 스크립트를 말하고 멈춘다. 확인하지 않은 것이 앱에 들어가지 않는다.
 */
class NpuLibrariesConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        val home = providers.environmentVariable("MALGYEOL_HOME").orElse("${System.getProperty("user.home")}/Developments/malgyeol").get()
        val source = File(home, "third_party/qnn")
        val pinned = rootProject.layout.projectDirectory.file("scripts/npu/libraries.lock.json")
        // 링크할 ONNX Runtime 도 같은 목록에서 고른다. 인자로 주어야 바뀐 것을 Android 빌드가 알고 새로 싣는다.
        val onnxRuntime = pinnedLibraries(providers.fileContents(pinned).asText.get()).keys.singleOrNull { it.endsWith("/lib/libonnxruntime.so") }
            ?: throw GradleException("$pinned 에 ONNX Runtime 의 자리(<폴더>/lib/libonnxruntime.so)가 하나 있어야 합니다")
        val collect = tasks.register<CollectNpuLibraries>("collectNpuLibraries") {
            lock.set(pinned)
            folder.set(source)
        }
        extensions.configure<LibraryAndroidComponentsExtension> {
            onVariants { it.sources.jniLibs?.addGeneratedSourceDirectory(collect, CollectNpuLibraries::output) }
        }
        extensions.configure<LibraryExtension> {
            defaultConfig.externalNativeBuild.cmake.arguments += "-DMG_NPU_ORT=${File(source, onnxRuntime).parentFile.parent}"
        }
        // CMake 는 없는 파일을 「만들 규칙이 없다」고만 말한다. 먼저 본다.
        tasks.configureEach { if (name.startsWith("configureCMake")) dependsOn(collect) }
    }
}

/** 자리 -> SHA-256 */
@Suppress("UNCHECKED_CAST")
private fun pinnedLibraries(lock: String) = JsonSlurper().parseText(lock) as Map<String, String>

@CacheableTask
abstract class CollectNpuLibraries : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val lock: RegularFileProperty
    @get:Internal abstract val folder: DirectoryProperty
    @get:OutputDirectory abstract val output: DirectoryProperty

    @get:Internal val pinned: Map<String, String> get() = pinnedLibraries(lock.get().asFile.readText())

    /** 없는 파일은 여기서 걸리지 않고 [collect] 가 까닭을 말한다. */
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    val files: List<File> get() = pinned.keys.map { folder.get().file(it).asFile }

    @TaskAction
    fun collect() {
        val problems = pinned.mapNotNull { (path, sha256) ->
            val file = folder.get().file(path).asFile
            when {
                !file.isFile -> "없음: $file"
                file.sha256() != sha256 -> "고정한 것과 다름: $file (SHA-256 ${file.sha256()})"
                else -> null
            }
        }
        if (problems.isNotEmpty()) {
            throw GradleException(
                """
                |NPU 로 전사하는 데 드는 라이브러리를 앱에 실을 수 없습니다.
                |${problems.joinToString("\n|") { "  $it" }}
                |QNN 라이브러리와 실행 제공자는 python3 scripts/npu/fetch_assets.py 로 받고,
                |원격 측정을 뺀 ONNX Runtime 은 scripts/npu/build_onnxruntime.sh 로 만듭니다.
                |ONNX Runtime 을 바꿀 때는 그 스크립트의 revision 을 올려 새 폴더에 만들고,
                |scripts/npu/libraries.lock.json 의 자리와 SHA-256 을 함께 고칩니다.
                """.trimMargin(),
            )
        }
        val abi = output.get().dir("arm64-v8a").asFile
        output.get().asFile.deleteRecursively()
        abi.mkdirs()
        // ONNX Runtime 은 CMake 가 링크하므로 Android 빌드가 스스로 싣는다. 여기서도 넣으면 겹친다.
        files.filterNot { it.name == "libonnxruntime.so" }.forEach { it.copyTo(File(abi, it.name)) }
    }

    private fun File.sha256(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        inputStream().use { input ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
