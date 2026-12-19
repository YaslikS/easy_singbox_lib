package com.yasliks.singbox.internal.config

import java.net.URI
import java.util.Locale

internal data class SingBoxDnsEndpoint(
    val type: String,
    val host: String? = null,
    val port: Int? = null,
    val path: String? = null,
) {
    val needsResolver: Boolean get() = host?.let { !isIpLiteral(host = it) } ?: false

    companion object {
        fun parse(input: String): SingBoxDnsEndpoint? {
            val text = input.trim()
            if (text.isEmpty() || text.length > 2048) return null
            if (text.equals(other = "local", ignoreCase = true)) return SingBoxDnsEndpoint(type = "local")
            val uri = runCatching {
                URI(if ("://" in text) text else if (':' in text && !text.startsWith(prefix = "[")) {
                    "udp://[$text]"
                } else {
                    "udp://$text"
                })
            }.getOrNull() ?: return null
            val type = uri.scheme?.lowercase(locale = Locale.ROOT) ?: return null
            if (type !in setOf("udp", "tcp", "https") || uri.rawUserInfo != null ||
                uri.rawQuery != null || uri.rawFragment != null || uri.port != -1 && uri.port !in 1..65535
            ) return null
            val host = uri.host?.removeSurrounding(prefix = "[", suffix = "]") ?: return null
            if ('%' in host || "://" !in text && !isIpLiteral(host = host)) return null
            val path = uri.rawPath.orEmpty()
            if (type != "https" && path.isNotEmpty()) return null
            return SingBoxDnsEndpoint(
                type = type,
                host = host,
                port = uri.port.takeIf { it != -1 },
                path = if (type == "https") path.ifEmpty { "/dns-query" } else null,
            )
        }

        fun isIpLiteral(host: String): Boolean {
            if (':' in host) return true // IPv6 syntax has already been checked by the URI parser.
            val octets = host.split('.')
            return octets.size == 4 && octets.all { (it.toIntOrNull() ?: -1) in 0..255 }
        }
    }
}
