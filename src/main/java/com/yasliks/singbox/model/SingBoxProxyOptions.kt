package com.yasliks.singbox.model

/** HTTP and SOCKS5 share each configured listener. A null port disables that listener. */
data class SingBoxProxyOptions(
    val proxyOnly: Boolean = false,
    val localPort: Int? = null,
    val lanPort: Int? = null,
    val requireLocalPassword: Boolean = false,
    val username: String = "",
    val password: String = "",
) {
    init {
        require(localPort == null || localPort in 1..65535)
        require(lanPort == null || lanPort in 1..65535 && lanPort != localPort)
        require(lanPort == null && !requireLocalPassword || username.isNotBlank() && password.isNotBlank())
    }
}
