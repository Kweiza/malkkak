package app.malgyeol.e2e

import java.net.URL

/** 시험 서버(`scripts/models/test_server.py`). 고장을 내고, 앱이 무엇을 청했는지 묻는다. 새 버전을 물으면 답하는 것도 이 서버다. */
class ModelServer {
    /** 한 번의 요청. [start] 는 파일에서 읽기 시작한 자리다. */
    class Request(val file: String, val start: Long, val sentBytes: Long)

    /** 앞의 고장을 모두 없애고 [faults] 만 건다. 받은 요청도 잊는다. */
    fun reset(faults: String = "") {
        ask("control?$faults")
    }

    fun requests(): List<Request> = ask("requests").lines().filter(String::isNotBlank).map { line ->
        val (file, start, sent) = line.split(' ')
        Request(file, start.toLong(), sent.toLong())
    }

    fun awaitBytes(bytes: Long) = await("$bytes 바이트 받기") { requests().sumOf(Request::sentBytes) > bytes }

    /** 지금까지 온 것 말고 새 요청이 올 때까지 기다린다. */
    fun awaitNewRequest(before: Int) = await("다시 청하기") { requests().size > before }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MILLIS
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "$what: 기다려도 되지 않았다\n${ask("requests")}" }
            Thread.sleep(200)
        }
    }

    private fun ask(path: String): String = URL(ADDRESS + path).readText()

    companion object {
        const val ADDRESS = "http://127.0.0.1:8099/"
        const val LATEST_RELEASE = "${ADDRESS}releases/latest"
        private const val TIMEOUT_MILLIS = 120_000L
    }
}
