package com.yasliks.singbox.internal.latency

import io.nekohasekai.libbox.CommandClientHandler
import io.nekohasekai.libbox.ConnectionEvents
import io.nekohasekai.libbox.LogIterator
import io.nekohasekai.libbox.OutboundGroupItemIterator
import io.nekohasekai.libbox.OutboundGroupIterator
import io.nekohasekai.libbox.StatusMessage
import io.nekohasekai.libbox.StringIterator
import kotlinx.coroutines.CompletableDeferred

internal class LatencyGroupHandler(
    private val pending: Map<String, CompletableDeferred<Int>>,
) : CommandClientHandler {
    override fun writeGroups(groups: OutboundGroupIterator) {
        while (groups.hasNext()) {
            val group = groups.next()
            if (!group.tag.startsWith(LatencyConfiguration.GROUP_PREFIX)) continue
            val items = group.items ?: continue
            while (items.hasNext()) {
                val item = items.next()
                if (item.getURLTestTime() > 0) {
                    pending[item.tag]?.complete(item.getURLTestDelay().coerceAtLeast(minimumValue = 1))
                }
            }
        }
    }

    override fun disconnected(message: String?) {
        pending.values.forEach { it.complete(LatencyContract.FAILED) }
    }

    override fun connected() = Unit
    override fun clearLogs() = Unit
    override fun initializeClashMode(modes: StringIterator?, currentMode: String?) = Unit
    override fun setDefaultLogLevel(level: Int) = Unit
    override fun updateClashMode(mode: String?) = Unit
    override fun writeConnectionEvents(events: ConnectionEvents?) = Unit
    override fun writeLogs(logs: LogIterator?) = Unit
    override fun writeOutbounds(outbounds: OutboundGroupItemIterator?) = Unit
    override fun writeStatus(status: StatusMessage?) = Unit
}
