package com.yasliks.singbox.internal.latency

import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import com.yasliks.singbox.gobridge.Seq
import com.yasliks.singbox.internal.platform.AndroidLocalDns
import com.yasliks.singbox.internal.platform.AndroidNetworkMonitor
import com.yasliks.singbox.model.SingBoxDnsOptions
import io.nekohasekai.libbox.CommandClientOptions
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.SetupOptions
import java.lang.reflect.Proxy
import kotlin.io.path.createTempDirectory
import org.json.JSONObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal class LatencyCore(private val context: Context) {
    private data class Target(
        val index: Int,
        val tag: String,
        val outbound: JSONObject,
    )

    suspend fun measure(
        configs: List<String>,
        dns: SingBoxDnsOptions,
        url: String,
        timeoutMillis: Long,
        onResult: (Int, Int) -> Unit,
    ) = nativeLock.withLock {
        val directory = createTempDirectory(
            directory = context.cacheDir.toPath(),
            prefix = "sblt",
        ).toFile()
        try {
            Seq.setContext(context)
            Libbox.setup(SetupOptions().apply {
                basePath = directory.absolutePath
                workingPath = directory.absolutePath
                tempPath = directory.absolutePath
                fixAndroidStack = true
            })
            val targets = configs.mapIndexedNotNull { index, config ->
                val tag = "probe-$index"
                val outbound = runCatching {
                    JSONObject(config).put("tag", tag).also {
                        Libbox.checkConfig(LatencyConfiguration.create(outbounds = listOf(it), dns = dns, url = url))
                    }
                }.getOrNull()
                if (outbound == null) {
                    onResult(index, LatencyContract.FAILED)
                    null
                } else {
                    Target(
                        index = index,
                        tag = tag,
                        outbound = outbound,
                    )
                }
            }
            if (targets.isEmpty()) return@withLock

            val monitor = AndroidNetworkMonitor(
                context.getSystemService(ConnectivityManager::class.java),
                Handler(Looper.getMainLooper()),
            )
            val server = Libbox.newCommandServer(commandHandler(), platform(monitor = monitor))
            try {
                server.start()
                server.startOrReloadService(
                    LatencyConfiguration.create(outbounds = targets.map { it.outbound }, dns = dns, url = url),
                    OverrideOptions(),
                )
                val pending = targets.associate { it.tag to CompletableDeferred<Int>() }
                val client = Libbox.newCommandClient(
                    LatencyGroupHandler(pending = pending),
                    CommandClientOptions().apply { addCommand(Libbox.CommandGroup) },
                )
                try {
                    coroutineScope {
                        ensureActive()
                        client.connect()
                        targets.forEach { (index, tag, _) ->
                            if (runCatching { client.urlTest("${LatencyConfiguration.GROUP_PREFIX}$tag") }.isFailure) {
                                pending.getValue(tag).complete(LatencyContract.FAILED)
                            }
                            launch {
                                 val result = withTimeoutOrNull(timeMillis = timeoutMillis) { pending.getValue(tag).await() }
                                    ?: LatencyContract.NO_RESPONSE
                                onResult(index, result)
                            }
                        }
                    }
                } finally {
                    runCatching { client.disconnect() }
                }
            } finally {
                runCatching { server.closeService() }
                try {
                    server.close()
                } finally {
                    monitor.stop()
                }
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun platform(monitor: AndroidNetworkMonitor): PlatformInterface {
        val network = checkNotNull(monitor.currentPhysicalNetwork())
        val localDns = AndroidLocalDns { network }
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(PlatformInterface::class.java)) { _, method, args ->
            when (method.name) {
                "getInterfaces" -> monitor.interfaces()
                "localDNSTransport" -> localDns
                "startDefaultInterfaceMonitor" -> monitor.start(args[0] as InterfaceUpdateListener)
                "closeDefaultInterfaceMonitor" -> monitor.stop()
                "usePlatformAutoDetectInterfaceControl" -> true
                "autoDetectInterfaceControl" -> ParcelFileDescriptor.fromFd(args[0] as Int).use {
                    network.bindSocket(it.fileDescriptor)
                }
                else -> if (method.returnType == Boolean::class.javaPrimitiveType) false else null
            }
        } as PlatformInterface
    }

    private fun commandHandler(): CommandServerHandler =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(CommandServerHandler::class.java)) { _, _, _ -> null }
            as CommandServerHandler

    private companion object {
        val nativeLock = Mutex()
    }
}
