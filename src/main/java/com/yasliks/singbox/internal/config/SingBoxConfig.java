package com.yasliks.singbox.internal.config;

import com.yasliks.singbox.model.SingBoxDnsOptions;
import com.yasliks.singbox.model.SingBoxTunOptions;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Combines the proxy outbounds with TUN, DNS, and routing configuration. */
public final class SingBoxConfig {
    private SingBoxConfig() {}

    public static String forVpn(JSONArray outbounds, SingBoxTunOptions tun, SingBoxDnsOptions dns,
                         JSONObject route, JSONArray inbounds, boolean proxyOnly, String logLevel) throws JSONException {
        if (!proxyOnly) {
            var addresses = new JSONArray();
            if (tun.getIpMode().getIpv4()) addresses.put("172.19.0.1/30");
            if (tun.getIpMode().getIpv6()) addresses.put("fdfe:dcba:9876::1/126");
            inbounds.put(new JSONObject()
                .put("type", "tun")
                .put("address", addresses)
                .put("mtu", tun.getEffectiveMtu())
                .put("auto_route", true)
                .put("strict_route", tun.getStrictRoute())
                .put("dns_mode", "hijack"));
        }
        var config = new JSONObject()
            .put("log", new JSONObject().put("level", logLevel))
            .put("inbounds", inbounds)
            .put("outbounds", outbounds
                .put(new JSONObject().put("type", "direct").put("tag", SingBoxRouteConfig.DIRECT)))
            .put("dns", SingBoxDnsConfig.create(dns, SingBoxRouteConfig.PROXY, tun.getIpMode()))
            .put("route", route);
        if (route.has("rule_set")) {
            config.put("experimental", new JSONObject()
                .put("cache_file", new JSONObject().put("enabled", true)));
        }
        return config.toString();
    }

}
