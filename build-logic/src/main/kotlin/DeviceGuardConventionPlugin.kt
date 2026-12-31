import com.android.build.api.variant.AndroidComponentsExtension
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.register
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault

/**
 * 기기를 정하지 않은 설치와 기기 시험이 실제 휴대폰을 건드리지 않게 한다.
 *
 * Gradle 은 정해 주지 않으면 붙어 있는 모든 기기에 깔고 돌린다. 에뮬레이터만 생각하고 돌린 명령이
 * 무선으로 붙어 있던 휴대폰에도 앱을 깐 적이 있다(2026-12-29).
 */
class DeviceGuardConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        val check = tasks.register<RequireChosenDevice>("requireChosenDevice") {
            adb.set(target.extensions.getByType(AndroidComponentsExtension::class.java).sdkComponents.adb)
            chosen.set(target.providers.environmentVariable("ANDROID_SERIAL"))
        }
        tasks.configureEach { if (TOUCHES_DEVICES.matches(name)) dependsOn(check) }
    }

    private companion object {
        val TOUCHES_DEVICES = Regex("(install|uninstall|connected)[A-Z].*")
    }
}

@DisableCachingByDefault(because = "지금 붙어 있는 기기를 본다")
abstract class RequireChosenDevice @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:Internal abstract val adb: RegularFileProperty
    @get:Input @get:Optional abstract val chosen: Property<String>

    @TaskAction
    fun check() {
        if (!chosen.orNull.isNullOrBlank()) return
        val output = ByteArrayOutputStream()
        exec.exec {
            commandLine(adb.get().asFile.path, "devices")
            standardOutput = output
        }
        // 첫 줄은 제목이다. 에뮬레이터의 이름은 늘 emulator- 로 시작한다.
        val phones = output.toString().lines().drop(1).map { it.substringBefore('\t').trim() }
            .filter { it.isNotEmpty() && !it.startsWith("emulator-") }
        if (phones.isEmpty()) return
        throw GradleException(
            """
            |실제 기기가 붙어 있어 멈췄습니다: ${phones.joinToString()}
            |기기를 정하지 않으면 Gradle 은 붙어 있는 모든 기기에 앱을 깔고 시험을 돌립니다.
            |ANDROID_SERIAL=emulator-5554 처럼 쓸 기기를 앞에 적어 다시 돌리세요. 기기 이름은 adb devices 로 봅니다.
            """.trimMargin(),
        )
    }
}
