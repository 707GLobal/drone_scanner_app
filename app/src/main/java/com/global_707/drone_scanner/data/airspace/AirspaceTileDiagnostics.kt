package com.global_707.drone_scanner.data.airspace

import com.global_707.drone_scanner.data.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 逐瓦片读取失败只计数，约每 5 秒汇总写一条；大量损坏/缺失瓦片不会刷满日志。
 * 只有第一次遇到异常时才启动一次短延迟任务，定时器不常驻。
 */
object AirspaceTileDiagnostics {
    private data class Stats(
        var tooLarge: Int = 0,
        var readFailed: Int = 0,
        var firstZ: Int? = null,
        var firstDetail: String? = null,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()
    private val pending = LinkedHashMap<String, Stats>()
    private var flushJob: Job? = null

    fun tooLarge(layer: String, z: Int, @Suppress("UNUSED_PARAMETER") size: Long) {
        add(layer, z) { it.tooLarge++ }
    }

    fun readFailed(layer: String, z: Int, detail: String?) {
        add(layer, z) {
            it.readFailed++
            if (it.firstDetail == null) it.firstDetail = detail
        }
    }

    private fun add(layer: String, z: Int, mutate: (Stats) -> Unit) {
        synchronized(lock) {
            val item = pending.getOrPut(layer) { Stats() }
            if (item.firstZ == null) item.firstZ = z
            mutate(item)
            if (flushJob?.isActive != true) {
                flushJob = scope.launch {
                    delay(5_000L)
                    flush()
                }
            }
        }
    }

    private fun flush() {
        val snapshot = synchronized(lock) {
            if (pending.isEmpty()) {
                flushJob = null
                return
            }
            val copy = pending.mapValues { it.value.copy() }
            pending.clear()
            flushJob = null
            copy
        }
        for ((layer, stats) in snapshot) {
            val errorCode = when {
                stats.readFailed > 0 -> "AIRSPACE_TILE_READ_FAILED"
                stats.tooLarge > 0 -> "AIRSPACE_TILE_TOO_LARGE"
                else -> "AIRSPACE_TILE_DEGRADED"
            }
            AppLogger.warn(
                "airspace", "airspace.tiles.summarized", result = "degraded", errorCode = errorCode,
                data = mapOf(
                    "layer" to layer,
                    "tooLarge" to stats.tooLarge,
                    "readFailed" to stats.readFailed,
                    "firstZ" to stats.firstZ,
                    "firstDetail" to stats.firstDetail,
                ),
            )
        }
    }
}
