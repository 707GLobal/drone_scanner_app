package com.global_707.drone_scanner.data

import android.content.Context
import android.util.Log
import com.global_707.drone_scanner.BuildConfig
import com.global_707.drone_scanner.data.logging.ClearResult
import com.global_707.drone_scanner.data.logging.LogFilter
import com.global_707.drone_scanner.data.logging.LogJson
import com.global_707.drone_scanner.data.logging.LogLevel
import com.global_707.drone_scanner.data.logging.LogPolicy
import com.global_707.drone_scanner.data.logging.LogPreferences
import com.global_707.drone_scanner.data.logging.LogQueryResult
import com.global_707.drone_scanner.data.logging.LogReader
import com.global_707.drone_scanner.data.logging.LogStatus
import com.global_707.drone_scanner.data.logging.PrivateLogStore
import com.global_707.drone_scanner.data.logging.StorageSummary
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.min

/**
 * 应用诊断日志的唯一门面。
 *
 * 普通事件经有界邮箱交给唯一 IO writer，写失败/队列满不影响业务；只有未捕获异常绕过队列，
 * 写独立崩溃文件。开关、事件规格、写入、读取、脱敏和诊断导出分层在 `data.logging`。
 */
object AppLogger {
    const val TAG = "RidScanner"

    private const val MAX_QUEUE_EVENTS = 512
    private const val MAX_QUEUE_BYTES = 256 * 1024L
    private const val BATCH_EVENTS = 128
    private const val BATCH_BYTES = 64 * 1024L
    private const val WRITE_INTERVAL_MS = 100L
    private const val MAX_HEX_BYTES = 256

    private val runId = "r-" + UUID.randomUUID().toString().replace("-", "").take(12)
    private val runToken = runId.removePrefix("r-").take(8)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val controlMutex = Mutex()
    private val storeMutex = Mutex()
    private val queueLock = Any()
    private val queue = ArrayDeque<QueuedLine>()

    private var appContext: Context? = null
    private var initialized = false
    private var crashHandlerInstalled = false
    private var store: PrivateLogStore? = null
    private var writerJob: Job? = null

    @Volatile
    private var enabledIntent = false

    @Volatile
    private var accepting = false

    @Volatile
    private var activeScanId: String? = null

    @Volatile
    private var stopping = false

    private var enabledAtMs: Long? = null
    private var needsEnabledBoundary = false
    private var enabledReason = "user"
    private var disabledReason = "user"
    private var runtimeContextWritten = false
    private var queuedBytes = 0L
    private var droppedEvents = 0L
    private var droppedBytes = 0L

    private val _state = MutableStateFlow(LogStatus())
    val state: StateFlow<LogStatus> = _state.asStateFlow()

    /** 给调用方做快速门控；真正的接收判定仍由 record 内部完成。 */
    val isRecording: Boolean get() = accepting && _state.value.healthy

    /** 由 Application 在 AppPrefs 初始化后调用一次；设置页不再负责生命周期。 */
    fun init(context: Context) {
        if (initialized) return
        val app = context.applicationContext
        appContext = app
        initialized = true
        val stored = LogPreferences.read(app)
        installCrashHandler()
        if (!stored.enabled) {
            _state.value = LogStatus(enabled = false, healthy = true)
            return
        }
        enabledIntent = true
        accepting = true
        enabledAtMs = stored.enabledAtMs
        needsEnabledBoundary = true
        enabledReason = "restore"
        _state.value = LogStatus(
            enabled = true,
            healthy = true,
            enabledAtMs = stored.enabledAtMs,
        )
        ioScope.launch {
            controlMutex.withLock {
                if (enabledIntent && writerJob?.isActive != true) startWriterLocked()
            }
        }
    }

