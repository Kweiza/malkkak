package app.malgyeol.feature.update

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 설정에서 손으로 확인한 것이 어디까지 갔는지. */
internal enum class ManualCheck { NOT_ASKED, ASKING, ANSWERED, FAILED }

/** @property newer 깔린 것보다 새 버전. 홈에서 알림을 닫았어도 여기에는 남는다. */
internal data class UpdateChoices(val isOn: Boolean, val newer: AppVersion?, val check: ManualCheck)

@HiltViewModel
class UpdateViewModel @Inject internal constructor(private val updates: Updates) : ViewModel() {
    private val check = MutableStateFlow(ManualCheck.NOT_ASKED)

    /** 홈에 알릴 버전. 없으면 null. */
    internal val announced: StateFlow<AppVersion?> = updates.record.map { it.toAnnounce(updates.installed) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 읽기 전이면 null. */
    internal val choices: StateFlow<UpdateChoices?> =
        combine(updates.record, check) { record, check -> UpdateChoices(record.isOn, record.newerThan(updates.installed), check) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    internal fun askIfDue() {
        viewModelScope.launch { updates.askIfDue() }
    }

    internal fun askNow() {
        if (check.value == ManualCheck.ASKING) return
        check.value = ManualCheck.ASKING
        viewModelScope.launch { check.value = if (updates.askNow()) ManualCheck.ANSWERED else ManualCheck.FAILED }
    }

    internal fun setOn(isOn: Boolean) {
        viewModelScope.launch { updates.setOn(isOn) }
    }

    internal fun dismiss(version: AppVersion) {
        viewModelScope.launch { updates.dismiss(version) }
    }
}
