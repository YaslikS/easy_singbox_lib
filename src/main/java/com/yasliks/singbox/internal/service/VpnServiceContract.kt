package com.yasliks.singbox.internal.service

/** Private IPC shared by the SDK facade and its VPN process. */
internal object VpnServiceContract {
    const val MONITOR = "com.yasliks.singbox.MONITOR"
    const val STOP = "com.yasliks.singbox.STOP"
    const val OPENED_FROM_NOTIFICATION = "com.yasliks.singbox.OPENED_FROM_VPN_NOTIFICATION"
    const val OUTBOUND_CONFIG = "outboundConfig"
    const val NOTIFICATION_TITLE = "notificationTitle"
    const val TUN_MTU = "tunMtu"
    const val TUN_IP_MODE = "tunIpMode"
    const val REMOTE_DNS = "remoteDns"
    const val DIRECT_DNS = "directDns"
    const val REMOTE_DNS_STRATEGY = "remoteDnsStrategy"
    const val DIRECT_DNS_STRATEGY = "directDnsStrategy"
    const val FAKE_IP = "fakeIp"
    const val ROUTE_CONFIG = "routeConfig"
    const val RECEIVER = "receiver"
    const val CLIENT = "client"
    const val PACKAGES = "packages"
    const val BYPASS = "bypass"

    const val CONNECTED = 1
    const val STOPPED = 2
    const val FAILED = 3
    const val REQUEST_STOP = 4
    const val TRAFFIC = 5
    const val LOGS = 6
    const val DOWNLOAD_RATE = "downloadRate"
    const val UPLOAD_RATE = "uploadRate"
    const val DOWNLOADED = "downloaded"
    const val UPLOADED = "uploaded"
    const val LOG_LEVELS = "logLevels"
    const val LOG_MESSAGES = "logMessages"
}
