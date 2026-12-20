package com.yasliks.singbox.internal.config

import org.json.JSONObject

internal object SingBoxRawConfig {
    fun validate(
        profile: String,
        proxyOnly: Boolean,
    ): String {
        val config = JSONObject(profile)
        val inbounds = requireNotNull(config.optJSONArray("inbounds"))
        val types = (0 until inbounds.length()).map { inbounds.getJSONObject(it).getString("type") }
        require(if (proxyOnly) {
            "tun" !in types && types.any { it in setOf("mixed", "http", "socks") }
        } else {
            types.count { it == "tun" } == 1
        })
        return config.toString()
    }
}
