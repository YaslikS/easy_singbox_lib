package com.yasliks.singbox.internal.platform;

import android.content.pm.PackageManager;
import android.net.VpnService;
import java.util.Collection;
import java.util.LinkedHashSet;

/** Applies a package allowlist or denylist before Android establishes the tunnel. */
public final class TunAppRouting {
    private TunAppRouting() {}

    public static void apply(
        VpnService.Builder builder,
        PackageManager packageManager,
        Collection<String> packages,
        boolean bypass
    ) {
        if (packages == null || packages.isEmpty()) return;

        boolean added = false;
        for (String packageName : new LinkedHashSet<>(packages)) {
            if (packageName == null || packageName.trim().isEmpty()) continue;
            try {
                if (bypass) {
                    builder.addDisallowedApplication(packageName);
                } else {
                    // Some Android builds accept unknown names without adding a UID.
                    packageManager.getApplicationInfo(packageName, 0);
                    builder.addAllowedApplication(packageName);
                }
                added = true;
            } catch (PackageManager.NameNotFoundException missingPackage) {
                // A package can be removed between selection and tunnel setup.
            }
        }
        if (!bypass && !added) {
            throw new IllegalStateException("No selected applications could be added to the VPN");
        }
    }
}
