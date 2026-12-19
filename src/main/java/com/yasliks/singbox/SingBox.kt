package com.yasliks.singbox

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.VpnService
import android.os.Bundle
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ResultReceiver
import android.os.Process
import com.yasliks.singbox.internal.config.SingBoxProfileParser
import com.yasliks.singbox.internal.config.SingBoxRouteConfig
import com.yasliks.singbox.internal.service.SingBoxVpnService
import com.yasliks.singbox.internal.service.VpnServiceContract
import com.yasliks.singbox.model.SingBoxDnsOptions
import com.yasliks.singbox.model.SingBoxLogEntry
import com.yasliks.singbox.model.SingBoxRoutingOptions
import com.yasliks.singbox.model.SingBoxTraffic
import com.yasliks.singbox.model.SingBoxTunOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Controls one sing-box VPN session from the application's main process. */
class SingBox private constructor(private val context: Context) {
    private val mutableState = MutableStateFlow(SingBoxState.DISCONNECTED)
    val state: StateFlow<SingBoxState> = mutableState.asStateFlow()
    private val mutableTraffic = MutableStateFlow<SingBoxTraffic?>(null)

    /** Null until the connected core reports statistics, or when they are unavailable. */
    val traffic: StateFlow<SingBoxTraffic?> = mutableTraffic.asStateFlow()
    private val mutableLogs = MutableStateFlow<List<SingBoxLogEntry>>(emptyList())

    /** Recent diagnostics from the last connection attempt, retained until the next start. */
    val logs: StateFlow<List<SingBoxLogEntry>> = mutableLogs.asStateFlow()
    private var nextLogId = 0L
    private val handler = Handler(Looper.getMainLooper())
    private var session: Session? = null

    /** Returns the intent the host must launch for consent, or null if already granted. */
    fun prepareVpnPermission(): Intent? = VpnService.prepare(context)

    /**
     * Requests a VPN connection for a supported share link.
     * An empty allowlist and denylist route all apps. Only one list may be nonempty.
     * Observe [state] for the outcome of an accepted request.
     */
    @JvmOverloads
    fun startVpn(
        profile: String,
        allowedPackages: Collection<String> = emptyList(),
        disallowedPackages: Collection<String> = emptyList(),
    ): SingBoxStartResult = startVpn(
        profile = profile,
        allowedPackages = allowedPackages,
        disallowedPackages = disallowedPackages,
        notificationTitle = null,
    )

    /** Starts a VPN session with a host-provided title for its ongoing notification. */
    fun startVpn(
        profile: String,
        allowedPackages: Collection<String>,
        disallowedPackages: Collection<String>,
        notificationTitle: String?,
    ): SingBoxStartResult = startVpn(
        profile = profile,
        allowedPackages = allowedPackages,
        disallowedPackages = disallowedPackages,
        notificationTitle = notificationTitle,
        tunOptions = SingBoxTunOptions(),
    )

    /** Starts a VPN session with host-defined TUN options. */
    fun startVpn(
        profile: String,
        allowedPackages: Collection<String>,
        disallowedPackages: Collection<String>,
        notificationTitle: String?,
        tunOptions: SingBoxTunOptions,
    ): SingBoxStartResult = startVpn(
        profile = profile,
        allowedPackages = allowedPackages,
        disallowedPackages = disallowedPackages,
        notificationTitle = notificationTitle,
        tunOptions = tunOptions,
        dnsOptions = SingBoxDnsOptions(),
    )

    /** Starts a VPN session with host-defined TUN and DNS options. */
    fun startVpn(
        profile: String,
        allowedPackages: Collection<String>,
        disallowedPackages: Collection<String>,
        notificationTitle: String?,
        tunOptions: SingBoxTunOptions,
        dnsOptions: SingBoxDnsOptions,
    ): SingBoxStartResult = startVpn(
        profile = profile,
        allowedPackages = allowedPackages,
        disallowedPackages = disallowedPackages,
        notificationTitle = notificationTitle,
        tunOptions = tunOptions,
        dnsOptions = dnsOptions,
        routingOptions = SingBoxRoutingOptions(),
    )

