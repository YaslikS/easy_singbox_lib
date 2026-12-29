package com.yasliks.singbox.internal.latency

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import com.yasliks.singbox.model.SingBoxDnsOptions
import com.yasliks.singbox.model.SingBoxOutboundOptions
import com.yasliks.singbox.model.SingBoxProbeOptions
import com.yasliks.singbox.internal.config.SingBoxProfileParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.yasliks.singbox.model.SingBoxLatencyResult
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal class LatencyClient(private val context: Context) {
    private val lock = Mutex()

    suspend fun measure(
        profiles: List<String>,
        dns: SingBoxDnsOptions,
        probe: SingBoxProbeOptions,
        outboundOptions: SingBoxOutboundOptions,
        timeoutMillis: Long,
        onResult: suspend (Int, SingBoxLatencyResult) -> Unit,
    ) = lock.withLock {
        val remaining = profiles.indices.toMutableSet()
        val configs = withContext(context = Dispatchers.Default) {
            profiles.map { profile ->
                runCatching {
                    require(profile.length <= 8192)
                    SingBoxProfileParser.outbound(profile = profile, dns = dns, options = outboundOptions).toString()
                }.getOrNull()?.takeIf { it.length <= 16384 }.orEmpty()
            }
        }
        channelFlow {
            withTimeoutOrNull(timeMillis = timeoutMillis + 10_500L) {
                results(
                    configs = configs,
                    dns = dns,
                    probeUrl = probe.url,
                    timeoutMillis = timeoutMillis,
                ).collect { send(element = it) }
            }
        }.collect { (index, result) ->
            if (remaining.remove(index)) onResult(index, result)
        }
        remaining.forEach { index -> onResult(index, SingBoxLatencyResult.Failed) }
    }

    private fun results(
        configs: List<String>,
        dns: SingBoxDnsOptions,
        probeUrl: String,
        timeoutMillis: Long,
    ) = callbackFlow {
        val receiver = Messenger(Handler(Looper.getMainLooper()) { message ->
            when (message.what) {
                LatencyContract.DONE -> {
                    close()
                    true
                }
                LatencyContract.RESULT -> {
                    val delay = message.data.getInt(LatencyContract.DELAY)
                    trySend(message.data.getInt(LatencyContract.INDEX) to when (delay) {
                        LatencyContract.NO_RESPONSE -> SingBoxLatencyResult.NoResponse
                        LatencyContract.FAILED -> SingBoxLatencyResult.Failed
                        else -> SingBoxLatencyResult.Reachable(milliseconds = delay)
                    })
                    true
                }
                else -> false
            }
        })
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                try {
                    Messenger(binder).send(Message.obtain().apply {
                        what = LatencyContract.MEASURE
                        replyTo = receiver
                        data = Bundle().apply {
                            putStringArrayList(LatencyContract.CONFIGS, ArrayList(configs))
                            putString(LatencyContract.DIRECT_DNS, dns.direct)
                            putString(LatencyContract.DIRECT_STRATEGY, dns.directStrategy.name)
                            putString(LatencyContract.PROBE_URL, probeUrl)
                            putLong(LatencyContract.TIMEOUT_MS, timeoutMillis)
                        }
                    })
                } catch (_: RemoteException) {
                    close()
                }
            }

            override fun onServiceDisconnected(name: ComponentName) { close() }
            override fun onNullBinding(name: ComponentName) { close() }
            override fun onBindingDied(name: ComponentName) { close() }
        }
        val bound = try {
            context.bindService(Intent(context, SingBoxLatencyService::class.java), connection, Context.BIND_AUTO_CREATE)
        } catch (_: RuntimeException) {
            false
        }
        if (!bound) close()
        awaitClose { if (bound) context.unbindService(connection) }
    }
}
