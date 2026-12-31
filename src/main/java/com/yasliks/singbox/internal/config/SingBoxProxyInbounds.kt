package com.yasliks.singbox.internal.config

import com.yasliks.singbox.model.SingBoxProxyOptions
import org.json.JSONArray
import org.json.JSONObject

internal object SingBoxProxyInbounds {
    fun create(options: SingBoxProxyOptions): JSONArray = JSONArray().apply {
        require(!options.proxyOnly || options.localPort != null || options.lanPort != null)
        options.localPort?.let { port ->
            put(listener(
                address = "127.0.0.1",
                port = port,
                authenticate = options.requireLocalPassword,
                options = options,
                type = if (options.localHttpPort == null) "mixed" else "socks",
            ))
        }
        options.lanPort?.let { port ->
            put(listener(
                address = "0.0.0.0",
                port = port,
                authenticate = true,
                options = options,
                type = if (options.lanHttpPort == null) "mixed" else "socks",
            ))
        }
        options.localHttpPort?.let { port ->
            put(listener(
                address = "127.0.0.1",
                port = port,
                authenticate = options.requireLocalPassword,
                options = options,
                type = "http",
            ))
        }
        options.lanHttpPort?.let { port ->
            put(listener(
                address = "0.0.0.0",
                port = port,
                authenticate = true,
                options = options,
                type = "http",
            ))
        }
    }

    private fun listener(
        address: String,
        port: Int,
        authenticate: Boolean,
        options: SingBoxProxyOptions,
        type: String,
    ): JSONObject = JSONObject()
        .put("type", type)
        .put("listen", address)
        .put("listen_port", port)
        .apply {
            if (authenticate) {
                put("users", JSONArray().put(JSONObject()
                    .put("username", options.username)
                    .put("password", options.password)))
            }
        }
}
