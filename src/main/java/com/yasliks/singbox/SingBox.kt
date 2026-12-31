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
import com.yasliks.singbox.internal.config.SingBoxConfig
import com.yasliks.singbox.internal.config.SingBoxOutboundGroup
import com.yasliks.singbox.internal.config.SingBoxProfileParser
import com.yasliks.singbox.internal.config.SingBoxProxyInbounds
import com.yasliks.singbox.internal.config.SingBoxRawConfig
import com.yasliks.singbox.internal.config.SingBoxRouteConfig
import com.yasliks.singbox.internal.latency.LatencyClient
import com.yasliks.singbox.internal.latency.LatencyContract
import com.yasliks.singbox.internal.service.SingBoxVpnService
import com.yasliks.singbox.internal.service.VpnServiceContract
import com.yasliks.singbox.model.SingBoxDnsOptions
import com.yasliks.singbox.model.SingBoxBalancerStrategy
import com.yasliks.singbox.model.SingBoxOutboundOptions
import com.yasliks.singbox.model.SingBoxProxyOptions
import com.yasliks.singbox.model.SingBoxProbeOptions
import com.yasliks.singbox.model.SingBoxLogEntry
import com.yasliks.singbox.model.SingBoxLatencyResult
import com.yasliks.singbox.model.SingBoxRoutingOptions
import com.yasliks.singbox.model.SingBoxTraffic
import com.yasliks.singbox.model.SingBoxTunOptions
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Controls one sing-box VPN session from the application's main process. */
class SingBox private constructor(private val context: Context) {
    private val latency = LatencyClient(context = context)
    private val mutableState = MutableStateFlow(SingBoxState.DISCONNECTED)
    val state: StateFlow<SingBoxState> = mutableState.asStateFlow()
    private val mutableTraffic = MutableStateFlow<SingBoxTraffic?>(null)

    /** Null until the connected core reports statistics, or when they are unavailable. */
    val traffic: StateFlow<SingBoxTraffic?> = mutableTraffic.asStateFlow()
    private val mutableActiveProfileIndex = MutableStateFlow<Int?>(null)

    /** Selected URL-test member: zero is the primary profile; alternatives start at one. */
    val activeProfileIndex: StateFlow<Int?> = mutableActiveProfileIndex.asStateFlow()
    private val mutableLogs = MutableStateFlow<List<SingBoxLogEntry>>(emptyList())

    /** Recent diagnostics from the last connection attempt, retained until the next start. */
    val logs: StateFlow<List<SingBoxLogEntry>> = mutableLogs.asStateFlow()
    private var nextLogId = 0L
    private val handler = Handler(Looper.getMainLooper())
    private var session: Session? = null

    /** Returns the intent the host must launch for consent, or null if already granted. */
    fun prepareVpnPermission(): Intent? = VpnService.prepare(context)

    /** Measures HTTPS through a profile without starting or changing the VPN. */
    suspend fun measureLatency(
        profile: String,
        dnsOptions: SingBoxDnsOptions = SingBoxDnsOptions(),
    ): SingBoxLatencyResult {
        var result: SingBoxLatencyResult = SingBoxLatencyResult.Failed
        measureLatencyBatch(profiles = listOf(profile), dnsOptions = dnsOptions) { _, measured ->
            result = measured
        }
        return result
    }

    /** Reports one result per input profile. The callback index is zero-based. */
    suspend fun measureLatencyBatch(
        profiles: List<String>,
        dnsOptions: SingBoxDnsOptions = SingBoxDnsOptions(),
        onResult: suspend (Int, SingBoxLatencyResult) -> Unit,
    ) = measureLatencyBatch(
        profiles = profiles,
        dnsOptions = dnsOptions,
        probeOptions = SingBoxProbeOptions(),
        outboundOptions = SingBoxOutboundOptions(),
        onResult = onResult,
    )

    suspend fun measureLatencyBatch(
        profiles: List<String>,
        dnsOptions: SingBoxDnsOptions,
        probeOptions: SingBoxProbeOptions,
        outboundOptions: SingBoxOutboundOptions,
        onResult: suspend (Int, SingBoxLatencyResult) -> Unit,
    ) = measureLatencyBatch(
        profiles = profiles,
        dnsOptions = dnsOptions,
        probeOptions = probeOptions,
        outboundOptions = outboundOptions,
        timeoutMillis = 4_500L,
        onResult = onResult,
    )

