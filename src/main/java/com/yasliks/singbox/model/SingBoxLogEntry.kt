package com.yasliks.singbox.model

data class SingBoxLogEntry(
    val id: Long,
    val severity: Severity,
    val message: String,
) {
    enum class Severity { INFO, WARNING, ERROR }
}