    /**
     * 单一总开关。禁用时先持久化关闭意图，再原子拒绝新事件；writer 在后台收完已接受事件、
     * 写结束标记并关闭，调用线程从不等待磁盘。
     */
    fun setEnabled(context: Context, enabled: Boolean) {
        if (!initialized) init(context)
        if (_state.value.busy) return
        _state.update { it.copy(busy = true) }
        val app = context.applicationContext
        ioScope.launch {
            controlMutex.withLock {
                if (enabled) enableLocked(app) else disableLocked(app)
            }
        }
    }

    private fun enableLocked(context: Context) {
        if (enabledIntent) {
            _state.update { it.copy(busy = false) }
            return
        }
        val now = System.currentTimeMillis()
        if (!LogPreferences.setEnabled(context, true, now)) {
            _state.update { it.copy(busy = false, lastErrorCode = "LOG_PREF_FAILED") }
            return
        }
        enabledIntent = true
        enabledAtMs = now
        accepting = true
        stopping = false
        needsEnabledBoundary = true
        enabledReason = "user"
        if (store == null) {
            store = PrivateLogStore(logDir(context), runToken)
        }
        _state.update {
            it.copy(
                enabled = true,
                healthy = true,
                busy = false,
                flushing = false,
                enabledAtMs = now,
                lastErrorCode = null,
            )
        }
        startWriterLocked()
    }

    private suspend fun disableLocked(context: Context) {
        if (!enabledIntent && !accepting) {
            _state.update { it.copy(busy = false, enabled = false, flushing = false) }
            return
        }
        val now = System.currentTimeMillis()
        if (!LogPreferences.setEnabled(context, false, now)) {
            _state.update { it.copy(busy = false, lastErrorCode = "LOG_PREF_FAILED") }
            return
        }
        enabledIntent = false
        accepting = false
        disabledReason = "user"
        stopping = true
        _state.update {
            it.copy(
                enabled = false,
                flushing = true,
                enabledAtMs = null,
            )
        }
        writerJob?.join()
        writerJob = null
        stopping = false
        val summary = store?.summary() ?: StorageSummary()
        _state.update {
            it.copy(
                enabled = false,
                healthy = true,
                busy = false,
                flushing = false,
                enabledAtMs = null,
                currentFileName = summary.currentFile,
                totalBytes = summary.totalBytes,
                fileCount = summary.fileCount,
                droppedEvents = 0,
                droppedBytes = 0,
                lastErrorCode = null,
            )
        }
    }

    private fun startWriterLocked() {
        if (writerJob?.isActive == true) return
        writerJob = ioScope.launch { runWriter() }
    }

    private data class QueuedLine(val line: String, val bytes: Int)

    // ---------------- 结构化记录入口 ----------------

    fun debug(
        scope: String,
        event: String,
        result: String? = null,
        errorCode: String? = null,
        elapsedMs: Long? = null,
        data: Map<String, Any?> = emptyMap(),
    ) = record(LogLevel.DEBUG, scope, event, result, errorCode, elapsedMs, data)

    fun info(
        scope: String,
        event: String,
        result: String? = null,
        errorCode: String? = null,
        elapsedMs: Long? = null,
        data: Map<String, Any?> = emptyMap(),
    ) = record(LogLevel.INFO, scope, event, result, errorCode, elapsedMs, data)

    fun warn(
        scope: String,
        event: String,
        result: String? = null,
        errorCode: String? = null,
        elapsedMs: Long? = null,
        data: Map<String, Any?> = emptyMap(),
    ) = record(LogLevel.WARN, scope, event, result, errorCode, elapsedMs, data)

    fun error(
        scope: String,
        event: String,
        result: String? = null,
        errorCode: String? = null,
        elapsedMs: Long? = null,
        data: Map<String, Any?> = emptyMap(),
    ) = record(LogLevel.ERROR, scope, event, result, errorCode, elapsedMs, data)

