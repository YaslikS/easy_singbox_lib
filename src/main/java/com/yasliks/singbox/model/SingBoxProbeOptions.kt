package com.yasliks.singbox.model

import java.net.URI

data class SingBoxProbeOptions(
    val url: String = DEFAULT_URL,
    val intervalSeconds: Int = 30,
) {
    init {
        require(url.length <= 2048)
        val uri = URI(url)
        require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() &&
            uri.rawUserInfo == null && uri.rawFragment == null && !uri.rawAuthority.endsWith(':') &&
            (uri.port == -1 || uri.port in 1..65535))
        require(intervalSeconds in 10..3600)
    }

    companion object {
        const val DEFAULT_URL = "https://www.gstatic.com/generate_204"
    }
}
