import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.provider.Property
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.of
import org.gradle.kotlin.dsl.register
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault

/**
 * 릴리스 앱을 전용 열쇠로 서명한다. 열쇠 파일은 저장소 밖에, 비밀번호는 macOS 키체인에 있다.
 *
 * 열쇠가 없으면 디버그 열쇠로 대신하지 않고 멈춘다. 다른 열쇠로 깐 앱은 덮어 깔 수 없어, 지우고 다시 깔면
 * 녹음까지 사라지기 때문이다. debug 빌드에는 열쇠가 필요 없다.
 */
class ReleaseSigningConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        val folder = providers.gradleProperty("malgyeol.signing.dir").orNull
            ?: "${System.getProperty("user.home")}/Developments/.private-dev/malgyeol/signing"
        val keystore = File(folder, "malgyeol-release.p12")
        val password = providers.of(KeychainPassword::class) {}.orNull
        val missing = when {
            !providers.provider { keystore.isFile }.get() -> "열쇠 파일이 없습니다: $keystore"
            password == null -> "키체인에서 비밀번호를 읽지 못했습니다: 항목 이름 ${KeychainPassword.SERVICE}"
            else -> null
        }
        if (missing == null) {
            extensions.configure<ApplicationExtension> {
                val release = signingConfigs.create("release") {
                    storeFile = keystore
                    storeType = "PKCS12"
                    storePassword = password
                    keyAlias = KeychainPassword.ACCOUNT
                    keyPassword = password
                }
                buildTypes.getByName("release").signingConfig = release
            }
        }

        val check = tasks.register<RequireReleaseKey>("requireReleaseKey") { problem.set(missing) }
        extensions.configure<ApplicationAndroidComponentsExtension> {
            onVariants(selector().withBuildType("release")) { variant ->
                val name = variant.name.replaceFirstChar(Char::uppercase)
                tasks.configureEach {
                    when (this.name) {
                        // 이 이름들이 서명한 앱을 내놓는 길이다.
                        "package$name", "bundle$name", "assemble$name" -> dependsOn(check)
                        // 몇 분 동안 빌드한 뒤가 아니라 맨 먼저 알려 준다.
                        "pre${name}Build" -> mustRunAfter(check)
                    }
                }
            }
        }
    }
}

@DisableCachingByDefault(because = "확인만 한다")
abstract class RequireReleaseKey : DefaultTask() {
    @get:Input @get:Optional abstract val problem: Property<String>

    @TaskAction
    fun check() {
        val reason = problem.orNull ?: return
        throw GradleException(
            """
            |릴리스 서명 열쇠가 없어 빌드를 멈췄습니다. $reason
            |디버그 열쇠로 대신 서명하지 않습니다. 이미 만든 열쇠가 있으면 제자리에 되돌려 놓으세요.
            |처음 만드는 것이면 scripts/android/create_release_key.sh 를 한 번 돌립니다. 시험만 하려면 debug 를 빌드하세요.
            """.trimMargin(),
        )
    }
}

/** 키체인의 비밀번호. macOS 가 아니거나 항목이 없으면 값이 없다. */
abstract class KeychainPassword @Inject constructor(private val exec: ExecOperations) :
    ValueSource<String, ValueSourceParameters.None> {
    override fun obtain(): String? {
        val output = ByteArrayOutputStream()
        val exit = try {
            exec.exec {
                commandLine("/usr/bin/security", "find-generic-password", "-s", SERVICE, "-a", ACCOUNT, "-w")
                standardOutput = output
                errorOutput = ByteArrayOutputStream()
                isIgnoreExitValue = true
            }.exitValue
        } catch (_: Exception) {
            return null // security 명령이 없는 컴퓨터
        }
        return output.toString().trim().takeIf { exit == 0 && it.isNotEmpty() }
    }

    companion object {
        const val SERVICE = "malgyeol-release-signing"
        const val ACCOUNT = "malgyeol"
    }
}
