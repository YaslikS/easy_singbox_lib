package com.yasliks.singbox.model

enum class SingBoxDnsStrategy(internal val configValue: String?) {
    AUTO(null),
    PREFER_IPV4("prefer_ipv4"),
    PREFER_IPV6("prefer_ipv6"),
    IPV4_ONLY("ipv4_only"),
    IPV6_ONLY("ipv6_only"),
}
