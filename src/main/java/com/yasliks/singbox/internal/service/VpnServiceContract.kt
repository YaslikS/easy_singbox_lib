package com.yasliks.singbox.internal.service

/** Private IPC shared by the SDK facade and its VPN process. */
internal object VpnServiceContract {
    const val MONITOR = "com.yasliks.singbox.MONITOR"
    const val STOP = "com.yasliks.singbox.STOP"
    const val OPENED_FROM_NOTIFICATION = "com.yasliks.singbox.OPENED_FROM_VPN_NOTIFICATION"
    const val CONFIG = "configFile"
    const val PROXY_ONLY = "proxyOnly"
    const val EXCLUDED_ROUTES = "excludedRoutes"
    const val NOTIFICATION_TITLE = "notificationTitle"
    const val FALLBACK_TITLES = "fallbackTitles"
    const val TRACK_SELECTION = "trackSelection"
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
    const val PROFILE_SELECTED = 7
    const val PROFILE_INDEX = "profileIndex"
    const val DOWNLOAD_RATE = "downloadRate"
    const val UPLOAD_RATE = "uploadRate"
    const val DOWNLOADED = "downloaded"
    const val UPLOADED = "uploaded"
    const val LOG_LEVELS = "logLevels"
    const val LOG_MESSAGES = "logMessages"
}
