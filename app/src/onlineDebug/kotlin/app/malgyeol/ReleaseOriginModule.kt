package app.malgyeol

import android.content.Context
import app.malgyeol.feature.update.ReleaseOrigin
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent

/**
 * debug 앱은 시험 서버를 적어 준 때만 새 버전을 묻는다.
 *
 * 배포본은 applicationId 가 달라 이 앱 위에 깔리지 않는다. 새 버전이 나온 날 다른 시험이 보는 홈의 모양이 달라져서도 안 된다.
 */
@Module
@InstallIn(SingletonComponent::class)
internal object ReleaseOriginModule {
    /** 아무도 답하지 않는 주소. 닿지 못한 것과 같다. */
    private val NOWHERE = ReleaseOrigin("http://127.0.0.1:9/")

    @Provides
    fun origin(@ApplicationContext context: Context): ReleaseOrigin =
        context.testOrigin("release_origin")?.let(::ReleaseOrigin) ?: NOWHERE
}
