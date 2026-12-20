package com.yasliks.singbox.internal.config

import android.net.Uri
import android.util.Base64
import com.yasliks.singbox.model.SingBoxDnsOptions
import com.yasliks.singbox.model.SingBoxOutboundOptions
import java.util.Locale
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Converts supported share links into native outbound options without starting a tunnel. */
internal object SingBoxProfileParser {
    fun outbound(
        profile: String,
        dns: SingBoxDnsOptions,
        options: SingBoxOutboundOptions = SingBoxOutboundOptions(),
    ): JSONObject {
        val uri = Uri.parse(profile.trim())
        require(uri.isHierarchical)
        val scheme = uri.scheme?.lowercase(locale = Locale.ROOT)
        if (scheme == "ss") return shadowsocks(
            uri = uri,
            dns = dns,
        ).applyOptions(options = options)

        val credentials = requireNotNull(uri.userInfo?.takeIf { it.isNotBlank() })
        val host = uri.serverHost()
        val outbound = server(
            type = if (scheme == "hy2") "hysteria2" else requireNotNull(scheme),
            host = host,
            port = uri.port.takeIf { it != -1 } ?: 443,
            dns = dns,
        )
        require(uri.option(name = "insecure")?.lowercase(locale = Locale.ROOT) !in setOf("1", "true") &&
            uri.option(name = "allowInsecure")?.lowercase(locale = Locale.ROOT) !in setOf("1", "true"))
        when (scheme) {
            "vless" -> {
                require(UUID.fromString(credentials).toString().equals(other = credentials, ignoreCase = true))
                val transport = uri.transport()
                outbound.put("uuid", credentials)
                    .put("flow", uri.option(name = "flow").takeIf { transport == null })
                    .put("tls", uri.streamTls(host = host, defaultSecurity = "none"))
                    .put("transport", transport)
            }
            "trojan" -> {
                val tls = requireNotNull(uri.streamTls(host = host, defaultSecurity = "tls"))
                outbound.put("password", credentials)
                    .put("tls", tls)
                    .put("transport", uri.transport())
            }
            "hysteria2", "hy2" -> {
                require(uri.option(name = "pinSHA256") == null && uri.option(name = "mport") == null)
                outbound.put("password", credentials)
                    .put("tls", uri.tls(host = host))
                    .put("obfs", uri.option(name = "obfs")?.let { obfs ->
                        JSONObject().put("type", obfs)
                            .put("password", requireNotNull(uri.option(name = "obfs-password")))
                    })
            }
            else -> throw IllegalArgumentException("Unsupported VPN profile")
        }
        return outbound.applyOptions(
            options = options,
            explicitFingerprint = uri.option(name = "fp") != null,
        )
    }

    private fun JSONObject.applyOptions(
        options: SingBoxOutboundOptions,
        explicitFingerprint: Boolean = false,
    ): JSONObject = apply {
        if (options.multiplex && optString("type") in setOf("vless", "trojan", "shadowsocks") &&
            optString("flow").isEmpty()
        ) {
            put("multiplex", JSONObject()
                .put("enabled", true)
                .put("protocol", options.muxProtocol)
                .put("max_connections", options.maxConnections.takeIf { it > 0 })
                .put("min_streams", options.minStreams.takeIf { it > 0 })
                .put("max_streams", options.maxStreams.takeIf { it > 0 }))
        }
        optJSONObject("tls")?.let { tls ->
            if (options.tlsFragmentation && !tls.has("reality") && optString("type") != "hysteria2") {
                tls.put("fragment", true)
            }
            if (!tls.has("reality") && optString("type") != "hysteria2") {
                if (!tls.has("min_version") && !tls.has("max_version")) {
                    tls.put("min_version", options.minTlsVersion.takeIf { it.isNotEmpty() })
                    tls.put("max_version", options.maxTlsVersion.takeIf { it.isNotEmpty() })
                }
                if (!tls.has("cipher_suites") && options.cipherSuites.isNotEmpty()) {
                    tls.put("cipher_suites", JSONArray(options.cipherSuites))
                }
                if (!explicitFingerprint && (tls.has("min_version") || tls.has("max_version") || tls.has("cipher_suites"))) {
                    tls.remove("utls")
                }
            }
        }
    }

