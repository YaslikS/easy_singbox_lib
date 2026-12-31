package com.yasliks.singbox.model

/** A separate HTTP port makes the corresponding primary listener SOCKS5-only. */
data class SingBoxProxyOptions @JvmOverloads constructor(
    val proxyOnly: Boolean = false,
    val localPort: Int? = null,
    val lanPort: Int? = null,
    val requireLocalPassword: Boolean = false,
    val username: String = "",
    val password: String = "",
    val localHttpPort: Int? = null,
    val lanHttpPort: Int? = null,
) {
    init {
        val ports = listOfNotNull(localPort, lanPort, localHttpPort, lanHttpPort)
        require(ports.all { it in 1..65535 } && ports.distinct().size == ports.size)
        require(localHttpPort == null || localPort != null)
        require(lanHttpPort == null || lanPort != null)
        require(lanPort == null && !requireLocalPassword || username.isNotBlank() && password.isNotBlank())
    }
}
