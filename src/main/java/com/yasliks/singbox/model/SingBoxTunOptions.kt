package com.yasliks.singbox.model

/** Options for the Android TUN created by the native sing-box stack. */
data class SingBoxTunOptions @JvmOverloads constructor(
    val mtu: Int = DEFAULT_MTU,
    val ipMode: SingBoxTunnelIpMode = SingBoxTunnelIpMode.IPV4_ONLY,
    val strictRoute: Boolean = false,
    val excludedRoutes: List<String> = emptyList(),
) {
    init {
        require(mtu in MIN_MTU..MAX_MTU) { "TUN MTU must be between $MIN_MTU and $MAX_MTU bytes" }
    }

    /** IPv6 requires an MTU of at least 1280 bytes. */
    val effectiveMtu: Int get() = if (ipMode.ipv6) mtu.coerceAtLeast(minimumValue = 1280) else mtu

    companion object {
        const val DEFAULT_MTU = 1400
        const val MIN_MTU = 576
        const val MAX_MTU = 9000
    }
}
