package com.yasliks.singbox.model

import com.yasliks.singbox.internal.config.SingBoxDnsEndpoint

/** DNS endpoints accept an IP address, udp://, tcp://, https://, or local. */
data class SingBoxDnsOptions @JvmOverloads constructor(
    val remote: String = "https://1.1.1.1/dns-query",
    val direct: String = "local",
    val remoteStrategy: SingBoxDnsStrategy = SingBoxDnsStrategy.IPV4_ONLY,
    val directStrategy: SingBoxDnsStrategy = SingBoxDnsStrategy.IPV4_ONLY,
    val fakeIp: Boolean = false,
) {
    internal val remoteEndpoint = requireNotNull(SingBoxDnsEndpoint.parse(input = remote)) {
        "Invalid remote DNS endpoint"
    }
    internal val directEndpoint = requireNotNull(SingBoxDnsEndpoint.parse(input = direct)) {
        "Invalid direct DNS endpoint"
    }
}
