package com.yasliks.singbox.internal.config;

import com.yasliks.singbox.model.SingBoxDnsOptions;
import com.yasliks.singbox.model.SingBoxTunOptions;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Combines the validated outbound with TUN, DNS, and routing configuration. */
public final class SingBoxConfig {
    private SingBoxConfig() {}

    public static String forVpn(JSONObject outbound, SingBoxTunOptions tun, SingBoxDnsOptions dns,
                         JSONObject route) throws JSONException {
        var addresses = new JSONArray();
        if (tun.getIpMode().getIpv4()) addresses.put("172.19.0.1/30");
        if (tun.getIpMode().getIpv6()) addresses.put("fdfe:dcba:9876::1/126");
        var config = new JSONObject()
            .put("log", new JSONObject().put("level", "warn"))
            .put("inbounds", new JSONArray().put(new JSONObject()
                .put("type", "tun")
                .put("address", addresses)
                .put("mtu", tun.getEffectiveMtu())
                .put("auto_route", true)
                .put("dns_mode", "hijack")))
            .put("outbounds", new JSONArray().put(outbound)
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