    suspend fun measureLatencyBatch(
        profiles: List<String>,
        dnsOptions: SingBoxDnsOptions,
        probeOptions: SingBoxProbeOptions,
        outboundOptions: SingBoxOutboundOptions,
        timeoutMillis: Long,
        onResult: suspend (Int, SingBoxLatencyResult) -> Unit,
    ) {
        require(timeoutMillis in 1_000L..15_000L)
        require(profiles.size <= MAX_LATENCY_BATCH_SIZE)
        if (profiles.isEmpty()) return
        if (isSupported) {
            latency.measure(
                profiles = profiles,
                dns = dnsOptions,
                probe = probeOptions,
                outboundOptions = outboundOptions,
                timeoutMillis = timeoutMillis,
                onResult = onResult,
            )
        } else {
            profiles.indices.forEach { index -> onResult(index, SingBoxLatencyResult.Failed) }
        }
    }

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
    fun startVpn(
        profile: String,
        allowedPackages: Collection<String>,
        disallowedPackages: Collection<String>,
        notificationTitle: String?,
        tunOptions: SingBoxTunOptions,
        dnsOptions: SingBoxDnsOptions,
        routingOptions: SingBoxRoutingOptions,
    ): SingBoxStartResult = startVpn(
        profile = profile,
        fallbackProfiles = emptyList(),
        allowedPackages = allowedPackages,
        disallowedPackages = disallowedPackages,
        notificationTitle = notificationTitle,
        tunOptions = tunOptions,
        dnsOptions = dnsOptions,
        routingOptions = routingOptions,
    )