    fun record(
        level: LogLevel,
        scope: String,
        event: String,
        result: String? = null,
        errorCode: String? = null,
        elapsedMs: Long? = null,
        data: Map<String, Any?> = emptyMap(),
    ) {
        if (!accepting) return
        val line = prepareLine(
            level = level,
            scope = scope,
            event = event,
            nowMs = System.currentTimeMillis(),
            scanId = activeScanId,
            result = result,
            errorCode = errorCode,
            elapsedMs = elapsedMs,
            data = data,
        ) ?: return
        val bytes = line.toByteArray(Charsets.UTF_8).size
        if (BuildConfig.DEBUG && accepting) {
            Log.println(level.toAndroidPriority(), TAG, line.trimEnd())
        }
        synchronized(queueLock) {
            if (!accepting) return
            if (queue.size >= MAX_QUEUE_EVENTS || queuedBytes + bytes > MAX_QUEUE_BYTES) {
                droppedEvents++
                droppedBytes += bytes
                return
            }
            queue.addLast(QueuedLine(line, bytes))
            queuedBytes += bytes
        }
    }

    fun beginScanSession(): String {
        val id = "s-" + UUID.randomUUID().toString().replace("-", "").take(12)
        activeScanId = id
        return id
    }

    fun endScanSession() {
        activeScanId = null
    }

    private fun LogLevel.toAndroidPriority(): Int = when (this) {
        LogLevel.DEBUG -> Log.DEBUG
        LogLevel.INFO -> Log.INFO
        LogLevel.WARN -> Log.WARN
        LogLevel.ERROR -> Log.ERROR
    }

    private fun prepareLine(
        level: LogLevel,
        scope: String,
        event: String,
        nowMs: Long,
        scanId: String?,
        result: String? = null,
        errorCode: String? = null,
        elapsedMs: Long? = null,
        data: Map<String, Any?> = emptyMap(),
    ): String? {
        val eventValue = LogPolicy.prepare(
            level = level,
            scope = scope,
            event = event,
            runId = runId,
            scanId = scanId,
            nowMs = nowMs,
            result = result,
            errorCode = errorCode,
            elapsedMs = elapsedMs,
            data = data,
        ) ?: return null
        val line = LogJson.encodeEvent(eventValue)
        return if (line.toByteArray(Charsets.UTF_8).size <= PrivateLogStore.MAX_LINE_BYTES) {
            line
        } else {
            // 极端多字段组合仍超限时保留身份和错误码，不带 data；始终整行落盘。
            LogJson.encodeEvent(eventValue.copy(data = mapOf("truncated" to true)))
        }
    }

    // ---------------- writer / 文件治理 ----------------

    private suspend fun runWriter() {
        while (true) {
            var exit = false
            var didWork = false
            try {
                val result = storeMutex.withLock { writeCycle() }
                didWork = result.first
                exit = result.second
            } catch (t: Throwable) {
                handleWriteFailure(t)
                if (!accepting) {
                    runCatching { store?.close(sync = false) }
                    exit = true
                } else {
                    // 目录不可写/磁盘满时不跟在高频事件后面反复打盘。
                    delay(2_000L)
                }
            }
            if (exit) break
            if (!didWork) delay(WRITE_INTERVAL_MS)
        }
    }

