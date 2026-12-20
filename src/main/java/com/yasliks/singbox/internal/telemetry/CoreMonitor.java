package com.yasliks.singbox.internal.telemetry;

import static com.yasliks.singbox.internal.service.VpnServiceContract.LOG_LEVELS;
import static com.yasliks.singbox.internal.service.VpnServiceContract.LOG_MESSAGES;

import android.os.Bundle;
import android.util.Log;
import com.yasliks.singbox.internal.config.SingBoxOutboundGroup;
import com.yasliks.singbox.internal.config.SingBoxRouteConfig;
import com.yasliks.singbox.model.SingBoxTraffic;
import io.nekohasekai.libbox.CommandClient;
import io.nekohasekai.libbox.CommandClientHandler;
import io.nekohasekai.libbox.CommandClientOptions;
import io.nekohasekai.libbox.ConnectionEvents;
import io.nekohasekai.libbox.Libbox;
import io.nekohasekai.libbox.LogEntry;
import io.nekohasekai.libbox.LogIterator;
import io.nekohasekai.libbox.OutboundGroupItemIterator;
import io.nekohasekai.libbox.OutboundGroupIterator;
import io.nekohasekai.libbox.StatusMessage;
import io.nekohasekai.libbox.StringIterator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.regex.Pattern;

/** Owns core telemetry subscriptions for one VPN session. */
public final class CoreMonitor implements CommandClientHandler, AutoCloseable {
    private static final String TAG = "SingBoxMonitor";
    private static final int LOG_BATCH_SIZE = 24;
    private static final int MAX_LOG_MESSAGE_LENGTH = 1024;
    private static final int CORE_WARNING_LEVEL = 3;
    private static final Pattern TERMINAL_ESCAPE = Pattern.compile("\u001B\\[[0-?]*[ -/]*[@-~]");
    private final Consumer<SingBoxTraffic> onTraffic;
    private final Consumer<Bundle> onLogs;
    private final IntConsumer onProfileSelected;
    private final CommandClient client;
    private volatile boolean closed;

    public CoreMonitor(Consumer<SingBoxTraffic> onTraffic, Consumer<Bundle> onLogs, IntConsumer onProfileSelected) {
        this.onTraffic = onTraffic;
        this.onLogs = onLogs;
        this.onProfileSelected = onProfileSelected;
        CommandClientOptions options = new CommandClientOptions();
        options.addCommand(Libbox.CommandStatus);
        options.addCommand(Libbox.CommandLog);
        if (onProfileSelected != null) options.addCommand(Libbox.CommandGroup);
        // The core reports byte deltas over this interval.
        options.setStatusInterval(TimeUnit.SECONDS.toNanos(1));
        client = Libbox.newCommandClient(this, options);
    }

    public void start() throws Exception {
        client.connect();
    }

    @Override
    public void close() {
        closed = true;
        try {
            client.disconnect();
        } catch (Exception failure) {
            Log.w(TAG, "Could not disconnect the telemetry client");
        }
    }

    @Override
    public void writeStatus(StatusMessage status) {
        if (closed) return;
        onTraffic.accept(status.getTrafficAvailable()
            ? new SingBoxTraffic(status.getDownlink(), status.getUplink(),
                status.getDownlinkTotal(), status.getUplinkTotal())
            : null);
    }

    @Override
    public void disconnected(String message) {
        if (!closed) onLogs.accept(log(3, "A core telemetry stream ended"));
    }

    @Override
    public void writeLogs(LogIterator logs) {
        while (!closed && logs.hasNext()) {
            int[] levels = new int[LOG_BATCH_SIZE];
            ArrayList<String> messages = new ArrayList<>(LOG_BATCH_SIZE);
            while (messages.size() < LOG_BATCH_SIZE && logs.hasNext()) {
                LogEntry entry = logs.next();
                int level = entry.getLevel();
                // The native platform writer can receive messages below the configured level.
                if (level > CORE_WARNING_LEVEL) continue;
                levels[messages.size()] = level;
                String message = TERMINAL_ESCAPE.matcher(entry.getMessage()).replaceAll("");
                messages.add(message.substring(0, Math.min(message.length(), MAX_LOG_MESSAGE_LENGTH)));
            }
            if (!closed && !messages.isEmpty()) {
                onLogs.accept(logs(Arrays.copyOf(levels, messages.size()), messages));
            }
        }
    }

    public static Bundle log(int level, String message) {
        ArrayList<String> messages = new ArrayList<>(1);
        messages.add(message);
        return logs(new int[] {level}, messages);
    }

    private static Bundle logs(int[] levels, ArrayList<String> messages) {
        Bundle data = new Bundle();
        data.putIntArray(LOG_LEVELS, levels);
        data.putStringArrayList(LOG_MESSAGES, messages);
        return data;
    }

    @Override public void connected() {}
    @Override public void clearLogs() {}
    @Override public void initializeClashMode(StringIterator modes, String currentMode) {}
    @Override public void setDefaultLogLevel(int level) {}
    @Override public void updateClashMode(String mode) {}
    @Override public void writeConnectionEvents(ConnectionEvents events) {}
    @Override
    public void writeGroups(OutboundGroupIterator groups) {
        if (onProfileSelected == null) return;
        while (!closed && groups.hasNext()) {
            var group = groups.next();
            if (!SingBoxRouteConfig.PROXY.equals(group.getTag()) || !"urltest".equals(group.getType())) continue;
            String selected = group.getSelected();
            String prefix = SingBoxOutboundGroup.PROFILE_TAG_PREFIX;
            if (selected == null || !selected.startsWith(prefix)) return;
            try {
                onProfileSelected.accept(Integer.parseInt(selected.substring(prefix.length())));
            } catch (NumberFormatException ignored) {
                // The selected tag does not identify a subscription profile.
            }
            return;
        }
    }
    @Override public void writeOutbounds(OutboundGroupItemIterator outbounds) {}
}