    /** Keeps alternative profiles available for native URL testing during the session. */
    @Synchronized
    fun startVpn(
        profile: String,
        fallbackProfiles: List<String>,
        allowedPackages: Collection<String>,
        disallowedPackages: Collection<String>,
        notificationTitle: String?,
        tunOptions: SingBoxTunOptions,
        dnsOptions: SingBoxDnsOptions,
        routingOptions: SingBoxRoutingOptions,
        proxyOptions: SingBoxProxyOptions = SingBoxProxyOptions(),
        outboundOptions: SingBoxOutboundOptions = SingBoxOutboundOptions(),
        balancerStrategy: SingBoxBalancerStrategy? = null,
        probeOptions: SingBoxProbeOptions = SingBoxProbeOptions(),
        logLevel: String = "warn",
        fallbackNotificationTitles: List<String> = emptyList(),
    ): SingBoxStartResult {
        if (session != null) return SingBoxStartResult.BUSY
        if (!isSupported) return SingBoxStartResult.UNSUPPORTED_DEVICE
        if (allowedPackages.isNotEmpty() && disallowedPackages.isNotEmpty()) {
            appendLog(
                severity = SingBoxLogEntry.Severity.WARNING,
                message = "App routing rejected: allow and bypass lists were both supplied",
            )
            return SingBoxStartResult.INVALID_APP_ROUTING
        }
        var trackSelection = false
        val config = runCatching {
            if (profile.trimStart().startsWith(char = '{')) {
                return@runCatching SingBoxRawConfig.validate(
                    profile = profile,
                    proxyOnly = proxyOptions.proxyOnly,
                )
            }
            val primary = SingBoxProfileParser.outbound(
                profile = profile,
                dns = dnsOptions,
                options = outboundOptions,
            )
            val seen = mutableSetOf(profile)
            val alternatives = fallbackProfiles.mapIndexedNotNull { index, alternative ->
                if (!seen.add(alternative)) return@mapIndexedNotNull null
                runCatching {
                    SingBoxProfileParser.outbound(
                        profile = alternative,
                        dns = dnsOptions,
                        options = outboundOptions,
                    ).put("tag", "${SingBoxOutboundGroup.PROFILE_TAG_PREFIX}${index + 1}")
                }.getOrNull()
            }
            trackSelection = alternatives.isNotEmpty() && balancerStrategy == null
            SingBoxConfig.forVpn(
                SingBoxOutboundGroup.create(
                    primary = primary,
                    alternatives = alternatives,
                    balancerStrategy = balancerStrategy,
                    probe = probeOptions,
                ),
                tunOptions,
                dnsOptions,
                SingBoxRouteConfig.create(
                    options = routingOptions,
                    dns = dnsOptions,
                ),
                SingBoxProxyInbounds.create(options = proxyOptions),
                proxyOptions.proxyOnly,
                logLevel.lowercase(Locale.ROOT)
                    .takeIf { it in setOf("trace", "debug", "info", "warn", "error", "fatal", "panic") }
                    ?: "warn",
            )
        }.getOrElse { failure ->
            appendLog(
                severity = SingBoxLogEntry.Severity.ERROR,
                message = "Could not prepare the core configuration (${failure.javaClass.simpleName})",
            )
            return SingBoxStartResult.INVALID_PROFILE
        }
        if (!proxyOptions.proxyOnly && prepareVpnPermission() != null) return SingBoxStartResult.PERMISSION_REQUIRED

        val configFile = try {
            File.createTempFile("singbox-session-", ".json", context.cacheDir)
        } catch (failure: IOException) {
            appendLog(
                severity = SingBoxLogEntry.Severity.ERROR,
                message = "Could not create a temporary core configuration (${failure.javaClass.simpleName})",
            )
            return SingBoxStartResult.FAILED
        }
        val current = Session(configFile = configFile)
        session = current
        mutableLogs.value = emptyList()
        mutableState.value = SingBoxState.CONNECTING
        return try {
            configFile.writeText(text = config)
            context.startForegroundService(serviceIntent().apply {
                putExtra(VpnServiceContract.CONFIG, configFile.name)
                putExtra(VpnServiceContract.PROXY_ONLY, proxyOptions.proxyOnly)
                putStringArrayListExtra(VpnServiceContract.EXCLUDED_ROUTES, ArrayList(tunOptions.excludedRoutes))
                putExtra(VpnServiceContract.NOTIFICATION_TITLE, notificationTitle)
                putExtra(VpnServiceContract.TRACK_SELECTION, trackSelection)
                if (trackSelection && fallbackNotificationTitles.isNotEmpty()) {
                    putStringArrayListExtra(VpnServiceContract.FALLBACK_TITLES, ArrayList(fallbackNotificationTitles))
                }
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
        } catch (_: IOException) {
            appendLog(severity = SingBoxLogEntry.Severity.ERROR, message = "Could not write the core configuration")
            complete(current = current, phase = SingBoxState.FAILED)
            SingBoxStartResult.FAILED
        } catch (failure: RuntimeException) {
            appendLog(
                severity = SingBoxLogEntry.Severity.ERROR,
                message = "Android rejected the VPN service start (${failure.javaClass.simpleName})",
            )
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
            VpnServiceContract.PROFILE_SELECTED -> {
                if (state.value == SingBoxState.CONNECTED) {
                    mutableActiveProfileIndex.value = data?.getInt(VpnServiceContract.PROFILE_INDEX, -1)?.takeIf { it >= 0 }
                }
            }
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
        current.configFile.delete()
        mutableTraffic.value = null
        mutableActiveProfileIndex.value = null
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

    private inner class Session(val configFile: File) : ServiceConnection {
        val token = Binder()
        var bound = false
        var commands: Messenger? = null
        val deadline = Runnable {
            synchronized(this@SingBox) {
                if (session === this) {
                    appendLog(
                        severity = SingBoxLogEntry.Severity.ERROR,
                        message = "VPN service did not respond in time (state: ${state.value})",
                    )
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
        /** Version of the bundled native core, available without loading JNI. */
        const val CORE_VERSION = "1.15.0-beta.1"
        const val MAX_LATENCY_BATCH_SIZE = LatencyContract.MAX_BATCH_SIZE
        private const val START_TIMEOUT_MS = 15_000L
        private const val MAX_LOGS = 200

        @Volatile
        private var instance: SingBox? = null

        @JvmStatic
        val isSupported: Boolean
            get() = if (Process.is64Bit()) {
                "arm64-v8a" in Build.SUPPORTED_64_BIT_ABIS
            } else {
                "armeabi-v7a" in Build.SUPPORTED_32_BIT_ABIS
            }

        @JvmStatic
        fun isOpenedFromVpnNotification(intent: Intent): Boolean =
            intent.getBooleanExtra(VpnServiceContract.OPENED_FROM_NOTIFICATION, false)

        @JvmStatic
        fun getInstance(context: Context): SingBox = instance ?: synchronized(this) {
            instance ?: SingBox(context = context.applicationContext).also { instance = it }
        }
    }
}