    /** 返回 (是否做了工作, writer 是否应退出)；只由 writer 调用，普通句柄全部在此串行。 */
    private fun writeCycle(): Pair<Boolean, Boolean> {
        val s = store
        var didWork = false
        if (!accepting) {
            if (!queueIsEmpty()) {
                val batch = takeBatch()
                if (batch.isNotEmpty()) {
                    try {
                        for (item in batch) s?.appendEncoded(item.line)
                        s?.flush()
                    } catch (t: Throwable) {
                        addDropped(batch.sumOf { it.bytes.toLong() }, batch.size.toLong())
                        throw t
                    }
                    didWork = true
                }
            }
            if (!queueIsEmpty()) return didWork to false
            if (stopping && s != null) {
                try {
                    appendDroppedSummary(s)
                    val now = System.currentTimeMillis()
                    val line = prepareLine(
                        LogLevel.INFO, "logging", "logging.disabled", now, null,
                        result = "stopped", data = mapOf("reason" to disabledReason),
                    )
                    if (line != null) s.appendEncoded(line)
                    s.flush()
                    s.close(sync = true)
                    didWork = true
                } catch (t: Throwable) {
                    handleWriteFailure(t)
                }
            }
            return didWork to true
        }

        if (s == null) return false to false
        if (!runtimeContextWritten) {
            val context = appContext ?: return false to false
            val line = prepareLine(
                LogLevel.INFO, "runtime", "runtime.context", System.currentTimeMillis(), null,
                result = "ok", data = LogDeviceInfo.snapshot(context),
            ) ?: return false to false
            s.appendEncoded(line)
            runtimeContextWritten = true
            didWork = true
        }
        if (needsEnabledBoundary) {
            val line = prepareLine(
                LogLevel.INFO, "logging", "logging.enabled", System.currentTimeMillis(), null,
                result = "started", data = mapOf("reason" to enabledReason),
            ) ?: return didWork to false
            s.appendEncoded(line)
            s.flush()
            needsEnabledBoundary = false
            didWork = true
        }
        val batch = takeBatch()
        if (batch.isNotEmpty()) {
            try {
                for (item in batch) s.appendEncoded(item.line)
                s.flush()
            } catch (t: Throwable) {
                addDropped(batch.sumOf { it.bytes.toLong() }, batch.size.toLong())
                throw t
            }
            didWork = true
        }
        appendDroppedSummary(s)
        if (didWork) {
            val summary = s.summary()
            _state.update {
                it.copy(
                    healthy = true,
                    lastErrorCode = null,
                    currentFileName = summary.currentFile,
                    totalBytes = summary.totalBytes,
                    fileCount = summary.fileCount,
                    droppedEvents = droppedCountSnapshot(),
                    droppedBytes = droppedBytesSnapshot(),
                )
            }
        }
        return didWork to false
    }

    private fun appendDroppedSummary(s: PrivateLogStore) {
        val (events, bytes) = takeDropped()
        if (events <= 0) return
        val line = prepareLine(
            LogLevel.WARN, "logging", "logging.dropped", System.currentTimeMillis(), null,
            result = "dropped", errorCode = "LOG_QUEUE_FULL",
            data = mapOf("events" to events, "bytes" to bytes),
        )
        if (line == null) {
            addDropped(bytes, events)
            return
        }
        try {
            s.appendEncoded(line)
            s.flush()
        } catch (t: Throwable) {
            addDropped(bytes, events)
            throw t
        }
    }

    private fun handleWriteFailure(@Suppress("UNUSED_PARAMETER") error: Throwable) {
        runCatching { store?.close(sync = false) }
        _state.update {
            it.copy(
                healthy = false,
                lastErrorCode = "LOG_WRITE_FAILED",
                currentFileName = null,
                droppedEvents = droppedCountSnapshot(),
                droppedBytes = droppedBytesSnapshot(),
            )
        }
    }

    private fun queueIsEmpty(): Boolean = synchronized(queueLock) { queue.isEmpty() }

    private fun takeBatch(): List<QueuedLine> = synchronized(queueLock) {
        if (queue.isEmpty()) return emptyList()
        val out = ArrayList<QueuedLine>(min(BATCH_EVENTS, queue.size))
        var bytes = 0L
        while (queue.isNotEmpty() && out.size < BATCH_EVENTS) {
            val next = queue.first()
            if (out.isNotEmpty() && bytes + next.bytes > BATCH_BYTES) break
            queue.removeFirst()
            out.add(next)
            queuedBytes = (queuedBytes - next.bytes).coerceAtLeast(0)
            bytes += next.bytes
        }
        out
    }

    private fun addDropped(bytes: Long, events: Long) = synchronized(queueLock) {
        droppedBytes += bytes
        droppedEvents += events
    }

    private fun takeDropped(): Pair<Long, Long> = synchronized(queueLock) {
        val result = droppedEvents to droppedBytes
        droppedEvents = 0
        droppedBytes = 0
        result
    }

