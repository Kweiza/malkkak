package app.malgyeol.feature.update

/**
 * 배포본의 버전. 숫자로 견주므로 1.10.0 은 1.9.9 보다 새것이다.
 *
 * 릴리스 빌드도 이 파일로 앞 배포본과 견준다(build-logic). Android 나 다른 모듈의 것을 여기에 들이지 않는다.
 */
internal data class AppVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<AppVersion> {
    override fun compareTo(other: AppVersion): Int =
        compareValuesBy(this, other, AppVersion::major, AppVersion::minor, AppVersion::patch)

    override fun toString() = "$major.$minor.$patch"

    companion object {
        private val NUMBERS = Regex("([0-9]{1,6})\\.([0-9]{1,6})\\.([0-9]{1,6})")

        /** 숫자 셋이 아니면 null. */
        fun parse(text: String): AppVersion? = NUMBERS.matchEntire(text)?.destructured?.let { (major, minor, patch) ->
            AppVersion(major.toInt(), minor.toInt(), patch.toInt())
        }

        /** 배포본의 꼬리표 `v1.2.0`. 시험판처럼 뒤에 무엇이 더 붙은 것은 모르는 이름으로 친다. */
        fun ofTag(tag: String): AppVersion? = parse(tag.removePrefix("v"))

        /** 깔린 앱의 versionName. 시험용 앱에는 `-debug` 가 붙어 있다. */
        fun ofInstalled(versionName: String): AppVersion? = parse(versionName.substringBefore('-'))
    }
}