    /** Starts a VPN session with ordered traffic rules. */
    @Synchronized
    fun startVpn(
        profile: String,
        allowedPackages: Collection<String>,
        disallowedPackages: Collection<String>,
        notificationTitle: String?,
        tunOptions: SingBoxTunOptions,
        dnsOptions: SingBoxDnsOptions,
        routingOptions: SingBoxRoutingOptions,
    ): SingBoxStartResult {
        if (session != null) return SingBoxStartResult.BUSY
        if (!isSupported) return SingBoxStartResult.UNSUPPORTED_DEVICE
        if (allowedPackages.isNotEmpty() && disallowedPackages.isNotEmpty()) {
            return SingBoxStartResult.INVALID_APP_ROUTING
        }
        val outbound = runCatching {
            SingBoxProfileParser.outbound(
                profile = profile,
                dns = dnsOptions,
            ).toString()
        }.getOrElse { return SingBoxStartResult.INVALID_PROFILE }
        if (prepareVpnPermission() != null) return SingBoxStartResult.PERMISSION_REQUIRED

        val route = runCatching {
            SingBoxRouteConfig.create(
                options = routingOptions,
                dns = dnsOptions,
            ).toString()
        }.getOrElse {
            mutableLogs.value = emptyList()
            appendLog(severity = SingBoxLogEntry.Severity.ERROR, message = "Could not build the routing configuration")
            return SingBoxStartResult.FAILED
        }
        val current = Session()
        session = current
        mutableLogs.value = emptyList()
        mutableState.value = SingBoxState.CONNECTING
        return try {
            context.startForegroundService(serviceIntent().apply {
                putExtra(VpnServiceContract.OUTBOUND_CONFIG, outbound)
                putExtra(VpnServiceContract.NOTIFICATION_TITLE, notificationTitle)
                putExtra(VpnServiceContract.TUN_MTU, tunOptions.mtu)
                putExtra(VpnServiceContract.TUN_IP_MODE, tunOptions.ipMode.name)
                putExtra(VpnServiceContract.REMOTE_DNS, dnsOptions.remote)
                putExtra(VpnServiceContract.DIRECT_DNS, dnsOptions.direct)
                putExtra(VpnServiceContract.REMOTE_DNS_STRATEGY, dnsOptions.remoteStrategy.name)
                putExtra(VpnServiceContract.DIRECT_DNS_STRATEGY, dnsOptions.directStrategy.name)
                putExtra(VpnServiceContract.FAKE_IP, dnsOptions.fakeIp)
                putExtra(VpnServiceContract.ROUTE_CONFIG, route)
                putExtra(VpnServiceContract.RECEIVER, current.receiver)
                putExtras(Bundle().apply { putBinder(VpnServiceContract.CLIENT, current.token) })
                putStringArrayListExtra(
                    VpnServiceContract.PACKAGES,
                    ArrayList(allowedPackages.ifEmpty { disallowedPackages }),
                )
                putExtra(VpnServiceContract.BYPASS, disallowedPackages.isNotEmpty())
            })
            monitor(current = current)
            handler.postDelayed(current.deadline, START_TIMEOUT_MS)
            SingBoxStartResult.REQUESTED
        } catch (_: RuntimeException) {
            appendLog(severity = SingBoxLogEntry.Severity.ERROR, message = "Android rejected the VPN service start")
            complete(current = current, phase = SingBoxState.FAILED)
            SingBoxStartResult.FAILED
        }
    }

    @Synchronized
    fun stopVpn() {
        val current = session ?: return
        if (state.value == SingBoxState.DISCONNECTING) return
        mutableTraffic.value = null
        mutableState.value = SingBoxState.DISCONNECTING
        handler.removeCallbacks(current.deadline)
        handler.postDelayed(current.deadline, START_TIMEOUT_MS)
        current.commands?.let { sendStop(current = current, commands = it) }
    }

    private fun serviceIntent() = Intent(context, SingBoxVpnService::class.java)

    private fun sendStop(
        current: Session,
        commands: Messenger,
    ) {
        try {
            commands.send(Message.obtain().apply { what = VpnServiceContract.REQUEST_STOP })
        } catch (_: android.os.RemoteException) {
            complete(current = current, phase = SingBoxState.FAILED)
        }
    }

    private fun monitor(current: Session) {
        if (current.bound) return
        current.bound = runCatching {
            context.bindService(
                serviceIntent().setAction(VpnServiceContract.MONITOR),
                current,
                0,
            )
        }.getOrDefault(false)
    }

