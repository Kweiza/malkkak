package app.malgyeol.feature.export

import app.malgyeol.core.export.ExportDocument
import app.malgyeol.core.export.ExportFormat
import app.malgyeol.core.export.ExportOptions
import app.malgyeol.core.export.ExportSpeaker
import app.malgyeol.core.export.TextVersion

/** 같은 녹음의 두 판. 어느 쪽을 고르든 글, 화자, 줄이 한 판에서만 나온다. 북마크와 메모는 두 판이 같다. */
data class ExportVersions(val original: ExportDocument, val edited: ExportDocument) {
    /** 고친 것이 하나라도 있어 두 판이 다르다. */
    val differ: Boolean = original.utterances != edited.utterances

    operator fun get(version: TextVersion): ExportDocument = when (version) {
        TextVersion.ORIGINAL -> original
        TextVersion.EDITED -> edited
    }
}

/** 내보낼 녹음. */
internal data class ExportSource(
    val title: String,
    /** 소리 없이 북마크와 메모만 남은 녹음이면 false. 아직 마무리하지 못해 모르면 true. */
    val hasSound: Boolean,
    /** 파일이 없거나 아직 마무리하지 못한 녹음이면 null. */
    val audio: AudioToExport?,
    val versions: ExportVersions,
)

/** 사람이 고른 것. null 이면 고르지 않은 것이고, 그때는 [ExportState] 가 녹음에 맞춰 정한다. */
internal data class ExportPicks(
    val choice: ExportChoice? = null,
    val version: TextVersion = TextVersion.EDITED,
    val includeMarks: Boolean? = null,
    /** 북마크와 메모는 [includeMarks] 가 정한다. */
    val options: ExportOptions = ExportOptions(),
)

/** 내보내기 화면이 보이는 것. */
internal data class ExportState(val source: ExportSource, private val picks: ExportPicks) {
    /** 끝까지 전사한 글이 있다. 막 끝났을 때는 한 판이 먼저 올 수 있다. */
    val hasText: Boolean = source.versions.run { original.utterances.isNotEmpty() || edited.utterances.isNotEmpty() }
    val hasMarks: Boolean = source.versions.original.marks.isNotEmpty()
    val hasSpeakers: Boolean = source.versions.original.utterances.any { it.speaker != ExportSpeaker.NotSeparated }
    val hasEdits: Boolean = source.versions.differ

    val choices: List<ExportChoice> = listOfNotNull(ExportChoice.Audio.takeIf { source.hasSound }) + ExportFormat.entries.map(ExportChoice::Text)
    val choice: ExportChoice = picks.choice ?: choices.first()
    val version: TextVersion = picks.version

    /**
     * 북마크와 메모는 혼자 보려고 적은 것일 수 있어 고르기 전에는 넣지 않는다. 글이 없으면 넣을 것이 그것뿐이라 넣고 연다.
     * 보는 사이에 전사가 끝나 글이 생기면 고르지 않은 것은 다시 빠진다.
     */
    val options: ExportOptions = picks.options.copy(includeMarks = picks.includeMarks ?: !hasText)

    /** 고를 수 있는가. */
    fun offers(choice: ExportChoice): Boolean = when (choice) {
        ExportChoice.Audio -> source.audio != null
        is ExportChoice.Text -> hasText || hasMarks && !choice.format.isSubtitle
    }

    /** 지금 고른 대로 내보낼 것이 있다. 줄을 모두 지운 녹음의 고친 글에는 글이 없다. */
    val canExport: Boolean = offers(choice) && when (choice) {
        ExportChoice.Audio -> true
        is ExportChoice.Text -> source.versions[version].utterances.isNotEmpty() || hasMarks && options.includeMarks && !choice.format.isSubtitle
    }
}
