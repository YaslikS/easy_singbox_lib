package com.yasliks.singbox.internal.latency

import com.yasliks.singbox.internal.config.SingBoxDnsConfig
import com.yasliks.singbox.model.SingBoxDnsOptions
import org.json.JSONArray
import org.json.JSONObject

internal object LatencyConfiguration {
    const val GROUP_PREFIX = "singbox-latency-"

    fun create(
        outbounds: List<JSONObject>,
        dns: SingBoxDnsOptions,
        url: String,
    ): String = JSONObject()
        .put("log", JSONObject().put("disabled", true))
        .put("dns", SingBoxDnsConfig.forLatency(options = dns))
        .put("outbounds", JSONArray(outbounds).apply {
            outbounds.forEach { outbound ->
                val tag = outbound.getString("tag")
                put(JSONObject()
                    .put("type", "urltest")
                    .put("tag", "$GROUP_PREFIX$tag")
                    .put("outbounds", JSONArray().put(tag))
                    .put("url", url))
            }
        })
        .put("route", JSONObject()
            .put("final", outbounds.first().getString("tag"))
            .put("default_domain_resolver", SingBoxDnsConfig.directResolver(options = dns)))
        .toString()
}