    private fun droppedCountSnapshot(): Long = synchronized(queueLock) { droppedEvents }

    private fun droppedBytesSnapshot(): Long = synchronized(queueLock) { droppedBytes }

    // ---------------- 读取 / 清理 ----------------

    suspend fun queryLogs(filter: LogFilter = LogFilter(), limit: Int = 500): LogQueryResult =
        withContext(Dispatchers.IO) {
            storeMutex.withLock {
                val context = appContext
                if (context == null) return@withLock LogQueryResult(emptyList(), 0, false, 0)
                val (events, skipped) = PrivateLogStore.readDirectory(logDir(context))
                LogReader.query(events, filter, limit, skipped)
            }
        }

    suspend fun storageSummary(): StorageSummary = withContext(Dispatchers.IO) {
        storeMutex.withLock {
            val context = appContext ?: return@withLock StorageSummary()
            store?.summary() ?: PrivateLogStore(logDir(context), runToken).summary()
        }
    }

    suspend fun clearLogs(): ClearResult = withContext(Dispatchers.IO) {
        storeMutex.withLock {
            val context = appContext ?: return@withLock ClearResult(0)
            val s = store ?: PrivateLogStore(logDir(context), runToken).also { store = it }
            val removed = s.clear()
            if (enabledIntent && accepting) {
                val now = System.currentTimeMillis()
                val line = prepareLine(
                    LogLevel.INFO, "logging", "logging.cleared", now, null,
                    result = "cleared", data = mapOf("removed" to removed),
                )
                if (line != null) {
                    try {
                        s.appendEncoded(line)
                        s.flush()
                    } catch (t: Throwable) {
                        handleWriteFailure(t)
                    }
                }
            }
            val summary = s.summary()
            _state.update {
                it.copy(
                    totalBytes = summary.totalBytes,
                    fileCount = summary.fileCount,
                    currentFileName = summary.currentFile,
                    droppedEvents = droppedCountSnapshot(),
                    droppedBytes = droppedBytesSnapshot(),
                )
            }
            ClearResult(removedNewFiles = removed)
        }
    }

    private fun logDir(context: Context): File =
        File(context.noBackupFilesDir, "diagnostics/logs")

    // ---------------- 崩溃紧急路径 ----------------

    private fun installCrashHandler() {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                if (accepting && enabledIntent) {
                    val context = appContext
                    if (context != null) {
                        val now = System.currentTimeMillis()
                        val line = prepareLine(
                            LogLevel.ERROR, "crash", "crash.uncaught", now, null,
                            result = "failed", errorCode = "UNCAUGHT_EXCEPTION",
                            data = mapOf(
                                "thread" to thread.name,
                                "errorType" to throwable.javaClass.name,
                                "stack" to throwable.stackTraceToString(),
                                "detail" to throwable.message,
                            ),
                        )
                        if (line != null) {
                            PrivateLogStore(logDir(context), runToken).appendCrashLine(line)
                        }
                    }
                }
            } catch (_: Throwable) {
            }
            try {
                previous?.uncaughtException(thread, throwable)
            } catch (_: Throwable) {
            }
        }
    }

    // ---------------- 纯工具 ----------------

    fun formatSize(bytes: Long): String {
        if (bytes < 0) return "—"
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }

    fun formatDuration(ms: Long): String {
        val total = if (ms < 0) 0 else ms / 1000
        return String.format(Locale.US, "%02d:%02d:%02d", total / 3600, (total % 3600) / 60, total % 60)
    }

    /** 未解析载荷诊断：最多 256 字节，hex 大写、空格分隔。 */
    fun boundedHex(data: ByteArray): Pair<String, Boolean> {
        val saved = min(data.size, MAX_HEX_BYTES)
        val shown = if (saved == data.size) data else data.copyOf(saved)
        val sb = StringBuilder(saved * 3)
        for (byte in shown) sb.append("%02X ".format(byte.toInt() and 0xFF))
        return sb.toString().trimEnd() to (saved < data.size)
    }
}
