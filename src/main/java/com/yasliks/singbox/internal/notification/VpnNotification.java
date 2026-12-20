package com.yasliks.singbox.internal.notification;

import static com.yasliks.singbox.internal.service.VpnServiceContract.OPENED_FROM_NOTIFICATION;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.text.format.Formatter;
import com.yasliks.singbox.R;
import com.yasliks.singbox.model.SingBoxTraffic;
import java.util.Objects;

/** Renders the ongoing VPN notification from the service's main thread. */
public final class VpnNotification {
    public static final int ID = 8201;
    private static final String CHANNEL = "singbox-vpn";
    private final Context context;
    private final NotificationManager manager;
    private final PendingIntent open;
    private final PendingIntent stop;
    private final String initialTitle;
    private String title;
    private final Icon appIcon;
    private SingBoxTraffic lastTraffic;

    public VpnNotification(Context context, String title, Intent stopIntent) {
        this.context = context;
        this.initialTitle = title == null || title.trim().isEmpty()
            ? context.getString(R.string.singbox_notification_title) : title;
        this.title = initialTitle;
        manager = context.getSystemService(NotificationManager.class);
        int icon = context.getApplicationInfo().icon;
        appIcon = icon == 0 ? null : Icon.createWithResource(context, icon);
        NotificationChannel channel = new NotificationChannel(CHANNEL,
            context.getString(R.string.singbox_notification_channel), NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        channel.setSound(null, null);
        channel.enableVibration(false);
        manager.createNotificationChannel(channel);
        stop = PendingIntent.getService(context, 0, stopIntent, PendingIntent.FLAG_IMMUTABLE);
        Intent launch = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        open = launch == null ? null : PendingIntent.getActivity(context, 0,
            launch.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(OPENED_FROM_NOTIFICATION, true),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    public Notification connecting() {
        return builder()
            .setContentText(context.getString(R.string.singbox_connecting))
            .addAction(action(R.string.singbox_cancel))
            .build();
    }

    public void connected() {
        manager.notify(ID, connectedNotification(null));
    }

    public void updateTraffic(SingBoxTraffic traffic) {
        if (Objects.equals(lastTraffic, traffic)) return;
        lastTraffic = traffic;
        manager.notify(ID, connectedNotification(traffic));
    }

    public void updateTitle(String selectedTitle) {
        String updated = selectedTitle == null || selectedTitle.trim().isEmpty() ? initialTitle : selectedTitle;
        if (title.equals(updated)) return;
        title = updated;
        manager.notify(ID, connectedNotification(lastTraffic));
    }

    public void stopping() {
        manager.notify(ID, builder().setContentText(context.getString(R.string.singbox_disconnecting)).build());
    }

    private Notification connectedNotification(SingBoxTraffic traffic) {
        String speed = context.getString(R.string.singbox_notification_speed,
            format(traffic == null ? 0 : traffic.getDownloadBytesPerSecond()),
            format(traffic == null ? 0 : traffic.getUploadBytesPerSecond()));
        String total = context.getString(R.string.singbox_notification_total,
            format(traffic == null ? 0 : traffic.getDownloadedBytes()),
            format(traffic == null ? 0 : traffic.getUploadedBytes()));
        return builder()
            .setContentText(speed)
            .setStyle(new Notification.BigTextStyle().bigText(speed + "\n" + total))
            .addAction(action(R.string.singbox_disconnect))
            .build();
    }

    private Notification.Builder builder() {
        Notification.Builder builder = new Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_singbox_vpn_shield)
            .setLargeIcon(appIcon)
            .setContentIntent(open)
            .setContentTitle(title)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setColor(Color.rgb(76, 175, 80))
            .setOngoing(true)
            .setOnlyAlertOnce(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        if (Build.VERSION.SDK_INT >= 36) {
            int length = title.codePointCount(0, title.length());
            String shortTitle = length > 8 ? title.substring(0, title.offsetByCodePoints(0, 7)).trim() + "…" : title;
            builder.setRequestPromotedOngoing(true).setShortCriticalText(shortTitle);
        }
        return builder;
    }

    private Notification.Action action(int label) {
        return new Notification.Action.Builder(null, context.getString(label), stop).build();
    }

    private String format(long bytes) {
        return Formatter.formatShortFileSize(context, bytes);
    }
}
