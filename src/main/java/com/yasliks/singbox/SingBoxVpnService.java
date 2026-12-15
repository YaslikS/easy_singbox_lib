package com.yasliks.singbox;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.net.ConnectivityManager;
import android.net.Uri;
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
import com.yasliks.singbox.gobridge.Seq;
import io.nekohasekai.libbox.CommandServer;
import io.nekohasekai.libbox.CommandServerHandler;
import io.nekohasekai.libbox.ConnectionOwner;
import io.nekohasekai.libbox.InterfaceUpdateListener;
import io.nekohasekai.libbox.Libbox;
import io.nekohasekai.libbox.NetworkInterfaceIterator;
import io.nekohasekai.libbox.OverrideOptions;
import io.nekohasekai.libbox.PlatformInterface;
import io.nekohasekai.libbox.SetupOptions;
import io.nekohasekai.libbox.TunOptions;
import java.lang.reflect.Proxy;
import java.net.NetworkInterface;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Objects;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

public final class SingBoxVpnService extends VpnService {
    public static final String MONITOR = "com.yasliks.singbox.MONITOR";
    public static final String PROFILE = "profile";
    public static final String RECEIVER = "receiver";
    public static final String CLIENT = "client";
    public static final String PACKAGES = "packages";
    public static final String BYPASS = "bypass";
    public static final String STOP = "com.yasliks.singbox.STOP";
    public static final int CONNECTED = 1;
    public static final int STOPPED = 2;
    public static final int FAILED = 3;
    public static final int REQUEST_STOP = 4;
    private static final String TAG = "SingBoxVpnService";
    private static final String CHANNEL = "singbox-vpn";
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private CommandServer core;
    private ParcelFileDescriptor tunnel;
    private ResultReceiver receiver;
    private boolean started;
    private boolean failed;
    private boolean closing;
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
        PendingIntent stop = PendingIntent.getService(this, 0,
            new Intent(this, SingBoxVpnService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel(CHANNEL, getString(R.string.singbox_notification_channel), NotificationManager.IMPORTANCE_LOW));
        startForeground(8201, new Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(getString(R.string.singbox_notification_title))
            .setOngoing(true)
            .addAction(new Notification.Action.Builder(null, getString(R.string.singbox_disconnect), stop).build())
            .build());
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
        worker.execute(() -> startCore(intent.getStringExtra(PROFILE),
            intent.getStringArrayListExtra(PACKAGES), intent.getBooleanExtra(BYPASS, false)));
        return START_NOT_STICKY;
    }

    @SuppressWarnings("deprecation")
    private static ResultReceiver legacyReceiver(Intent intent) {
        return intent.getParcelableExtra(RECEIVER);
    }

    private void startCore(String profile, ArrayList<String> packages, boolean bypass) {
        try {
            Seq.setContext(getApplicationContext());
            SetupOptions options = new SetupOptions();
            String directory = getCacheDir().getAbsolutePath();
            options.setBasePath(directory);
            options.setWorkingPath(directory);
            options.setTempPath(directory);
            options.setFixAndroidStack(true);
            Libbox.setup(options);
            String config = buildConfig(profile.trim());
            Libbox.checkConfig(config);
            var handler = (CommandServerHandler) Proxy.newProxyInstance(getClassLoader(),
                new Class<?>[] {CommandServerHandler.class}, (proxy, method, args) -> null);
            var platform = (PlatformInterface) Proxy.newProxyInstance(getClassLoader(),
                new Class<?>[] {PlatformInterface.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "openTun" -> openTun((TunOptions) args[0], packages, bypass);
                    case "autoDetectInterfaceControl" -> {
                        if (!protect((int) args[0])) throw new IllegalStateException("Could not protect outbound socket");
                        yield null;
                    }
                    case "startDefaultInterfaceMonitor" -> {
                        reportInterface((InterfaceUpdateListener) args[0]);
                        yield null;
                    }
                    case "usePlatformAutoDetectInterfaceControl" -> true;
                    case "findConnectionOwner" -> findOwner(
                        (int) args[0], (String) args[1], (int) args[2], (String) args[3], (int) args[4]);
                    case "getInterfaces" -> new NetworkInterfaceIterator() {
                        public boolean hasNext() { return false; }
                        public io.nekohasekai.libbox.NetworkInterface next() { return null; }
                    };
                    default -> method.getReturnType() == boolean.class ? false : null;
                });
            core = Libbox.newCommandServer(handler, platform);
            core.start();
            core.startOrReloadService(config, new OverrideOptions());
            if (tunnel == null) throw new IllegalStateException("Core did not request Android TUN");
            if (receiver != null) receiver.send(CONNECTED, null);
        } catch (Exception failure) {
            failed = true;
            Log.e(TAG, "Could not start sing-box VPN: " + failure.getClass().getSimpleName());
            main.post(this::requestStop);
        }
    }

