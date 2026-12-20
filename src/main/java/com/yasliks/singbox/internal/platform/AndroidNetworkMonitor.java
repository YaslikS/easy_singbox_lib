package com.yasliks.singbox.internal.platform;

import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Handler;
import android.system.OsConstants;
import android.util.Log;
import io.nekohasekai.libbox.InterfaceUpdateListener;
import io.nekohasekai.libbox.Libbox;
import io.nekohasekai.libbox.NetworkInterfaceIterator;
import io.nekohasekai.libbox.StringIterator;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

/** Bridges Android underlay networks to the native core. */
public final class AndroidNetworkMonitor {
    private static final String TAG = "SingBoxNetwork";
    private static final NetworkRequest REQUEST = new NetworkRequest.Builder()
        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        .build();

    private final ConnectivityManager connectivity;
    private final Handler callbackHandler;
    private volatile Subscription subscription;

    public AndroidNetworkMonitor(ConnectivityManager connectivity, Handler callbackHandler) {
        this.connectivity = connectivity;
        this.callbackHandler = callbackHandler;
    }

    public synchronized void start(InterfaceUpdateListener listener) {
        stop();
        Subscription current = new Subscription(listener);
        subscription = current;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                connectivity.registerBestMatchingNetworkCallback(REQUEST, current, callbackHandler);
            } else {
                connectivity.registerNetworkCallback(REQUEST, current, callbackHandler);
            }
        } catch (RuntimeException failure) {
            subscription = null;
            throw failure;
        }
        current.refresh(null, null);
    }

    public synchronized void stop() {
        Subscription current = subscription;
        subscription = null;
        if (current == null) return;
        try {
            connectivity.unregisterNetworkCallback(current);
        } catch (IllegalArgumentException alreadyUnregistered) {
            Log.w(TAG, "Network callback was already unregistered");
        }
    }

    public Network underlay() {
        Subscription current = subscription;
        return current == null ? null : current.underlay;
    }

    public Network currentPhysicalNetwork() {
        AndroidLink link = bestLink(null, null);
        return link == null ? null : link.network();
    }

    public NetworkInterfaceIterator interfaces() {
        var interfaces = new LinkedHashMap<String, io.nekohasekai.libbox.NetworkInterface>();
        for (Network network : networks()) {
            AndroidLink link = readLink(network);
            if (link == null || interfaces.containsKey(link.device().getName())) continue;
            try {
                interfaces.put(link.device().getName(), toCoreInterface(link));
            } catch (SocketException unavailable) {
                // The device may disappear while building the snapshot.
            }
        }
        var iterator = interfaces.values().iterator();
        return new NetworkInterfaceIterator() {
            @Override public boolean hasNext() { return iterator.hasNext(); }
            @Override public io.nekohasekai.libbox.NetworkInterface next() { return iterator.next(); }
        };
    }

    @SuppressWarnings("deprecation") // A synchronous snapshot is required before callbacks arrive.
    private Network[] networks() {
        return connectivity.getAllNetworks();
    }

    private AndroidLink readLink(Network network) {
        if (network == null) return null;
        NetworkCapabilities capabilities = connectivity.getNetworkCapabilities(network);
        if (capabilities == null || !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            || !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return null;
        LinkProperties properties = connectivity.getLinkProperties(network);
        if (properties == null || properties.getInterfaceName() == null) return null;
        try {
            NetworkInterface device = NetworkInterface.getByName(properties.getInterfaceName());
            return device != null && device.getIndex() > 0
                ? new AndroidLink(network, device, properties, capabilities) : null;
        } catch (SocketException unavailable) {
            return null;
        }
    }

    private AndroidLink bestLink(Network preferred, Network lost) {
        if (preferred != null && !preferred.equals(lost)) {
            AndroidLink best = readLink(preferred);
            if (best != null) return best;
        }
        Network active = connectivity.getActiveNetwork();
        AndroidLink best = active != null && !active.equals(lost) ? readLink(active) : null;
        if (best != null) return best;
        for (Network network : networks()) {
            if (network.equals(lost)) continue;
            AndroidLink candidate = readLink(network);
            if (candidate == null) continue;
            if (candidate.capabilities().hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return candidate;
            if (best == null) best = candidate;
        }
        return best;
    }

    private static io.nekohasekai.libbox.NetworkInterface toCoreInterface(AndroidLink link) throws SocketException {
        var result = new io.nekohasekai.libbox.NetworkInterface();
        var device = link.device();
        var properties = link.properties();
        var capabilities = link.capabilities();
        result.setName(device.getName());
        result.setIndex(device.getIndex());
        result.setMTU(device.getMTU());
        int flags = device.isUp() ? OsConstants.IFF_UP | OsConstants.IFF_RUNNING : 0;
        if (device.isLoopback()) flags |= OsConstants.IFF_LOOPBACK;
        if (device.isPointToPoint()) flags |= OsConstants.IFF_POINTOPOINT;
        if (device.supportsMulticast()) flags |= OsConstants.IFF_MULTICAST;
        result.setFlags(flags);
        result.setType(interfaceType(capabilities));
        result.setMetered(link.metered());

        List<String> addresses = new ArrayList<>();
        for (var address : properties.getLinkAddresses()) {
            addresses.add(address(address.getAddress()) + "/" + address.getPrefixLength());
        }
        result.setAddresses(strings(addresses));
        List<String> dns = new ArrayList<>();
        for (InetAddress server : properties.getDnsServers()) dns.add(address(server));
        result.setDNSServer(strings(dns));
        String domains = properties.getDomains();
        result.setDNSSearchDomain(strings(domains == null || domains.trim().isEmpty()
            ? Collections.emptyList() : Arrays.asList(domains.trim().split("[,\\s]+"))));

        List<String> gateways = new ArrayList<>();
        for (var route : properties.getRoutes()) {
            if (route.isDefaultRoute() && route.hasGateway()) gateways.add(address(route.getGateway()));
        }
        result.setGateway(strings(gateways));
        return result;
    }

    private static int interfaceType(NetworkCapabilities capabilities) {
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return Libbox.InterfaceTypeWIFI;
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return Libbox.InterfaceTypeCellular;
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return Libbox.InterfaceTypeEthernet;
        return Libbox.InterfaceTypeOther;
    }

    private static String address(InetAddress address) {
        String host = address.getHostAddress();
        int zone = host.indexOf('%');
        return zone == -1 ? host : host.substring(0, zone);
    }

    private static StringIterator strings(List<String> values) {
        Iterator<String> iterator = values.iterator();
        return new StringIterator() {
            @Override public int len() { return values.size(); }
            @Override public boolean hasNext() { return iterator.hasNext(); }
            @Override public String next() { return iterator.next(); }
        };
    }

    private record AndroidLink(Network network, NetworkInterface device, LinkProperties properties,
                               NetworkCapabilities capabilities) {
        boolean metered() {
            return !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        }
    }

    private record DefaultInterface(String name, int index, boolean metered, LinkProperties properties) {}

    private final class Subscription extends ConnectivityManager.NetworkCallback {
        private final InterfaceUpdateListener listener;
        private DefaultInterface previous;
        private volatile Network underlay;

        Subscription(InterfaceUpdateListener listener) {
            this.listener = listener;
        }

        @Override public void onAvailable(Network network) { changed(network); }
        @Override public void onLinkPropertiesChanged(Network network, LinkProperties properties) { changed(network); }
        @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) { changed(network); }
        @Override public void onLost(Network network) { refresh(null, network); }

        private void changed(Network network) {
            refresh(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? network : null, null);
        }

        private synchronized void refresh(Network preferred, Network lost) {
            if (subscription != this) return;
            AndroidLink link = bestLink(preferred, lost);
            underlay = link == null ? null : link.network();
            DefaultInterface updated = link == null
                ? new DefaultInterface("", -1, false, null)
                : new DefaultInterface(link.device().getName(), link.device().getIndex(), link.metered(), link.properties());
            if (subscription != this || Objects.equals(previous, updated)) return;
            previous = updated;
            try {
                listener.updateDefaultInterface(updated.name(), updated.index(), updated.metered(), false);
            } catch (RuntimeException failure) {
                Log.w(TAG, "Could not report the default network interface");
            }
        }
    }
}
