package com.yasliks.singbox

enum class SingBoxState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    DISCONNECTING,
    FAILED,
    ;

    val isActive: Boolean
        get() = this == CONNECTING || this == CONNECTED || this == DISCONNECTING
}
