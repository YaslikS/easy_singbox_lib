package com.yasliks.singbox.model

sealed interface SingBoxLatencyResult {
    data class Reachable(val milliseconds: Int) : SingBoxLatencyResult
    data object NoResponse : SingBoxLatencyResult
    data object Failed : SingBoxLatencyResult
}
