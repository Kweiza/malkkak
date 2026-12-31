package app.malgyeol

import app.malgyeol.core.audio.recorder.Recorder
import app.malgyeol.core.audio.recorder.isBusy
import app.malgyeol.core.importer.ImportItem
import app.malgyeol.core.importer.Importer
import javax.inject.Inject

/** 사용자가 지켜보고 있을 일. */
class OngoingWork @Inject constructor(private val recorder: Recorder, private val importer: Importer) {
    /** 녹음하고 있거나, 다른 앱이 공유한 것을 비롯해 파일을 가져오고 있다. */
    fun isAny(): Boolean =
        recorder.state.value.isBusy || importer.hasArrived.value || !importer.queue.items.value.all(ImportItem::isSettled)
}
