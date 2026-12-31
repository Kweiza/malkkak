package app.malgyeol.core.processing

import android.content.res.Resources
import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.Speaker

// 화자를 부르는 말. 목록과 결과 화면이 같은 말을 쓴다.

/** 화자를 나누기 전이면 null. 확실하지 않은 사람을 확정된 이름만으로 부르지 않는다. */
fun LineSpeaker.label(resources: Resources): String? = when (this) {
    LineSpeaker.Pending -> null
    LineSpeaker.Unknown -> null.label(resources)
    is LineSpeaker.Likely -> resources.getString(R.string.processing_speaker_likely, speaker.label(resources))
    is LineSpeaker.Known -> speaker.label(resources)
}

/** null 이면 누가 말했는지 모른다. */
fun Speaker?.label(resources: Resources): String =
    if (this == null) resources.getString(R.string.processing_speaker_unknown)
    else name ?: resources.getString(R.string.processing_speaker, number)

fun speakerCountText(count: Int, resources: Resources): String = resources.getString(R.string.processing_speaker_count, count)
