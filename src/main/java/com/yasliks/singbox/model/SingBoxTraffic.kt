package com.yasliks.singbox.model

/** Traffic measured by the core for the current VPN session. */
data class SingBoxTraffic(
    val downloadBytesPerSecond: Long,
    val uploadBytesPerSecond: Long,
    val downloadedBytes: Long,
    val uploadedBytes: Long,
)
