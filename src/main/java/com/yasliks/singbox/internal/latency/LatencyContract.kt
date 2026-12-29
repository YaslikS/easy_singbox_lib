package com.yasliks.singbox.internal.latency

internal object LatencyContract {
    const val MEASURE = 1
    const val RESULT = 1
    const val DONE = 2
    const val CONFIGS = "profiles"
    const val DIRECT_DNS = "directDns"
    const val DIRECT_STRATEGY = "directStrategy"
    const val PROBE_URL = "probeUrl"
    const val TIMEOUT_MS = "timeoutMillis"
    const val INDEX = "index"
    const val DELAY = "delay"
    const val FAILED = -1
    const val NO_RESPONSE = -2
    const val MAX_BATCH_SIZE = 10
}
