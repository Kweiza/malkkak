package app.malgyeol.core.processing

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.malgyeol.core.common.SettingsFile
import app.malgyeol.core.common.SpareSpace
import app.malgyeol.core.database.EditRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.rules.TemporaryFolder

/** 시험 폴더에 두는 설정 파일. 같은 이름으로 두 번 열지 않는다. */
internal fun TemporaryFolder.settingsFile(name: String) = SettingsFile(
    PreferenceDataStoreFactory.create { root.resolve("$name.preferences_pb") },
    EditRunner(SpareSpace(root.resolve("spare")) { 0 }, CoroutineScope(Dispatchers.Default)),
)
