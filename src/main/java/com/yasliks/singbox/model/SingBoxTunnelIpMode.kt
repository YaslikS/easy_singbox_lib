package com.yasliks.singbox.model

/** IP families exposed to client traffic on Android TUN. */
enum class SingBoxTunnelIpMode(
    val ipv4: Boolean,
    val ipv6: Boolean,
    internal val dnsStrategy: String,
) {
    IPV4_ONLY(
        ipv4 = true,
        ipv6 = false,
        dnsStrategy = "ipv4_only",
    ),
    PREFER_IPV4(
        ipv4 = true,
        ipv6 = true,
        dnsStrategy = "prefer_ipv4",
    ),
    PREFER_IPV6(
        ipv4 = true,
        ipv6 = true,
        dnsStrategy = "prefer_ipv6",
    ),
    IPV6_ONLY(
        ipv4 = false,
        ipv6 = true,
        dnsStrategy = "ipv6_only",
    ),
}
