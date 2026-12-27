package com.global_707.drone_scanner.data.logging

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 日志 schema 版本；字段语义不兼容变更时递增。 */
const val LOG_SCHEMA_VERSION = 1

enum class LogLevel {
    DEBUG, INFO, WARN, ERROR;

    companion object {
        fun parse(value: String?): LogLevel? = entries.firstOrNull { it.name == value }
    }
}

enum class LogSharePolicy {
    DIAGNOSTIC,
    PSEUDONYMIZE,
    LOCAL_ONLY,
    RAW_PAYLOAD,
    FORBIDDEN,
}

data class FieldRule(
    val policy: LogSharePolicy,
    val identityKind: String? = null,
    val maxChars: Int = 2000,
)

data class LogEventSpec(
    val scope: String,
    val event: String,
    val fields: Map<String, FieldRule>,
)

/**
 * 一行本机日志的结构化模型。
 *
 * `data` 只允许 JSON 标量/数组，并在写入前由 [LogPolicy] 按事件规格筛选。它不保存堆栈对象，
 * 让磁盘上的唯一事实来源始终是可容错读取的 JSONL。
 */
data class LogEvent(
    val ts: String,
    val schemaVersion: Int = LOG_SCHEMA_VERSION,
    val level: LogLevel,
    val runId: String,
    val scanId: String?,
    val scope: String,
    val event: String,
    val result: String? = null,
    val errorCode: String? = null,
    val elapsedMs: Long? = null,
    val data: Map<String, Any?> = emptyMap(),
)

data class LogFilter(
    val runId: String? = null,
    val scanId: String? = null,
    val level: LogLevel? = null,
    val scope: String? = null,
    val fromMs: Long? = null,
    val toMs: Long? = null,
)

data class LogQueryResult(
    val events: List<LogEvent>,
    val totalMatching: Int,
    val truncated: Boolean,
    val skippedLines: Int,
)

data class LogFileInfo(
    val name: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val isCurrent: Boolean,
    val isCrash: Boolean,
)

data class StorageSummary(
    val fileCount: Int = 0,
    val totalBytes: Long = 0,
    val currentFile: String? = null,
    val files: List<LogFileInfo> = emptyList(),
)

data class ClearResult(
    val removedNewFiles: Int,
    val removedLegacyFiles: Int = 0,
)

data class LogStatus(
    val enabled: Boolean = false,
    val healthy: Boolean = true,
    val busy: Boolean = false,
    val flushing: Boolean = false,
    val enabledAtMs: Long? = null,
    val currentFileName: String? = null,
    val totalBytes: Long = 0,
    val fileCount: Int = 0,
    val droppedEvents: Long = 0,
    val droppedBytes: Long = 0,
    val lastErrorCode: String? = null,
) {
    val recording: Boolean get() = enabled && healthy && !flushing
}

/** 标记根目录与事件时间：纯函数，供诊断和单测使用。 */
object LogTime {
    private val utcFormatter = DateTimeFormatter
        .ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        .withZone(ZoneOffset.UTC)

    private val localFormatter = DateTimeFormatter
        .ofPattern("MM-dd HH:mm:ss.SSS", Locale.US)
        .withZone(ZoneId.systemDefault())

    fun isoUtc(ms: Long): String = utcFormatter.format(Instant.ofEpochMilli(ms))

    fun parseMs(iso: String): Long? = runCatching { Instant.parse(iso).toEpochMilli() }.getOrNull()

    fun localDisplay(iso: String): String = parseMs(iso)
        ?.let { localFormatter.format(Instant.ofEpochMilli(it)) }
        ?: iso
}

data class DiagnosticFilterSummary(
    val runId: String?,
    val scanId: String?,
    val level: String?,
    val scope: String?,
    val fromMs: Long?,
    val toMs: Long?,
)

/**
 * 诊断副本的完整内存模型。
 *
 * `desensitized=true` 是默认的去标识副本；用户明确勾选“不脱敏处理”时，
 * `events` 改为所选范围内的完整原始事件（包含位置、设备标识、载荷等原始内容）。
 * 预览和导出直接使用同一个对象，避免两条路径内容不一致。
 */
data class DiagnosticPackage(
    val events: List<LogEvent>,
    val eventsJsonl: String,
    val readme: String,
    val metaJson: String,
    val meta: Map<String, Any?>,
    val desensitized: Boolean,
)