    private int openTun(TunOptions options, ArrayList<String> packages, boolean bypass) throws Exception {
        Builder builder = new Builder().setSession(getString(R.string.singbox_notification_title))
            .setMtu(options.getMTU());
        if (packages != null) {
            for (String packageName : packages) {
                if (bypass) builder.addDisallowedApplication(packageName);
                else builder.addAllowedApplication(packageName);
            }
        }
        var addresses = options.getInet4Address();
        while (addresses.hasNext()) {
            var address = addresses.next();
            builder.addAddress(address.address(), address.prefix());
        }
        builder.addRoute("0.0.0.0", 0).addDnsServer("172.19.0.2");
        tunnel = Objects.requireNonNull(builder.establish(), "VPN permission was not granted");
        return tunnel.getFd();
    }

    private void reportInterface(InterfaceUpdateListener listener) throws Exception {
        var manager = getSystemService(ConnectivityManager.class);
        var properties = manager.getLinkProperties(manager.getActiveNetwork());
        if (properties == null || properties.getInterfaceName() == null) return;
        var network = NetworkInterface.getByName(properties.getInterfaceName());
        if (network != null) listener.updateDefaultInterface(network.getName(), network.getIndex(), false, false);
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

    private static String buildConfig(String profile) throws Exception {
        Uri link = Uri.parse(profile);
        if (!"vless".equals(link.getScheme()) || !"reality".equals(link.getQueryParameter("security"))) {
            throw new IllegalArgumentException("Expected a VLESS REALITY profile");
        }
        JSONObject proxy = new JSONObject()
            .put("type", "vless").put("tag", "proxy")
            .put("server", link.getHost()).put("server_port", link.getPort())
            .put("uuid", link.getUserInfo()).put("flow", link.getQueryParameter("flow"))
            .put("tls", new JSONObject().put("enabled", true).put("server_name", link.getQueryParameter("sni"))
                .put("utls", new JSONObject().put("enabled", true).put("fingerprint", link.getQueryParameter("fp")))
                .put("reality", new JSONObject().put("enabled", true)
                    .put("public_key", link.getQueryParameter("pbk")).put("short_id", link.getQueryParameter("sid"))));
        return new JSONObject()
            .put("log", new JSONObject().put("disabled", true))
            .put("inbounds", new JSONArray().put(new JSONObject().put("type", "tun")
                .put("address", new JSONArray().put("172.19.0.1/30"))
                .put("mtu", 1400).put("stack", "gvisor").put("auto_route", true)))
            .put("outbounds", new JSONArray().put(proxy))
            .put("dns", new JSONObject().put("servers", new JSONArray().put(new JSONObject()
                .put("tag", "remote").put("type", "https").put("server", "1.1.1.1").put("detour", "proxy")))
                .put("final", "remote").put("strategy", "ipv4_only"))
            .put("route", new JSONObject().put("rules", new JSONArray()
                .put(new JSONObject().put("action", "sniff"))
                .put(new JSONObject().put("protocol", "dns").put("action", "hijack-dns")))
                .put("final", "proxy"))
            .toString();
    }

    @Override
    public void onDestroy() {
        requestStop();
        super.onDestroy();
    }

    private void requestStop() {
        if (closing) return;
        closing = true;
        if (client != null) client.unlinkToDeath(clientDeath, 0);
        worker.execute(() -> {
            try {
                if (core != null) {
                    try {
                        core.closeService();
                    } finally {
                        core.close();
                    }
                }
            } catch (Exception failure) {
                Log.w(TAG, "Could not close sing-box");
            } finally {
                try {
                    if (tunnel != null) tunnel.close();
                } catch (Exception failure) {
                    Log.w(TAG, "Could not close sing-box TUN");
                }
                main.post(() -> {
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    stopSelf();
                    if (receiver != null) receiver.send(failed ? FAILED : STOPPED, null);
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
