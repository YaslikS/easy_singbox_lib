package com.yasliks.singbox.model

enum class SingBoxBalancerStrategy(internal val configValue: String) {
    ROUND_ROBIN(configValue = "round-robin"),
    CONSISTENT_HASH(configValue = "consistent-hashing"),
    STICKY_SESSIONS(configValue = "sticky-sessions"),
}
