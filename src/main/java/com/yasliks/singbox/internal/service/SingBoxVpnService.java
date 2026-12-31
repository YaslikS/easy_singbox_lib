package com.yasliks.singbox.internal.service;

import static com.yasliks.singbox.internal.service.VpnServiceContract.*;

import android.net.ConnectivityManager;
import android.net.IpPrefix;
import android.net.InetAddresses;
import android.net.VpnService;
import android.content.Intent;
import android.os.ParcelFileDescriptor;
import android.os.IBinder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Messenger;
import android.os.ResultReceiver;
import android.util.Log;
import com.yasliks.singbox.R;
import com.yasliks.singbox.gobridge.Seq;
import com.yasliks.singbox.internal.notification.VpnNotification;
import com.yasliks.singbox.internal.platform.AndroidLocalDns;
import com.yasliks.singbox.internal.platform.AndroidNetworkMonitor;
import com.yasliks.singbox.internal.platform.TunAppRouting;
import com.yasliks.singbox.internal.telemetry.CoreMonitor;
import com.yasliks.singbox.model.SingBoxTraffic;
import io.nekohasekai.libbox.CommandServer;
import io.nekohasekai.libbox.CommandServerHandler;
import io.nekohasekai.libbox.ConnectionOwner;
import io.nekohasekai.libbox.InterfaceUpdateListener;
import io.nekohasekai.libbox.Libbox;
import io.nekohasekai.libbox.OverrideOptions;
import io.nekohasekai.libbox.PlatformInterface;
import io.nekohasekai.libbox.RoutePrefixIterator;
import io.nekohasekai.libbox.SetupOptions;
import io.nekohasekai.libbox.TunOptions;
import java.io.File;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Objects;
import java.util.concurrent.Executors;

public final class SingBoxVpnService extends VpnService {
    private static final String TAG = "SingBoxVpnService";
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private CommandServer core;
    private CoreMonitor coreMonitor;
    private AndroidNetworkMonitor networkMonitor;
    private ParcelFileDescriptor tunnel;
    private ResultReceiver receiver;
    private VpnNotification notification;
    private int selectedProfile = -1;
    private boolean started;
    private boolean failed;
    private volatile boolean closing;
    private IBinder client;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final IBinder.DeathRecipient clientDeath = () -> main.post(this::requestStop);
    private final Messenger commands = new Messenger(new Handler(Looper.getMainLooper(), message -> {
        if (message.what != REQUEST_STOP) return false;
        requestStop();
        return true;
    }));

