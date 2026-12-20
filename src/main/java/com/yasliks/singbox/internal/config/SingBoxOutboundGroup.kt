package com.yasliks.singbox.internal.config

import com.yasliks.singbox.model.SingBoxBalancerStrategy
import com.yasliks.singbox.model.SingBoxProbeOptions
import org.json.JSONArray
import org.json.JSONObject

internal object SingBoxOutboundGroup {
    const val PROFILE_TAG_PREFIX = "subscription-"

    fun create(
        primary: JSONObject,
        alternatives: List<JSONObject>,
        balancerStrategy: SingBoxBalancerStrategy?,
        probe: SingBoxProbeOptions,
    ): JSONArray {
        if (alternatives.isEmpty()) return JSONArray().put(primary)

        val outbounds = JSONArray()
        val tags = JSONArray()
        primary.put("tag", "${PROFILE_TAG_PREFIX}0")
        (listOf(primary) + alternatives).forEach { outbound ->
            outbounds.put(outbound)
            tags.put(outbound.getString("tag"))
        }
        val group = JSONObject()
            .put("tag", SingBoxRouteConfig.PROXY)
            .put("outbounds", tags)
        if (balancerStrategy != null) {
            group.put("type", "easyvpn-balancer")
                .put("strategy", balancerStrategy.configValue)
                .put("probe_url", probe.url)
                .put("probe_interval_seconds", probe.intervalSeconds)
        } else {
            group.put("type", "urltest")
                .put("url", probe.url)
                .put("interval", "${probe.intervalSeconds}s")
                .put("idle_timeout", "${probe.intervalSeconds.coerceAtLeast(minimumValue = 1800)}s")
                .put("tolerance", 100)
                .put("interrupt_exist_connections", true)
        }
        return outbounds.put(group)
    }
}