    private fun shadowsocks(
        uri: Uri,
        dns: SingBoxDnsOptions,
    ): JSONObject {
        require(uri.option(name = "plugin") == null)
        val legacy = if (uri.userInfo == null) {
            val encoded = uri.toString().substringAfter("://").substringBefore('#').substringBefore('?')
            decodeSsCredentials(encoded = encoded).also { require('@' in it) }
        } else {
            null
        }
        val endpoint = legacy?.let { Uri.parse("ss://${it.substringAfterLast('@')}") } ?: uri
        val credentials = legacy?.substringBeforeLast('@') ?: requireNotNull(uri.userInfo).let { userInfo ->
            if (':' in userInfo) userInfo else decodeSsCredentials(encoded = userInfo)
        }
        val separator = credentials.indexOf(':')
        require(separator > 0 && separator < credentials.lastIndex)
        return server(
            type = "shadowsocks",
            host = endpoint.serverHost(),
            port = endpoint.port,
            dns = dns,
        ).put("method", credentials.substring(0, separator))
            .put("password", credentials.substring(separator + 1))
    }

    private fun decodeSsCredentials(encoded: String): String =
        runCatching { Base64.decode(encoded, Base64.URL_SAFE) }
            .getOrElse { Base64.decode(encoded, Base64.DEFAULT) }
            .toString(Charsets.UTF_8)

    private fun server(
        type: String,
        host: String,
        port: Int,
        dns: SingBoxDnsOptions,
    ): JSONObject {
        require(port in 1..65535)
        return JSONObject()
            .put("type", type)
            .put("tag", SingBoxRouteConfig.PROXY)
            .put("server", host)
            .put("server_port", port)
            .put("domain_resolver", if (SingBoxDnsEndpoint.isIpLiteral(host = host)) null else {
                SingBoxDnsConfig.directResolver(options = dns)
            })
    }

    private fun Uri.streamTls(
        host: String,
        defaultSecurity: String,
    ): JSONObject? {
        val security = option(name = "security")?.lowercase(locale = Locale.ROOT) ?: defaultSecurity
        if (security == "none") return null
        require(security in setOf("tls", "xtls", "reality"))
        return tls(host = host)
            .put("utls", JSONObject()
                .put("enabled", true)
                .put("fingerprint", option(name = "fp") ?: "chrome"))
            .put("reality", if (security == "reality") {
                JSONObject()
                    .put("enabled", true)
                    .put("public_key", requireNotNull(option(name = "pbk")))
                    .put("short_id", option(name = "sid") ?: "")
            } else {
                null
            })
    }

    private fun Uri.tls(host: String): JSONObject = JSONObject()
        .put("enabled", true)
        .put("server_name", option(name = "sni") ?: host)
        .put("alpn", option(name = "alpn")?.split(',')?.map { it.trim() }?.let { JSONArray(it) })
        .put("min_version", option(name = "min_version")?.also { require(it in TLS_VERSIONS) })
        .put("max_version", option(name = "max_version")?.also { require(it in TLS_VERSIONS) })
        .put("cipher_suites", option(name = "cipher_suites")?.split(',')?.map { it.trim() }?.let { JSONArray(it) })

    private val TLS_VERSIONS = setOf("1.2", "1.3")

    private fun Uri.transport(): JSONObject? {
        val type = (option(name = "type") ?: option(name = "transport"))?.lowercase(locale = Locale.ROOT)
        if (type == null || type == "tcp") return null
        require(type in setOf("ws", "grpc", "httpupgrade"))
        val authority = option(name = "host") ?: option(name = "authority")
        return JSONObject().put("type", type).apply {
            when (type) {
                "ws" -> put("path", option(name = "path"))
                    .put("headers", authority?.let { JSONObject().put("Host", it) })
                "grpc" -> put("service_name", option(name = "serviceName") ?: option(name = "service_name"))
                "httpupgrade" -> put("path", option(name = "path")).put("host", authority)
            }
        }
    }

    private fun Uri.serverHost(): String = requireNotNull(
        host?.removeSurrounding(prefix = "[", suffix = "]")?.takeIf { it.isNotBlank() },
    )

    private fun Uri.option(name: String): String? = getQueryParameter(name)?.takeIf { it.isNotBlank() }
}