    @Override
    public IBinder onBind(Intent intent) {
        return MONITOR.equals(intent.getAction()) ? commands.getBinder() : super.onBind(intent);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || STOP.equals(intent.getAction())) {
            requestStop();
            return START_NOT_STICKY;
        }
        if (started || closing) return START_NOT_STICKY;
        started = true;
        receiver = Build.VERSION.SDK_INT >= 33
            ? intent.getParcelableExtra(RECEIVER, ResultReceiver.class)
            : legacyReceiver(intent);
        notification = new VpnNotification(this, intent.getStringExtra(NOTIFICATION_TITLE),
            new Intent(this, SingBoxVpnService.class).setAction(STOP));
        startForeground(VpnNotification.ID, notification.connecting());
        Bundle extras = intent.getExtras();
        client = extras == null ? null : extras.getBinder(CLIENT);
        if (client == null) {
            requestStop();
            return START_NOT_STICKY;
        }
        try {
            client.linkToDeath(clientDeath, 0);
        } catch (android.os.RemoteException disconnected) {
            client = null;
            requestStop();
            return START_NOT_STICKY;
        }
        worker.execute(() -> startCore(intent));
        return START_NOT_STICKY;
    }

    @SuppressWarnings("deprecation")
    private static ResultReceiver legacyReceiver(Intent intent) {
        return intent.getParcelableExtra(RECEIVER);
    }

    private void startCore(Intent intent) {
        if (closing) return;
        String stage = "initializing the core";
        publishLog(4, "Starting sing-box VPN");
        try {
            Seq.setContext(getApplicationContext());
            SetupOptions options = new SetupOptions();
            String directory = getCacheDir().getAbsolutePath();
            options.setBasePath(directory);
            options.setWorkingPath(directory);
            options.setTempPath(directory);
            options.setFixAndroidStack(true);
            options.setLogMaxLines(200);
            Libbox.setup(options);
            stage = "validating the configuration";
            String config;
            File configFile = new File(getCacheDir(), Objects.requireNonNull(intent.getStringExtra(CONFIG)));
            try {
                config = new String(Files.readAllBytes(configFile.toPath()), StandardCharsets.UTF_8);
            } finally {
                configFile.delete();
            }
            boolean proxyOnly = intent.getBooleanExtra(PROXY_ONLY, false);
            Libbox.checkConfig(config);
            if (closing) return;
            networkMonitor = new AndroidNetworkMonitor(getSystemService(ConnectivityManager.class), main);
            var localDns = new AndroidLocalDns(networkMonitor::underlay);
            var packages = intent.getStringArrayListExtra(PACKAGES);
            var excludedRoutes = intent.getStringArrayListExtra(EXCLUDED_ROUTES);
            boolean bypass = intent.getBooleanExtra(BYPASS, false);
            var handler = (CommandServerHandler) Proxy.newProxyInstance(getClassLoader(),
                new Class<?>[] {CommandServerHandler.class}, (proxy, method, args) -> null);
            var platform = (PlatformInterface) Proxy.newProxyInstance(getClassLoader(),
                new Class<?>[] {PlatformInterface.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "openTun" -> {
                        if (proxyOnly) throw new IllegalStateException("TUN is disabled in proxy-only mode");
                        yield openTun((TunOptions) args[0], packages, bypass, excludedRoutes);
                    }
                    case "autoDetectInterfaceControl" -> {
                        if (!protect((int) args[0])) throw new IllegalStateException("Could not protect outbound socket");
                        yield null;
                    }
                    case "startDefaultInterfaceMonitor" -> {
                        networkMonitor.start((InterfaceUpdateListener) args[0]);
                        yield null;
                    }
                    case "closeDefaultInterfaceMonitor" -> {
                        networkMonitor.stop();
                        yield null;
                    }
                    case "usePlatformAutoDetectInterfaceControl" -> !proxyOnly;
                    case "localDNSTransport" -> localDns;
                    case "findConnectionOwner" -> findOwner(
                        (int) args[0], (String) args[1], (int) args[2], (String) args[3], (int) args[4]);
                    case "getInterfaces" -> networkMonitor.interfaces();
                    default -> method.getReturnType() == boolean.class ? false : null;
                });
            core = Libbox.newCommandServer(handler, platform);
            stage = "starting the configured inbounds";
            core.start();
            if (closing) return;
            core.startOrReloadService(config, new OverrideOptions());
            if (closing) return;
            if (!proxyOnly && tunnel == null) throw new IllegalStateException("Core did not request Android TUN");
            publishLog(4, proxyOnly ? "Proxy service started" : "Android VPN tunnel established");
            main.post(() -> {
                if (!closing) notification.connected();
            });
            if (receiver != null) receiver.send(CONNECTED, null);
            startCoreMonitor(intent);
        } catch (Exception failure) {
            if (closing) return;
            failed = true;
            String message = "Could not start sing-box VPN while " + stage + " (" + failure.getClass().getSimpleName() + ")";
            publishLog(2, message);
            Log.e(TAG, message);
            main.post(this::requestStop);
        }
    }

    private void startCoreMonitor(Intent intent) {
        if (receiver == null) return;
        try {
            boolean trackSelection = intent.getBooleanExtra(TRACK_SELECTION, false);
            var titles = intent.getStringArrayListExtra(FALLBACK_TITLES);
            coreMonitor = new CoreMonitor(this::publishTraffic, data -> receiver.send(LOGS, data),
                trackSelection ? index -> main.post(() -> publishSelection(index, titles)) : null);
            coreMonitor.start();
        } catch (Exception failure) {
            if (coreMonitor != null) coreMonitor.close();
            coreMonitor = null;
            publishTraffic(null);
            publishLog(3, "Could not subscribe to core logs and traffic statistics ("
                + failure.getClass().getSimpleName() + ")");
        }
    }

    private void publishSelection(int index, ArrayList<String> titles) {
        if (closing || index < 0 || index == selectedProfile) return;
        selectedProfile = index;
        notification.updateTitle(index > 0 && titles != null && index <= titles.size()
            ? titles.get(index - 1) : null);
        var data = new Bundle();
        data.putInt(PROFILE_INDEX, index);
        receiver.send(PROFILE_SELECTED, data);
    }

    private void publishLog(int level, String message) {
        if (receiver != null) receiver.send(LOGS, CoreMonitor.log(level, message));
    }

    private void publishTraffic(SingBoxTraffic traffic) {
        main.post(() -> {
            if (!closing) notification.updateTraffic(traffic);
        });
        Bundle data = null;
        if (traffic != null) {
            data = new Bundle();
            data.putLong(DOWNLOAD_RATE, traffic.getDownloadBytesPerSecond());
            data.putLong(UPLOAD_RATE, traffic.getUploadBytesPerSecond());
            data.putLong(DOWNLOADED, traffic.getDownloadedBytes());
            data.putLong(UPLOADED, traffic.getUploadedBytes());
        }
        receiver.send(TRAFFIC, data);
    }

    private int openTun(TunOptions options, ArrayList<String> packages, boolean bypass,
                        ArrayList<String> excludedRoutes) throws Exception {
        if (closing) throw new IllegalStateException("VPN start was cancelled");
        Builder builder = new Builder().setSession(getString(R.string.singbox_notification_title))
            .setMtu(options.getMTU());
        TunAppRouting.apply(builder, getPackageManager(), packages, bypass);
        boolean ipv4 = addTunAddresses(builder, options.getInet4Address());
        boolean ipv6 = addTunAddresses(builder, options.getInet6Address());
        if (options.getAutoRoute()) {
            if (options.getStrictRoute()) {
                if (ipv4) builder.addRoute("0.0.0.0", 0);
                if (ipv6) builder.addRoute("::", 0);
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                addTunRoutes(builder, options.getInet4RouteAddress(), ipv4 ? "0.0.0.0" : null);
                addTunRoutes(builder, options.getInet6RouteAddress(), ipv6 ? "::" : null);
                excludeTunRoutes(builder, options.getInet4RouteExcludeAddress());
                excludeTunRoutes(builder, options.getInet6RouteExcludeAddress());
            } else {
                addTunRoutes(builder, options.getInet4RouteRange(), null);
                addTunRoutes(builder, options.getInet6RouteRange(), null);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && excludedRoutes != null) {
                for (String route : excludedRoutes) {
                    String[] parts = route.split("/", -1);
                    if (parts.length != 2) throw new IllegalArgumentException("Expected a CIDR prefix");
                    var address = InetAddresses.parseNumericAddress(parts[0]);
                    if (address.getAddress().length == 4 ? ipv4 : ipv6) {
                        builder.excludeRoute(new IpPrefix(address, Integer.parseInt(parts[1])));
                    }
                }
            }
            if (!"disabled".equals(options.getDNSMode().getValue())) {
                var dnsServers = options.getDNSServerAddress();
                while (dnsServers.hasNext()) builder.addDnsServer(dnsServers.next());
            }
        }
        tunnel = Objects.requireNonNull(builder.establish(), "VPN permission was not granted");
        return tunnel.getFd();
    }

    private static boolean addTunAddresses(Builder builder, RoutePrefixIterator addresses) {
        if (!addresses.hasNext()) return false;
        do {
            var address = addresses.next();
            builder.addAddress(address.address(), address.prefix());
        } while (addresses.hasNext());
        return true;
    }

    private static void addTunRoutes(Builder builder, RoutePrefixIterator routes, String defaultRoute) {
        if (!routes.hasNext() && defaultRoute != null) builder.addRoute(defaultRoute, 0);
        while (routes.hasNext()) {
            var route = routes.next();
            builder.addRoute(route.address(), route.prefix());
        }
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.TIRAMISU)
    private static void excludeTunRoutes(Builder builder, RoutePrefixIterator routes) {
        while (routes.hasNext()) {
            var route = routes.next();
            builder.excludeRoute(new IpPrefix(InetAddresses.parseNumericAddress(route.address()), route.prefix()));
        }
    }

    private ConnectionOwner findOwner(int protocol, String source, int sourcePort, String destination, int destinationPort) {
        var owner = new ConnectionOwner();
        owner.setUserId(-1);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return owner;
        try {
            var manager = getSystemService(ConnectivityManager.class);
            int uid = manager.getConnectionOwnerUid(protocol,
                new InetSocketAddress(source, sourcePort), new InetSocketAddress(destination, destinationPort));
            owner.setUserId(uid);
        } catch (RuntimeException unavailable) {
            // Android may not have an owner for short-lived or already closed sockets.
        }
        return owner;
    }

    @Override
    public void onDestroy() {
        requestStop();
        super.onDestroy();
    }

    private void requestStop() {
        if (closing) return;
        closing = true;
        if (notification != null) notification.stopping();
        if (client != null) client.unlinkToDeath(clientDeath, 0);
        worker.execute(() -> {
            try {
                if (coreMonitor != null) coreMonitor.close();
                if (core != null) {
                    try {
                        core.closeService();
                    } finally {
                        core.close();
                    }
                }
            } catch (Exception failure) {
                String message = "Could not close sing-box (" + failure.getClass().getSimpleName() + ")";
                publishLog(3, message);
                Log.w(TAG, message);
            } finally {
                try {
                    if (networkMonitor != null) networkMonitor.stop();
                    if (tunnel != null) tunnel.close();
                } catch (Exception failure) {
                    String message = "Could not close sing-box TUN (" + failure.getClass().getSimpleName() + ")";
                    publishLog(3, message);
                    Log.w(TAG, message);
                }
                main.post(() -> {
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    if (receiver != null) receiver.send(failed ? FAILED : STOPPED, null);
                    stopSelf();
                });
            }
        });
        worker.shutdown();
    }

    @Override
    public void onRevoke() {
        main.post(this::requestStop);
    }
}
