package com.yasliks.singbox

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Controls one sing-box VPN session from the application's main process. */
class SingBox private constructor(private val context: Context) {
    private val mutableState = MutableStateFlow(SingBoxState.DISCONNECTED)
    val state: StateFlow<SingBoxState> = mutableState.asStateFlow()
    private val handler = Handler(Looper.getMainLooper())
    private var session: Session? = null

    /** Returns the intent the host must launch for consent, or null if already granted. */
    fun prepareVpnPermission(): Intent? = VpnService.prepare(context)

    /**
     * Requests a VPN connection for a VLESS + REALITY TCP URI.
     * An empty allowlist and denylist route all apps. Only one list may be nonempty.
     * Observe [state] for the outcome of an accepted request.
     */
    @JvmOverloads
    @Synchronized
    fun startVpn(
        profile: String,
        allowedPackages: Collection<String> = emptyList(),
        disallowedPackages: Collection<String> = emptyList(),
    ): SingBoxStartResult {
        if (session != null) return SingBoxStartResult.BUSY
        if (!isSupported) return SingBoxStartResult.UNSUPPORTED_DEVICE
        if (allowedPackages.isNotEmpty() && disallowedPackages.isNotEmpty()) {
            return SingBoxStartResult.INVALID_APP_ROUTING
        }
        val uri = Uri.parse(profile.trim())
        if (uri.scheme != "vless" || !uri.isHierarchical || uri.host.isNullOrBlank() ||
            uri.port !in 1..65535 || uri.userInfo.isNullOrBlank() ||
            uri.getQueryParameter("security") != "reality" ||
            uri.getQueryParameter("pbk").isNullOrBlank() ||
            uri.getQueryParameter("type") !in setOf(null, "tcp")
        ) return SingBoxStartResult.INVALID_PROFILE
        if (prepareVpnPermission() != null) return SingBoxStartResult.PERMISSION_REQUIRED

        val current = Session()
        session = current
        mutableState.value = SingBoxState.CONNECTING
        return try {
            context.startForegroundService(serviceIntent().apply {
                putExtra(SingBoxVpnService.PROFILE, profile)
                putExtra(SingBoxVpnService.RECEIVER, current.receiver)
                putExtras(Bundle().apply { putBinder(SingBoxVpnService.CLIENT, current.token) })
                putStringArrayListExtra(
                    SingBoxVpnService.PACKAGES,
                    ArrayList(allowedPackages.ifEmpty { disallowedPackages }),
                )
                putExtra(SingBoxVpnService.BYPASS, disallowedPackages.isNotEmpty())
            })
            monitor(current = current)
            handler.postDelayed(current.deadline, START_TIMEOUT_MS)
            SingBoxStartResult.REQUESTED
        } catch (_: RuntimeException) {
            complete(current = current, phase = SingBoxState.FAILED)
            SingBoxStartResult.FAILED
        }
    }

    @Synchronized
    fun stopVpn() {
        val current = session ?: return
        if (state.value == SingBoxState.DISCONNECTING) return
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
            commands.send(Message.obtain().apply { what = SingBoxVpnService.REQUEST_STOP })
        } catch (_: android.os.RemoteException) {
            complete(current = current, phase = SingBoxState.FAILED)
        }
    }

    private fun monitor(current: Session) {
        if (current.bound) return
        current.bound = runCatching {
            context.bindService(
                serviceIntent().setAction(SingBoxVpnService.MONITOR),
                current,
                0,
            )
        }.getOrDefault(false)
    }

    @Synchronized
    private fun handleResult(
        current: Session,
        result: Int,
    ) {
        if (session !== current) return
        when (result) {
            SingBoxVpnService.CONNECTED -> {
                monitor(current = current)
                if (state.value != SingBoxState.CONNECTING) return
                handler.removeCallbacks(current.deadline)
                mutableState.value = SingBoxState.CONNECTED
            }
            SingBoxVpnService.STOPPED -> complete(current = current, phase = SingBoxState.DISCONNECTED)
            SingBoxVpnService.FAILED -> complete(current = current, phase = SingBoxState.FAILED)
        }
    }

    @Synchronized
    private fun complete(
        current: Session,
        phase: SingBoxState,
    ) {
        if (session !== current) return
        session = null
        handler.removeCallbacks(current.deadline)
        if (current.bound) context.unbindService(current)
        mutableState.value = phase
    }

    private inner class Session : ServiceConnection {
        val token = Binder()
        var bound = false
        var commands: Messenger? = null
        val deadline = Runnable {
            synchronized(this@SingBox) {
                if (session === this) {
                    commands?.let { sendStop(current = this, commands = it) }
                    context.stopService(serviceIntent())
                    complete(current = this, phase = SingBoxState.FAILED)
                }
            }
        }
        val receiver = object : ResultReceiver(handler) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                handleResult(current = this@Session, result = resultCode)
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
            complete(current = this, phase = SingBoxState.FAILED)

        override fun onBindingDied(name: ComponentName) =
            complete(current = this, phase = SingBoxState.FAILED)
    }

    companion object {
        private const val START_TIMEOUT_MS = 15_000L

        @Volatile
        private var instance: SingBox? = null

        @JvmStatic
        val isSupported: Boolean
            get() = Process.is64Bit() && "arm64-v8a" in Build.SUPPORTED_64_BIT_ABIS

        @JvmStatic
        fun getInstance(context: Context): SingBox = instance ?: synchronized(this) {
            instance ?: SingBox(context = context.applicationContext).also { instance = it }
        }
    }
}
