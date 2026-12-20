package com.yasliks.singbox.model

data class SingBoxOutboundOptions(
    val multiplex: Boolean = false,
    val tlsFragmentation: Boolean = false,
    val muxProtocol: String = "h2mux",
    val maxConnections: Int = 4,
    val minStreams: Int = 0,
    val maxStreams: Int = 0,
    val minTlsVersion: String = "",
    val maxTlsVersion: String = "",
    val cipherSuites: List<String> = emptyList(),
) {
    init {
        require(muxProtocol in setOf("h2mux", "smux", "yamux"))
        require(maxConnections in 0..1024 && minStreams in 0..1024 && maxStreams in 0..1024)
        require(maxStreams == 0 || maxConnections == 0 && minStreams == 0)
        require(minTlsVersion in setOf("", "1.2", "1.3") && maxTlsVersion in setOf("", "1.2", "1.3"))
        require(maxTlsVersion.isEmpty() || minTlsVersion <= maxTlsVersion)
    }
}
