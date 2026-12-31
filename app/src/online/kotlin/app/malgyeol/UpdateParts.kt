package app.malgyeol

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.malgyeol.feature.update.InstalledApp
import app.malgyeol.feature.update.UpdateBanner
import app.malgyeol.feature.update.UpdateCheckHost
import app.malgyeol.feature.update.UpdateRows
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

// 새 버전 알리기를 화면에 잇는다. offline 판에는 같은 이름의 빈 것이 있고, 묻는 코드는 아예 들어가지 않는다.

@Composable
internal fun UpdateCheck() = UpdateCheckHost()

@Composable
internal fun UpdateNotice(modifier: Modifier) = UpdateBanner(modifier)

@Composable
internal fun UpdateInfo() = UpdateRows()

@Module
@InstallIn(SingletonComponent::class)
internal object InstalledAppModule {
    @Provides
    fun installed() = InstalledApp(BuildConfig.VERSION_NAME)
}
