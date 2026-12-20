package com.yasliks.singbox.internal.config

import com.yasliks.singbox.model.SingBoxDnsOptions
import com.yasliks.singbox.model.SingBoxDnsStrategy
import com.yasliks.singbox.model.SingBoxTunnelIpMode
import org.json.JSONArray
import org.json.JSONObject

internal object SingBoxDnsConfig {
    const val REMOTE = "dns-remote"
    private const val DIRECT = "dns-direct"
    private const val BOOTSTRAP = "dns-bootstrap"
    private const val FAKE_IP = "dns-fakeip"

    @JvmStatic
    fun create(
        options: SingBoxDnsOptions,
        proxyTag: String,
        ipMode: SingBoxTunnelIpMode,
    ): JSONObject = JSONObject()
        .put("final", REMOTE)
        .put("strategy", if (ipMode.ipv4 && ipMode.ipv6) {
            options.remoteStrategy.configValue ?: ipMode.dnsStrategy
        } else {
            ipMode.dnsStrategy
        })
        .put("servers", JSONArray()
            .put(options.remoteEndpoint.toConfig(
                tag = REMOTE,
                resolver = directResolver(options = options),
                detour = proxyTag,
            ))
            .put(options.directEndpoint.toConfig(
                tag = DIRECT,
                resolver = resolver(
                    tag = BOOTSTRAP,
                    strategy = options.directStrategy,
                ),
            )).apply {
                if (options.directEndpoint.needsResolver) {
                    put(JSONObject().put("type", "local").put("tag", BOOTSTRAP))
                }
                if (options.fakeIp) {
                    put(JSONObject()
                        .put("type", "fakeip")
                        .put("tag", FAKE_IP)
                        .put("inet4_range", "198.18.0.0/15".takeIf { ipMode.ipv4 })
                        .put("inet6_range", "fc00::/18".takeIf { ipMode.ipv6 }))
                }
            }).apply {
            if (options.fakeIp) {
                put("rules", JSONArray().put(JSONObject()
                    .put("query_type", JSONArray().apply {
                        if (ipMode.ipv4) put("A")
                        if (ipMode.ipv6) put("AAAA")
                    })
                    .put("action", "route")
                    .put("server", FAKE_IP)))
            }
        }

    @JvmStatic
    fun directResolver(options: SingBoxDnsOptions): JSONObject = resolver(
        tag = DIRECT,
        strategy = options.directStrategy,
    )

    fun forLatency(options: SingBoxDnsOptions): JSONObject = JSONObject()
        .put("final", DIRECT)
        .put("strategy", options.directStrategy.configValue)
        .put("servers", JSONArray()
            .put(options.directEndpoint.toConfig(
                tag = DIRECT,
                resolver = resolver(
                    tag = BOOTSTRAP,
                    strategy = options.directStrategy,
                ),
            )).apply {
                if (options.directEndpoint.needsResolver) {
                    put(JSONObject().put("type", "local").put("tag", BOOTSTRAP))
                }
            })

    private fun resolver(
        tag: String,
        strategy: SingBoxDnsStrategy,
    ): JSONObject = JSONObject()
        .put("server", tag)
        .put("strategy", strategy.configValue)

    private fun SingBoxDnsEndpoint.toConfig(
        tag: String,
        resolver: JSONObject,
        detour: String? = null,
    ): JSONObject = JSONObject()
        .put("type", type)
        .put("tag", tag)
        .put("server", host)
        .put("server_port", port)
        .put("path", path)
        .put("detour", detour.takeIf { host != null })
        .put("domain_resolver", resolver.takeIf { needsResolver })
}
