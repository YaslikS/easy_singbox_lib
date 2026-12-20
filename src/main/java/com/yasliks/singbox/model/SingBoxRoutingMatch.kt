package com.yasliks.singbox.model

enum class SingBoxRoutingMatch(internal val configKey: String) {
    DOMAIN("domain"),
    DOMAIN_SUFFIX("domain_suffix"),
    IP_CIDR("ip_cidr"),
    RULE_SET_URL("rule_set"),
    GEOIP("rule_set"),
    GEOSITE("rule_set"),
}
