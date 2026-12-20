package com.yasliks.singbox.internal.config

import com.yasliks.singbox.model.SingBoxDnsOptions
import com.yasliks.singbox.model.SingBoxRoutingAction
import com.yasliks.singbox.model.SingBoxRoutingMatch
import com.yasliks.singbox.model.SingBoxRoutingOptions
import java.net.URI
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal object SingBoxRouteConfig {
    const val PROXY = "proxy"
    const val DIRECT = "direct"
    private val geoIpName = Regex("[a-z]{2}")
    private val geoSiteName = Regex("[a-z0-9][a-z0-9_-]{0,127}(@[a-z0-9][a-z0-9_-]{0,63})?")

    fun create(
        options: SingBoxRoutingOptions,
        dns: SingBoxDnsOptions,
    ): JSONObject {
        val sets = JSONArray()
        val tags = mutableMapOf<String, String>()
        val rules = JSONArray()
            .put(JSONObject().put("action", "sniff"))
            .put(JSONObject().put("protocol", "dns").put("action", "hijack-dns"))
        if (options.resolveDestination) {
            rules.put(JSONObject().put("action", "resolve").put("server", SingBoxDnsConfig.REMOTE))
        }
        options.rules.forEach { rule ->
            val matches = if (rule.match.configKey == "rule_set") {
                rule.values.map { value ->
                    val url = ruleSetUrl(match = rule.match, value = value)
                    tags.getOrPut(key = url) {
                        val uri = URI(url)
                        val binary = uri.path.orEmpty().endsWith(suffix = ".srs", ignoreCase = true)
                        require(uri.scheme.equals(other = "https", ignoreCase = true) && !uri.host.isNullOrBlank() &&
                            uri.rawUserInfo == null && uri.rawFragment == null &&
                            (uri.port == -1 || uri.port in 1..65535) &&
                            (binary || uri.path.orEmpty().endsWith(suffix = ".json", ignoreCase = true))
                        ) { "Routing rule sets require an HTTPS .srs or .json URL" }
                        ("remote-rules-${sets.length()}").also { tag ->
                            sets.put(JSONObject()
                                .put("type", "remote")
                                .put("tag", tag)
                                .put("format", if (binary) "binary" else "source")
                                .put("url", url)
                                .put("http_client", JSONObject().put("detour", PROXY)))
                        }
                    }
                }
            } else {
                rule.values
            }
            rules.put(JSONObject()
                .put(rule.match.configKey, JSONArray(matches))
                .apply {
                    if (rule.action == SingBoxRoutingAction.BLOCK) {
                        put("action", "reject")
                    } else {
                        put("action", "route")
                        put("outbound", if (rule.action == SingBoxRoutingAction.DIRECT) DIRECT else PROXY)
                    }
                })
        }
        return JSONObject()
            .put("rules", rules)
            .put("final", PROXY)
            .put("default_domain_resolver", SingBoxDnsConfig.directResolver(options = dns))
            .apply {
                if (sets.length() > 0) put("rule_set", sets)
            }
    }

    private fun ruleSetUrl(
        match: SingBoxRoutingMatch,
        value: String,
    ): String {
        if (match == SingBoxRoutingMatch.RULE_SET_URL) return value
        val type = match.name.lowercase(Locale.ROOT)
        val name = value.trim().lowercase(Locale.ROOT).removePrefix("$type:").removePrefix("$type-")
        require((if (match == SingBoxRoutingMatch.GEOIP) geoIpName else geoSiteName).matches(name))
        return "https://raw.githubusercontent.com/SagerNet/sing-$type/rule-set/$type-$name.srs"
    }
}
