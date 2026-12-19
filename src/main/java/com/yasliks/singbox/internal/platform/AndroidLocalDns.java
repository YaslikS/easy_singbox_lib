package com.yasliks.singbox.internal.platform;

import android.net.DnsResolver;
import android.net.Network;
import android.os.Build;
import android.os.CancellationSignal;
import io.nekohasekai.libbox.ExchangeContext;
import io.nekohasekai.libbox.LocalDNSTransport;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Resolves local DNS against the Android underlay, never through the VPN itself. */
public final class AndroidLocalDns implements LocalDNSTransport {
    private static final int SERVER_FAILURE = 2;
    private static final int NAME_ERROR = 3;
    private final Supplier<Network> network;

    public AndroidLocalDns(Supplier<Network> network) {
        this.network = network;
    }

    @Override public boolean raw() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q;
    }

    @Override public void exchange(ExchangeContext context, byte[] request) throws Exception {
        Network underlay = network.get();
        if (underlay == null || !raw()) {
            context.errorCode(SERVER_FAILURE);
            return;
        }
        exchangeRaw(context, request, underlay);
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.Q)
    private static void exchangeRaw(ExchangeContext context, byte[] request, Network underlay) throws Exception {
        var result = new CompletableFuture<byte[]>();
        var cancellation = new CancellationSignal();
        context.onCancel(() -> {
            cancellation.cancel();
            result.cancel(false);
        });
        DnsResolver.getInstance().rawQuery(underlay, request, DnsResolver.FLAG_EMPTY,
            Runnable::run, cancellation, new DnsResolver.Callback<byte[]>() {
                @Override public void onAnswer(byte[] answer, int rcode) {
                    result.complete(answer);
                }

                @Override public void onError(DnsResolver.DnsException error) {
                    result.completeExceptionally(error);
                }
            });
        try {
            context.rawSuccess(result.get(10, TimeUnit.SECONDS));
        } finally {
            cancellation.cancel();
        }
    }

    @Override public void lookup(ExchangeContext context, String family, String domain) {
        Network underlay = network.get();
        if (underlay == null) {
            context.errorCode(SERVER_FAILURE);
            return;
        }
        try {
            var matches = new ArrayList<String>();
            for (InetAddress address : underlay.getAllByName(domain)) {
                if ((address instanceof Inet4Address) != "ip4".equals(family)) continue;
                String host = address.getHostAddress();
                int zone = host.indexOf('%');
                matches.add(zone < 0 ? host : host.substring(0, zone));
            }
            context.success(String.join("\n", matches));
        } catch (UnknownHostException unknown) {
            context.errorCode(NAME_ERROR);
        }
    }
}
