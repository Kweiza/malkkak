package app.malgyeol.core.database.model

import app.malgyeol.core.common.text.TermRule

/** 용어 하나. [heard] 로 적힌 곳을 [text] 로 바꾼다. [folderId] 가 있으면 그 폴더의 녹음에만 쓴다. */
data class Term(val id: Long, val text: String, val heard: List<String>, val folderId: Long?)

/** 파일로 주고받는 용어. 폴더는 이름으로 적는다. */
data class PortableTerm(val text: String, val heard: List<String>, val folder: String?)

/** 이 폴더의 녹음에 쓸 규칙. 같은 말에 규칙이 둘이면 폴더에 정한 것이 먼저다. */
fun List<Term>.rulesFor(folderId: Long?): List<TermRule> =
    filter { it.folderId == null || it.folderId == folderId }
        .sortedBy { it.folderId == null }
        .flatMap { term -> term.heard.map { TermRule(it, term.text) } }
