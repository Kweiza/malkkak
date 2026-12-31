package app.malgyeol.core.common

import java.net.HttpURLConnection

/**
 * 앱이 밖으로 내는 요청의 꼴. 모델을 받을 때도 새 버전을 물을 때도 이것을 거친다.
 *
 * 앱의 이름만 알린다. 기본 User-Agent 는 기기 이름과 OS 판을 담는데 서버에 알릴 까닭이 없다.
 *
 * @param timeoutMillis 연결할 때, 그리고 다음 바이트를 기다릴 때 저마다의 한도
 */
fun HttpURLConnection.prepareRequest(timeoutMillis: Int) {
    connectTimeout = timeoutMillis
    readTimeout = timeoutMillis
    useCaches = false
    setRequestProperty("User-Agent", "malkkak")
    // 압축되면 받은 자리도 크기도 셀 수 없다.
    setRequestProperty("Accept-Encoding", "identity")
}
