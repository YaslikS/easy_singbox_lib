package com.yasliks.singbox.model

/** Routes user traffic in list order; unmatched traffic uses the proxy. */
data class SingBoxRoutingOptions(
    val rules: List<SingBoxRoutingRule> = emptyList(),
    val resolveDestination: Boolean = false,
)
