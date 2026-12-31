import com.android.build.api.variant.ApplicationVariant
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.tasks.TaskProvider

/** [variant] 의 서명한 앱을 내놓는 작업마다 [check] 를 먼저 돌린다. */
internal fun Project.checkBeforeRelease(variant: ApplicationVariant, check: TaskProvider<out Task>) {
    val name = variant.name.replaceFirstChar(Char::uppercase)
    tasks.configureEach {
        when (this.name) {
            // 이 이름들이 서명한 앱을 내놓는 길이다.
            "package$name", "bundle$name", "sign${name}Bundle", "assemble$name" -> dependsOn(check)
            // 몇 분 동안 빌드한 뒤가 아니라 맨 먼저 알려 준다.
            "pre${name}Build" -> mustRunAfter(check)
        }
    }
}
