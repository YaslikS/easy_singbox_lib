package com.yasliks.singbox.model

/** Matches any of [values] values for one field and applies [action]. */
data class SingBoxRoutingRule(
    val match: SingBoxRoutingMatch,
    val values: List<String>,
    val action: SingBoxRoutingAction,
) {
    init {
        require(values.isNotEmpty() && values.none { it.isBlank() }) {
            "A routing rule requires at least one match value"
        }
    }
}
