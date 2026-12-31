package com.yasliks.singbox.internal.latency

import android.util.Log
import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import com.yasliks.singbox.model.SingBoxDnsOptions
import com.yasliks.singbox.model.SingBoxDnsStrategy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class SingBoxLatencyService : Service() {
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var measurement: Job? = null
    private val commands = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.what != LatencyContract.MEASURE) {
            false
        } else {
            message.replyTo?.let { measure(data = message.data, receiver = it) }
            true
        }
    })

    override fun onBind(intent: Intent?): IBinder = commands.binder

    private fun measure(
        data: Bundle,
        receiver: Messenger,
    ) {
        val profiles = data.getStringArrayList(LatencyContract.CONFIGS).orEmpty()
        if (measurement?.isActive == true || profiles.size !in 1..LatencyContract.MAX_BATCH_SIZE) {
            receiver.post(code = LatencyContract.DONE)
            return
        }
        measurement = worker.launch {
            try {
                val dns = SingBoxDnsOptions(
                    direct = data.getString(LatencyContract.DIRECT_DNS).orEmpty(),
                    directStrategy = SingBoxDnsStrategy.valueOf(
                        value = data.getString(LatencyContract.DIRECT_STRATEGY).orEmpty(),
                    ),
                )
                LatencyCore(context = applicationContext).measure(
                    configs = profiles,
                    dns = dns,
                    url = requireNotNull(data.getString(LatencyContract.PROBE_URL)),
                    timeoutMillis = data.getLong(LatencyContract.TIMEOUT_MS, 4_500L).coerceIn(1_000L, 15_000L),
                ) { index, delay ->
                    receiver.post(code = LatencyContract.RESULT, payload = Bundle().apply {
                        putInt(LatencyContract.INDEX, index)
                        putInt(LatencyContract.DELAY, delay)
                    })
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w("SingBoxLatency", "Could not complete the latency batch (${failure.javaClass.simpleName})")
                // The client reports any unfinished profiles as failed.
            } finally {
                receiver.post(code = LatencyContract.DONE)
            }
        }
    }

    private fun Messenger.post(
        code: Int,
        payload: Bundle? = null,
    ) {
        try {
            send(Message.obtain().apply {
                what = code
                if (payload != null) data = payload
            })
        } catch (_: RemoteException) {
            // The bound client has already disconnected.
        }
    }

    override fun onDestroy() {
        worker.cancel()
        super.onDestroy()
    }
}