    @Synchronized
    private fun handleResult(
        current: Session,
        result: Int,
        data: Bundle?,
    ) {
        if (session !== current) return
        when (result) {
            VpnServiceContract.CONNECTED -> {
                monitor(current = current)
                if (state.value != SingBoxState.CONNECTING) return
                handler.removeCallbacks(current.deadline)
                mutableState.value = SingBoxState.CONNECTED
            }
            VpnServiceContract.STOPPED -> complete(current = current, phase = SingBoxState.DISCONNECTED)
            VpnServiceContract.FAILED -> complete(current = current, phase = SingBoxState.FAILED)
            VpnServiceContract.LOGS -> appendCoreLogs(data = data)
            VpnServiceContract.TRAFFIC -> {
                if (state.value != SingBoxState.CONNECTED) return
                mutableTraffic.value = data?.let {
                    SingBoxTraffic(
                        downloadBytesPerSecond = it.getLong(VpnServiceContract.DOWNLOAD_RATE),
                        uploadBytesPerSecond = it.getLong(VpnServiceContract.UPLOAD_RATE),
                        downloadedBytes = it.getLong(VpnServiceContract.DOWNLOADED),
                        uploadedBytes = it.getLong(VpnServiceContract.UPLOADED),
                    )
                }
            }
        }
    }

    private fun appendCoreLogs(data: Bundle?) {
        val levels = data?.getIntArray(VpnServiceContract.LOG_LEVELS) ?: return
        val messages = data.getStringArrayList(VpnServiceContract.LOG_MESSAGES) ?: return
        val entries = levels.zip(messages).map { (level, message) ->
            SingBoxLogEntry(
                id = ++nextLogId,
                severity = when (level) {
                    0, 1, 2 -> SingBoxLogEntry.Severity.ERROR
                    3 -> SingBoxLogEntry.Severity.WARNING
                    else -> SingBoxLogEntry.Severity.INFO
                },
                message = message,
            )
        }
        mutableLogs.value = (mutableLogs.value + entries).takeLast(MAX_LOGS)
    }

    private fun appendLog(
        severity: SingBoxLogEntry.Severity,
        message: String,
    ) {
        mutableLogs.value = (mutableLogs.value + SingBoxLogEntry(
            id = ++nextLogId,
            severity = severity,
            message = message,
        )).takeLast(MAX_LOGS)
    }

    @Synchronized
    private fun complete(
        current: Session,
        phase: SingBoxState,
    ) {
        if (session !== current) return
        session = null
        mutableTraffic.value = null
        handler.removeCallbacks(current.deadline)
        if (current.bound) context.unbindService(current)
        mutableState.value = phase
        if (phase == SingBoxState.DISCONNECTED) {
            appendLog(severity = SingBoxLogEntry.Severity.INFO, message = "sing-box VPN stopped")
        }
    }

    @Synchronized
    private fun serviceDisconnected(current: Session) {
        if (session !== current) return
        if (state.value == SingBoxState.DISCONNECTING) {
            complete(current = current, phase = SingBoxState.DISCONNECTED)
        } else {
            appendLog(severity = SingBoxLogEntry.Severity.ERROR, message = "VPN service disconnected unexpectedly")
            complete(current = current, phase = SingBoxState.FAILED)
        }
    }

    private inner class Session : ServiceConnection {
        val token = Binder()
        var bound = false
        var commands: Messenger? = null
        val deadline = Runnable {
            synchronized(this@SingBox) {
                if (session === this) {
                    appendLog(severity = SingBoxLogEntry.Severity.ERROR, message = "VPN service did not respond in time")
                    commands?.let { sendStop(current = this, commands = it) }
                    context.stopService(serviceIntent())
                    complete(current = this, phase = SingBoxState.FAILED)
                }
            }
        }
        val receiver = object : ResultReceiver(handler) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                handleResult(
                    current = this@Session,
                    result = resultCode,
                    data = resultData,
                )
            }
        }

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            synchronized(this@SingBox) {
                if (session !== this) return
                val messenger = Messenger(service)
                commands = messenger
                if (state.value == SingBoxState.DISCONNECTING) {
                    sendStop(current = this, commands = messenger)
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) =
            serviceDisconnected(current = this)

        override fun onBindingDied(name: ComponentName) =
            serviceDisconnected(current = this)
    }

    companion object {
        private const val START_TIMEOUT_MS = 15_000L
        private const val MAX_LOGS = 200

        @Volatile
        private var instance: SingBox? = null

        @JvmStatic
        val isSupported: Boolean
            get() = Process.is64Bit() && "arm64-v8a" in Build.SUPPORTED_64_BIT_ABIS

        @JvmStatic
        fun isOpenedFromVpnNotification(intent: Intent): Boolean =
            intent.getBooleanExtra(VpnServiceContract.OPENED_FROM_NOTIFICATION, false)

        @JvmStatic
        fun getInstance(context: Context): SingBox = instance ?: synchronized(this) {
            instance ?: SingBox(context = context.applicationContext).also { instance = it }
        }
    }
}
